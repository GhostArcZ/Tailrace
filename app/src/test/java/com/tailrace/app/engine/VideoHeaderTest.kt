package com.tailrace.app.engine

import com.tailrace.app.data.network.HttpPageReader
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.VideoHeader
import com.tailrace.app.engine.stream.StreamCodecs
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetSocketAddress
import kotlin.random.Random

/** What a video file says of itself in its first bytes. The files are 12 seconds of 320 by 180. */
class VideoHeaderTest {
    private fun file(name: String) = javaClass.getResourceAsStream("/video/$name")!!.readBytes()

    @Test
    fun anMp4AndAWebmSayHowLongAndHowBig() {
        for (name in listOf("start.mp4", "small.webm")) {
            val facts = VideoHeader.read(file(name)).facts!!
            assertEquals(name, 12.0, facts.seconds!!, 0.3)
            assertEquals(name, 320 to 180, facts.width to facts.height)
        }
    }

    @Test
    fun howManyPicturesASecondAndHowTheyAreEncoded() {
        for ((name, said) in listOf(
            "sixty-h265.mp4" to (60 to "H.265"), "ntsc-av1.mp4" to (60 to "AV1"), "thirty-vp9.webm" to (30 to "VP9"),
            "start.mp4" to (5 to "H.264"), "small.webm" to (5 to "VP8"),
        )) {
            val facts = VideoHeader.read(file(name)).facts!!
            assertEquals(name, said, StreamCodecs.frames(facts.frameRate) to facts.codec)
        }
    }

    @Test
    fun oneFilmedOnItsSideIsAsHighAsItIsShown() {
        val facts = VideoHeader.read(file("turned.mp4")).facts!!
        assertEquals(180 to 320, facts.width to facts.height)
    }

    @Test
    fun theDescriptionAtTheEndIsPointedTo() {
        val whole = file("end.mp4")
        val start = VideoHeader.read(whole.copyOf(4_000))
        assertNull(start.facts)
        val next = start.next!!.toInt()
        assertEquals(12.0, VideoHeader.read(whole.copyOfRange(next, whole.size)).facts!!.seconds!!, 0.3)
    }

    @Test
    fun nothingInAFileCanMakeItFail() {
        assertNull(VideoHeader.read(ByteArray(0)).facts)
        assertNull(VideoHeader.read("<!doctype html><title>Not a video</title>".toByteArray()).facts)
        val random = Random(7)
        for (name in listOf("start.mp4", "end.mp4", "small.webm", "sixty-h265.mp4", "thirty-vp9.webm")) {
            val good = file(name)
            // Cut off anywhere, and with bytes changed anywhere: it answers, whatever it says.
            for (cut in 0 until 1_500) VideoHeader.read(good.copyOf(cut))
            repeat(3_000) {
                val broken = good.copyOf()
                repeat(6) { broken[random.nextInt(good.size.coerceAtMost(1_500))] = random.nextInt().toByte() }
                VideoHeader.read(broken)
            }
        }
    }

    @Test
    fun onlyAPartOfTheFileIsAskedFor() = runBlocking {
        // A big file with its description after the picture.
        val small = file("end.mp4")
        val moovAt = VideoHeader.read(small.copyOf(4_000)).next!!.toInt()
        val mdatAt = small.indexOfBox("mdat")
        val filler = 3_000_000
        val big = small.copyOf(mdatAt) + size(moovAt - mdatAt + filler) + small.copyOfRange(mdatAt + 4, moovAt) + ByteArray(filler) + small.copyOfRange(moovAt, small.size)
        val asked = mutableListOf<String?>()
        var ranges = true
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            asked += range
            val (from, to) = Regex("bytes=(\\d+)-(\\d+)").find(range!!)!!.destructured.toList().map { it.toInt() }
            val part = if (ranges) big.copyOfRange(from, minOf(to + 1, big.size)) else big
            exchange.sendResponseHeaders(if (ranges) 206 else 200, part.size.toLong())
            runCatching { exchange.responseBody.use { it.write(part) } }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/v.mp4"
            fun result(resumable: Boolean) = ProbeResult(url, "v.mp4", FileCategory.VIDEO, "video/mp4", big.size.toLong(), resumable, null, null)
            val reader = HttpPageReader(OkHttpClient())
            assertEquals(12.0, reader.facts(url, BrowserSession("UA", null), result(true))!!.seconds!!, 0.3)
            assertEquals(2, asked.size)
            // A server that gives no parts isn't asked for the end: that would be the whole file.
            asked.clear()
            ranges = false
            assertNull(reader.facts(url, BrowserSession("UA", null), result(false)))
            assertEquals(1, asked.size)
        } finally {
            server.stop(0)
        }
    }

    private fun ByteArray.indexOfBox(type: String): Int = (0 until size - 4).first { i -> type.indices.all { this[i + it] == type[it].code.toByte() } } - 4

    private fun size(value: Int) = byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())

    /** A page can link such a file: read without an end, it kept a thread busy until the app was closed. */
    @Test(timeout = 5_000)
    fun aBoxOfAnImpossibleSizeEndsTheReading() {
        for (huge in listOf(Long.MAX_VALUE - 15, Long.MAX_VALUE, Long.MAX_VALUE - 31)) {
            val header = size(16) + "ftypisom".toByteArray() + ByteArray(4) +
                size(1) + "free".toByteArray() + java.nio.ByteBuffer.allocate(8).putLong(huge).array()
            assertEquals(32, header.size)
            assertNull(VideoHeader.read(header).facts)
        }
    }
}
