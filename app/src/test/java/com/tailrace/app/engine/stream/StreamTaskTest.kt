package com.tailrace.app.engine.stream

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.FakeDownloadStore
import com.tailrace.app.engine.RetryPolicy
import com.tailrace.app.engine.TempPartFiles
import com.tailrace.app.engine.TransferException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.system.measureTimeMillis

class StreamTaskTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val store = FakeDownloadStore()
    private val hls = HlsServer()
    private lateinit var files: TempPartFiles

    @Before
    fun setUp() {
        server.start()
        server.dispatcher = hls
        files = TempPartFiles(temp.newFolder())
    }

    @After
    fun tearDown() = server.close()

    private fun url(path: String) = server.url(path).toString()

    private fun task(id: Long, remuxer: Remuxer, flushMs: Long = 20, onFirstBytes: () -> Unit = {}, freeSpace: (File) -> Long = { Long.MAX_VALUE }) = StreamTask(
        id = id,
        store = store,
        client = client,
        loader = StreamLoader(client),
        files = files,
        remuxer = remuxer,
        retry = RetryPolicy(delaysMs = listOf(10L, 20L, 30L)),
        flushIntervalMs = flushMs,
        onFirstBytes = onFirstBytes,
        freeSpace = freeSpace,
    )

    private suspend fun newStream(video: String, audio: String? = null, connections: Int = 4): Long = store.insert(
        DownloadEntity(
            url = url(video),
            fileName = "clip.mp4",
            mimeType = "video/mp4",
            category = FileCategory.VIDEO,
            status = DownloadStatus.DOWNLOADING,
            connections = connections,
            createdAt = 0,
            folder = "Download",
            kind = DownloadKind.STREAM,
            streamVideoUrl = url(video),
            streamAudioUrl = audio?.let(::url),
        ),
    )

    private fun segs(dir: String, vararg names: String) = names.map { HlsFixtures.bytes("$dir/$it") }

    /** Joined so far; [concat] is the finished file. */
    private fun partly(parts: List<ByteArray>) = parts.fold(ByteArray(0)) { a, b -> a + b }

    private fun concat(parts: List<ByteArray>) = HlsFixtures.saved(parts)

    /** ...by an app from before streams were given a beginning, and ended by this one. */
    private fun begunBefore(parts: List<ByteArray>) = HlsFixtures.ended(partly(parts))

    @Test
    fun subtitlesWhoseAddressDoesntSayPlaylistAreStillJoinedFromTheirPieces() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        // A subtitle playlist at an address that says nothing (no .m3u8), with two WebVTT pieces.
        hls.put("/subs/en", "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nsub0.vtt\n#EXTINF:4,\nsub1.vtt\n#EXT-X-ENDLIST\n")
        hls.put("/subs/sub0.vtt", "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n\n00:00.000 --> 00:01.000\nHello\n")
        hls.put("/subs/sub1.vtt", "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n\n00:04.000 --> 00:05.000\nAgain\n")
        val id = newStream("/ts/media.m3u8")
        store.update(id) { it.copy(subtitleUrl = url("/subs/en"), subtitleLanguage = "en") }

        task(id, RecordingRemuxer()).run()

        // Kept in the stream's folder: the Finisher saves them beside the video under its final name.
        val saved = File(files.streamDir(id), StreamTask.SUBTITLES_FILE).readText()
        assertTrue(saved, saved.startsWith("WEBVTT"))
        assertFalse("not the playlist text", saved.contains("#EXTM3U"))
        assertTrue(saved.contains("Hello") && saved.contains("Again"))
    }

    @Test
    fun transportStreamPartsAreJoinedInOrderAndRemuxed() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        val remux = RecordingRemuxer()

        val result = task(id, remux).run()

        val expected = concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts"))
        assertEquals(1, remux.calls.size)
        assertArrayEquals(expected, remux.calls.single().single())
        assertArrayEquals(expected, files.partFile(id).readBytes())
        assertEquals(expected.size.toLong(), result.totalBytes)
        assertEquals(expected.size.toLong(), result.downloadedBytes)
        assertEquals("clip.mp4", result.fileName)
        // The engine removes them once it has moved the download on (a stop before that combines again).
        assertTrue("the pieces are kept for the engine", StreamTask.hasAllParts(files.streamDir(id)))
    }

    @Test
    fun theDownloadSaysItIsCombiningWhileTheVideoIsPutTogether() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        var duringMux: DownloadStatus? = null
        val remux = object : Remuxer {
            override fun mux(inputs: List<List<File>>, output: FileDescriptor) {
                duringMux = runBlocking { store.get(id)?.status }
                FileOutputStream(output).write(ByteArray(1))
            }
        }

        task(id, remux).run()

        assertEquals(DownloadStatus.PROCESSING, duringMux)
    }

    @Test
    fun aPausedDownloadIsNotMovedToCombining() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        store.update(id) { it.copy(status = DownloadStatus.PAUSED) }
        var duringMux: DownloadStatus? = null
        val remux = object : Remuxer {
            override fun mux(inputs: List<List<File>>, output: FileDescriptor) {
                duringMux = runBlocking { store.get(id)?.status }
                FileOutputStream(output).write(ByteArray(1))
            }
        }

        task(id, remux).run()

        assertEquals(DownloadStatus.PAUSED, duringMux)
    }

    @Test
    fun fragmentedMp4StartsWithItsInitPart() = runBlocking {
        hls.mount("/f", "fmp4", listOf("media.m3u8", "init.mp4", "seg0.m4s", "seg1.m4s", "seg2.m4s"))
        val id = newStream("/f/media.m3u8")
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertArrayEquals(concat(segs("fmp4", "init.mp4", "seg0.m4s", "seg1.m4s", "seg2.m4s")), remux.calls.single().single())
    }

    @Test
    fun aes128PartsAreDecrypted() = runBlocking {
        hls.mount("/e", "aes", listOf("media.m3u8", "key.bin", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/e/media.m3u8")
        val remux = RecordingRemuxer()

        task(id, remux).run()

        val playlist = HlsParser.parse(HlsFixtures.text("aes/media.m3u8"), url("/e/media.m3u8")) as HlsPlaylist.Media
        val iv = playlist.parts.first().key!!.iv!!
        val key = HlsFixtures.bytes("aes/key.bin")
        val expected = concat(
            segs("aes", "seg0.ts", "seg1.ts", "seg2.ts").map { enc ->
                Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                    doFinal(enc)
                }
            },
        )
        val joined = remux.calls.single().single()
        assertArrayEquals(expected, joined)
        // Decrypted transport stream packets start with the 0x47 sync byte.
        assertEquals(0x47.toByte(), joined[0])
        assertTrue("the key is asked for once", hls.requests.count { it == "/e/key.bin" } == 1)
    }

    @Test
    fun aPauseWhileTheKeyIsBeingFetchedStopsAtOnce() = runBlocking {
        hls.mount("/e", "aes", listOf("media.m3u8", "key.bin", "seg0.ts", "seg1.ts", "seg2.ts"))
        hls.slow("/e/key.bin", 8_000)
        val id = newStream("/e/media.m3u8")
        val job = launch(Dispatchers.IO) { task(id, RecordingRemuxer()).run() }
        withTimeout(5_000) { while (hls.requests.none { it == "/e/key.bin" }) delay(10) }
        delay(100)

        val took = measureTimeMillis { withTimeout(5_000) { job.cancelAndJoin() } }

        assertTrue("stopped in $took ms, not when the key server answered", took < 1_000)
    }

    @Test
    fun aKeyThatIsntSixteenBytesIsRefusedWithoutReadingItAll() = runBlocking {
        // A login page instead of the key.
        hls.put("/s/key", ByteArray(5 * 1024 * 1024))
        hls.put("/s/a.ts", ByteArray(32))
        hls.put("/s/media.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST\n")
        val id = newStream("/s/media.m3u8")

        try {
            task(id, RecordingRemuxer()).run()
            fail("the key is too long")
        } catch (e: TransferException) {
            assertEquals(DownloadError.STREAM_UNSUPPORTED, e.error)
            assertTrue(e.message, e.message!!.contains("more than 16"))
        }
    }

    @Test
    fun withoutAnIvTheSequenceNumberIsUsed() = runBlocking {
        val key = ByteArray(16) { it.toByte() }
        val plain = ByteArray(1000) { (it * 7).toByte() }
        // Media sequence 5: the IV is 5 as a big-endian 128-bit number.
        val iv = ByteArray(16).also { it[15] = 5 }
        val enc = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(plain)
        }
        hls.put("/s/key", key)
        hls.put("/s/a.ts", enc)
        hls.put("/s/media.m3u8", "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:5\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST\n")
        val id = newStream("/s/media.m3u8")
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertArrayEquals(plain, remux.calls.single().single())
    }

    @Test
    fun encryptedSubtitlesThatComeAFewBytesAtATimeAreDecrypted() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val key = ByteArray(16) { it.toByte() }
        val enc = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
            doFinal("WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n".toByteArray())
        }
        hls.put("/subs/key", key)
        hls.put("/subs/a.vtt", enc)
        hls.trickling += "/subs/a.vtt"
        hls.put("/subs/en.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:4,\na.vtt\n#EXT-X-ENDLIST\n")
        val id = newStream("/ts/media.m3u8")
        store.update(id) { it.copy(subtitleUrl = url("/subs/en.m3u8"), subtitleLanguage = "en") }

        task(id, RecordingRemuxer()).run()

        val saved = File(files.streamDir(id), StreamTask.SUBTITLES_FILE).readText()
        assertTrue(saved, saved.startsWith("WEBVTT") && saved.trimEnd().endsWith("00:01.000\nHello"))
    }

    @Test
    fun otherBytesThanTheRangeAskedForAreNotJoined() = runBlocking {
        hls.put("/r/all.ts", ByteArray(3000) { (it % 251).toByte() })
        hls.put("/r/media.m3u8", "#EXTM3U\n#EXTINF:2,\n#EXT-X-BYTERANGE:1000@0\nall.ts\n#EXTINF:2,\n#EXT-X-BYTERANGE:1000\nall.ts\n#EXT-X-ENDLIST\n")
        hls.rangesOffBy = 188
        val id = newStream("/r/media.m3u8")

        val failure = runCatching { task(id, RecordingRemuxer()).run() }.exceptionOrNull()

        assertEquals(DownloadError.SERVER_ERROR, (failure as TransferException).error)
    }

    @Test
    fun separateVideoAndAudioAreTwoInputs() = runBlocking {
        hls.mount("/sp", "split", listOf("video.m3u8", "audio.m3u8", "video_seg0.ts", "video_seg1.ts", "video_seg2.ts", "audio_seg0.ts", "audio_seg1.ts", "audio_seg2.ts", "audio_seg3.ts"))
        val id = newStream("/sp/video.m3u8", audio = "/sp/audio.m3u8")
        val remux = RecordingRemuxer()

        task(id, remux).run()

        val inputs = remux.calls.single()
        assertEquals(2, inputs.size)
        assertArrayEquals(concat(segs("split", "video_seg0.ts", "video_seg1.ts", "video_seg2.ts")), inputs[0])
        assertArrayEquals(concat(segs("split", "audio_seg0.ts", "audio_seg1.ts", "audio_seg2.ts", "audio_seg3.ts")), inputs[1])
    }

    @Test
    fun byteRangePartsAreFetchedWithRanges() = runBlocking {
        val whole = ByteArray(3000) { (it % 251).toByte() }
        hls.put("/r/all.ts", whole)
        hls.put(
            "/r/media.m3u8",
            "#EXTM3U\n#EXTINF:1,\n#EXT-X-BYTERANGE:1000@0\nall.ts\n#EXTINF:1,\n#EXT-X-BYTERANGE:1000\nall.ts\n#EXTINF:1,\n#EXT-X-BYTERANGE:1000\nall.ts\n#EXT-X-ENDLIST\n",
        )
        val id = newStream("/r/media.m3u8")
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertArrayEquals(whole, remux.calls.single().single())
    }

    @Test
    fun aPartThatFailsOnceIsRetried() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        hls.fail("/ts/seg1.ts", 503, times = 2)
        val id = newStream("/ts/media.m3u8")
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), remux.calls.single().single())
        assertEquals(3, hls.requests.count { it == "/ts/seg1.ts" })
    }

    private val threeParts = listOf("seg0.ts", "seg1.ts", "seg2.ts")
    private val wholeVideo by lazy { concat(segs("ts", *threeParts.toTypedArray())) }

    @Test
    fun aPartThatIsNotFoundOnceIsAskedForAgain() = runBlocking {
        hls.mount("/ts", "ts", threeParts + "media.m3u8")
        val id = newStream("/ts/media.m3u8")
        hls.fail("/ts/seg1.ts", 404)
        hls.fail("/ts/seg2.ts", 400, times = 2)

        task(id, RecordingRemuxer()).run()

        assertArrayEquals(wholeVideo, files.partFile(id).readBytes())
    }

    @Test
    fun aPageOrNothingInPlaceOfAPartIsAskedForAgain() = runBlocking {
        hls.mount("/ts", "ts", threeParts + "media.m3u8")
        hls.put("/ts/seg0.ts", "<!DOCTYPE html><title>Busy</title>")
        hls.after("/ts/seg0.ts") { hls.put("/ts/seg0.ts", HlsFixtures.bytes("ts/seg0.ts")) }
        hls.put("/ts/seg1.ts", ByteArray(0))
        hls.after("/ts/seg1.ts") { hls.put("/ts/seg1.ts", HlsFixtures.bytes("ts/seg1.ts")) }
        val id = newStream("/ts/media.m3u8")

        task(id, RecordingRemuxer()).run()

        assertArrayEquals(wholeVideo, files.partFile(id).readBytes())
    }

    @Test
    fun aPartThatIsAlwaysEmptyIsTakenForWhatItIs() = runBlocking {
        hls.mount("/ts", "ts", threeParts + "media.m3u8")
        hls.put("/ts/seg1.ts", ByteArray(0))
        val id = newStream("/ts/media.m3u8")

        task(id, RecordingRemuxer()).run()

        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg2.ts")), files.partFile(id).readBytes())
    }

    @Test
    fun partsNumberedFromTheStartEachAreJoinedAsOne() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8"))
        val parts = threeParts.map { HlsFixtures.restarted(HlsFixtures.bytes("ts/$it")) }
        threeParts.zip(parts).forEach { (name, bytes) -> hls.put("/ts/$name", bytes) }
        val id = newStream("/ts/media.m3u8")

        task(id, RecordingRemuxer()).run()

        assertArrayEquals(concat(parts), files.partFile(id).readBytes())
    }

    @Test
    fun theNumbersGoOnAfterAStop() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8"))
        val parts = threeParts.map { HlsFixtures.restarted(HlsFixtures.bytes("ts/$it")) }
        val joined = HlsFixtures.numbered(parts.take(2))
        // As it is written down now, and as an app from before did, which had joined the parts as they came.
        val numbers = PacketNumbers().also { n -> parts.take(2).forEach { n.carryOn(it.copyOf(), it.size) } }
        for ((record, before) in listOf("2 ${joined.size} $numbers" to joined, "2 ${joined.size}" to partly(parts.take(2)))) {
            hls.put("/ts/seg2.ts", parts[2])
            val id = newStream("/ts/media.m3u8")
            leftBehind(id, "TRANSPORT_STREAM 0 3", "t0.joined" to record.toByteArray(), "t0-g0.join.tmp" to before)

            task(id, RecordingRemuxer()).run()

            val after = HlsFixtures.numbered(listOf(before, parts[2])).copyOfRange(before.size, before.size + parts[2].size)
            assertArrayEquals(record, HlsFixtures.ended(before + after), files.partFile(id).readBytes())
        }
    }

    @Test
    fun halfAPacketAtTheEndOfAPartDoesntMoveTheNext() = runBlocking {
        hls.mount("/ts", "ts", threeParts + "media.m3u8")
        val first = HlsFixtures.bytes("ts/seg0.ts")
        hls.put("/ts/seg0.ts", first + ByteArray(77) { 0x47 })
        val id = newStream("/ts/media.m3u8")

        task(id, RecordingRemuxer()).run()

        assertArrayEquals(wholeVideo, files.partFile(id).readBytes())
    }

    /** Serves [served] at a time, and says [code] to the others. */
    private fun crowded(served: Int, code: Int, parts: Int): AtomicInteger {
        hls.put("/c/media.m3u8", "#EXTM3U\n" + (0 until parts).joinToString("") { "#EXTINF:2,\ns$it.ts\n" } + "#EXT-X-ENDLIST\n")
        repeat(parts) { hls.put("/c/s$it.ts", ByteArray(188) { _ -> it.toByte() }) }
        val now = AtomicInteger()
        val refused = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!request.url.encodedPath.endsWith(".ts")) return hls.dispatch(request)
                try {
                    if (now.incrementAndGet() > served) {
                        refused.incrementAndGet()
                        return MockResponse.Builder().code(code).build()
                    }
                    Thread.sleep(30)
                    return hls.dispatch(request)
                } finally {
                    now.decrementAndGet()
                }
            }
        }
        return refused
    }

    @Test
    fun aServerThatServesOnlyAFewAtOnceGetsNoMore() = runBlocking {
        for (code in listOf(429, 503, 403)) {
            val refused = crowded(served = 2, code = code, parts = 60)
            val id = newStream("/c/media.m3u8", connections = 8)

            task(id, RecordingRemuxer()).run()

            assertEquals("HTTP $code", 60 * 188L, files.partFile(id).length())
            assertTrue("$refused turned away with $code", refused.get() < 45)
        }
    }

    @Test
    fun aPartThatCrawlsAtTheEndIsAskedForTwice() = runBlocking {
        hls.mount("/ts", "ts", threeParts + "media.m3u8")
        hls.slow("/ts/seg2.ts", 20_000)
        hls.after("/ts/seg2.ts") { hls.slow("/ts/seg2.ts", 0) }
        val id = newStream("/ts/media.m3u8")

        val ms = measureTimeMillis { task(id, RecordingRemuxer()).run() }

        assertTrue("$ms ms", ms < 10_000)
        assertEquals(2, hls.requestsFor("/ts/seg2.ts").size)
        assertArrayEquals(wholeVideo, files.partFile(id).readBytes())
        assertEquals(wholeVideo.size.toLong(), store.get(id)!!.downloadedBytes)
    }

    @Test
    fun aPauseKeepsThePartsThatCameInButNotWhatAClosedAppLeftUnsure() = runBlocking {
        hls.mount("/ts", "ts", threeParts + "media.m3u8")
        hls.slow("/ts/seg0.ts", 20_000)
        val id = newStream("/ts/media.m3u8")
        val dir = files.streamDir(id)
        val job = launch(Dispatchers.IO) { task(id, RecordingRemuxer()).run() }
        withTimeout(5_000) { while (hls.requestsFor("/ts/seg").size < 3 || dir.list().orEmpty().any { it.endsWith(".tmp") && it != "t0-0.tmp" }) delay(5) }
        job.cancelAndJoin()

        assertTrue(File(dir, "t0-1.seg").exists() && File(dir, "t0-2.seg").exists())
        assertTrue(dir.list()!!.none { it.endsWith(".new") })
        // As if the app had been closed before the last one was on disk.
        File(dir, "t0-2.seg").renameTo(File(dir, "t0-2.new"))
        hls.slow("/ts/seg0.ts", 0)
        hls.requests.clear()

        task(id, RecordingRemuxer()).run()

        assertEquals(listOf("/ts/media.m3u8", "/ts/seg0.ts", "/ts/seg2.ts"), hls.requests.sorted())
        assertArrayEquals(wholeVideo, files.partFile(id).readBytes())
    }

    @Test
    fun aPartThatIsCutOffAtTheSamePlaceEveryTimeIsGivenUpOn() = runBlocking {
        // Every try starts the part over and gets no further than the last: that is not progress,
        // and must not earn new tries for ever.
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        hls.cut("/ts/seg1.ts")
        val id = newStream("/ts/media.m3u8", connections = 1)

        try {
            withTimeout(20_000) { task(id, RecordingRemuxer()).run() }
            fail("expected the download to fail")
        } catch (e: TransferException) {
            assertEquals(DownloadError.CONNECTION_LOST, e.error)
        }
        val tries = hls.requests.count { it == "/ts/seg1.ts" }
        assertTrue("$tries tries", tries in 4..12)
    }

    @Test
    fun aPauseWhileThePlaylistIsBeingFetchedStopsAtOnce() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        hls.slow("/ts/media.m3u8", 8_000)
        val id = newStream("/ts/media.m3u8")
        val job = launch(Dispatchers.IO) { task(id, RecordingRemuxer()).run() }
        withTimeout(5_000) { while (hls.requests.none { it == "/ts/media.m3u8" }) delay(10) }
        delay(100)

        val took = measureTimeMillis { withTimeout(5_000) { job.cancelAndJoin() } }

        assertTrue("stopped in $took ms, not when the server answered", took < 1_000)
    }

    @Test
    fun aMissingPartFailsAndAResumeOnlyFetchesWhatIsLeft() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts"))
        val id = newStream("/ts/media.m3u8", connections = 1)
        try {
            task(id, RecordingRemuxer()).run()
            fail("seg2 is missing")
        } catch (e: TransferException) {
            assertEquals(DownloadError.NOT_FOUND, e.error)
        }
        hls.put("/ts/seg2.ts", HlsFixtures.bytes("ts/seg2.ts"))
        hls.requests.clear()
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertEquals(listOf("/ts/media.m3u8", "/ts/seg2.ts"), hls.requests.toList().sorted())
        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), remux.calls.single().single())
    }

    @Test
    fun aFailedRemuxKeepsTheJoinedTracksForTheNextTry() = runBlocking {
        hls.mount("/sp", "split", listOf("video.m3u8", "audio.m3u8", "video_seg0.ts", "video_seg1.ts", "video_seg2.ts", "audio_seg0.ts", "audio_seg1.ts", "audio_seg2.ts", "audio_seg3.ts"))
        val id = newStream("/sp/video.m3u8", audio = "/sp/audio.m3u8")
        try {
            task(id, RecordingRemuxer(failWith = IOException("MP4 can't hold audio/opus"))).run()
            fail("two tracks that can't be combined")
        } catch (e: TransferException) {
            assertEquals(DownloadError.STREAM_UNSUPPORTED, e.error)
        }
        hls.requests.clear()

        task(id, RecordingRemuxer()).run()

        assertTrue("no part is fetched again", hls.requests.none { it.endsWith(".ts") })
    }

    @Test
    fun onceEveryPartIsHereCombiningNeedsNoPlaylist() = runBlocking {
        hls.mount("/sp", "split", listOf("video.m3u8", "audio.m3u8", "video_seg0.ts", "video_seg1.ts", "video_seg2.ts", "audio_seg0.ts", "audio_seg1.ts", "audio_seg2.ts", "audio_seg3.ts"))
        val id = newStream("/sp/video.m3u8", audio = "/sp/audio.m3u8")
        // Stopped while combining (the app closed, or the remux failed).
        try {
            task(id, RecordingRemuxer(failWith = IOException("stopped"))).run()
            fail("the remux failed")
        } catch (e: TransferException) {
            assertEquals(DownloadError.STREAM_UNSUPPORTED, e.error)
        }
        store.update(id) { it.copy(status = DownloadStatus.PROCESSING) }
        // The signed playlist links have expired, or there is no network at all.
        hls.fail("/sp/video.m3u8", 403, times = 100)
        hls.fail("/sp/audio.m3u8", 403, times = 100)
        hls.requests.clear()
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertTrue("nothing asked of the server: ${hls.requests}", hls.requests.isEmpty())
        assertArrayEquals(concat(segs("split", "video_seg0.ts", "video_seg1.ts", "video_seg2.ts")), remux.calls.single()[0])
        assertArrayEquals(concat(segs("split", "audio_seg0.ts", "audio_seg1.ts", "audio_seg2.ts", "audio_seg3.ts")), remux.calls.single()[1])
        assertEquals(DownloadStatus.PROCESSING, store.get(id)?.status)
    }

    @Test
    fun aRestartBeforeEveryPartIsHereReadsThePlaylistsAgain() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        hls.fail("/ts/seg2.ts", 404, times = 100)
        val id = newStream("/ts/media.m3u8")
        try {
            task(id, RecordingRemuxer()).run()
            fail("a part is missing")
        } catch (e: TransferException) {
            // Expected: a part never arrived, so nothing is kept as complete.
        }
        assertFalse(StreamTask.hasAllParts(files.streamDir(id)))
    }

    @Test
    fun aTransportStreamThatCantBeRemuxedIsKeptAsTs() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")

        val result = task(id, RecordingRemuxer(failWith = IOException("no"))).run()

        assertEquals("clip.ts", result.fileName)
        assertEquals("video/mp2t", result.mimeType)
        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), files.partFile(id).readBytes())
    }

    @Test
    fun aPlaylistWithAnotherNumberOfPartsIsAChangedStream() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        files.streamDir(id).apply { mkdirs() }.resolve("plan").writeText("5")

        try {
            task(id, RecordingRemuxer()).run()
            fail("the stream changed")
        } catch (e: TransferException) {
            assertEquals(DownloadError.FILE_CHANGED, e.error)
            assertFalse(e.retryable)
        }
    }

    @Test
    fun liveAndProtectedStreamsAreRefused() = runBlocking {
        hls.put("/l/media.m3u8", "#EXTM3U\n#EXTINF:4,\na.ts\n")
        hls.put("/p/media.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://k\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n")
        for ((path, error) in listOf("/l/media.m3u8" to DownloadError.STREAM_LIVE, "/p/media.m3u8" to DownloadError.STREAM_PROTECTED)) {
            val id = newStream(path)
            try {
                task(id, RecordingRemuxer()).run()
                fail(path)
            } catch (e: TransferException) {
                assertEquals(path, error, e.error)
                assertFalse(e.retryable)
            }
        }
    }

    @Test
    fun progressIsSavedWhileDownloading() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        val task = task(id, RecordingRemuxer())

        task.run()

        val saved = store.get(id)!!
        assertEquals(task.downloadedBytes, saved.downloadedBytes)
        assertEquals(saved.downloadedBytes, saved.totalBytes)
    }

    @Test
    fun theFirstDataIsAnnouncedOnceNotForEveryChunk() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        var announced = 0

        task(id, RecordingRemuxer(), onFirstBytes = { announced++ }).run()

        assertEquals(1, announced)
    }

    @Test
    fun aDiscontinuityStartsANewFilePerTrackAndAnInitStartsEachOne() = runBlocking {
        hls.put("/d/init.mp4", ByteArray(50) { 1 })
        for (i in 0..3) hls.put("/d/s$i.m4s", ByteArray(100 + i) { (i + 2).toByte() })
        hls.put(
            "/d/media.m3u8",
            "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\ns0.m4s\n#EXTINF:2,\ns1.m4s\n#EXT-X-DISCONTINUITY\n#EXTINF:2,\ns2.m4s\n#EXTINF:2,\ns3.m4s\n#EXT-X-ENDLIST\n",
        )
        val id = newStream("/d/media.m3u8")
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertEquals(listOf(2), remux.fileCounts.single())
        val (first, second) = remux.files.single().single()
        assertArrayEquals(ByteArray(50) { 1 } + ByteArray(100) { 2 } + ByteArray(101) { 3 }, first)
        assertArrayEquals(ByteArray(50) { 1 } + ByteArray(102) { 4 } + ByteArray(103) { 5 }, second)
    }

    /** The stream's folder as an earlier run left it: [layout] lines, then named files. */
    private fun leftBehind(id: Long, layout: String, vararg contents: Pair<String, ByteArray>, complete: Boolean = false): File {
        val dir = files.streamDir(id).apply { mkdirs() }
        File(dir, "layout").writeText(layout)
        if (complete) File(dir, "complete").createNewFile()
        contents.forEach { (name, bytes) -> File(dir, name).writeBytes(bytes) }
        return dir
    }

    @Test
    fun aResumeDoesntFetchThePartsAlreadyJoined() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        val joined = partly(segs("ts", "seg0.ts", "seg1.ts"))
        // Two parts joined (and deleted), the third not fetched yet.
        leftBehind(id, "TRANSPORT_STREAM 0 3", "t0.joined" to "2 ${joined.size}".toByteArray(), "t0-g0.join.tmp" to joined)
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertEquals(listOf("/ts/media.m3u8", "/ts/seg2.ts"), hls.requests.toList().sorted())
        assertArrayEquals(begunBefore(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), remux.calls.single().single())
    }

    @Test
    fun bytesAppendedAfterTheLastRecordAreCutOff() = runBlocking {
        val id = newStream("/ts/media.m3u8")
        val joined = partly(segs("ts", "seg0.ts", "seg1.ts"))
        // The app stopped after appending more, before it could say so.
        leftBehind(
            id, "TRANSPORT_STREAM 0 3",
            "t0.joined" to "2 ${joined.size}".toByteArray(),
            "t0-g0.join.tmp" to joined + ByteArray(500) { 9 },
            "t0-2.seg" to HlsFixtures.bytes("ts/seg2.ts"),
            complete = true,
        )
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertTrue("no network needed: ${hls.requests}", hls.requests.isEmpty())
        assertArrayEquals(begunBefore(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), remux.calls.single().single())
    }

    @Test
    fun aRecordTheFilesDontMatchStartsTheTrackOverAndFetchesWhatWasLost() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        // The record says more was joined than the file holds.
        leftBehind(
            id, "TRANSPORT_STREAM 0 3",
            "t0.joined" to "2 999999".toByteArray(),
            "t0-g0.join.tmp" to HlsFixtures.bytes("ts/seg0.ts"),
            "t0-2.seg" to HlsFixtures.bytes("ts/seg2.ts"),
        )
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertEquals(listOf("/ts/media.m3u8", "/ts/seg0.ts", "/ts/seg1.ts"), hls.requests.toList().sorted())
        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), remux.calls.single().single())
    }

    @Test
    fun aRunCompletedButNotRenamedIsKeptAndItsLeftoverPartsGo() = runBlocking {
        val init = ByteArray(50) { 1 }
        val s = (0..3).map { i -> ByteArray(100 + i) { (i + 2).toByte() } }
        val id = newStream("/d/media.m3u8")
        // The first run was recorded complete, then the app stopped before renaming it and deleting its parts.
        val dir = leftBehind(
            id, "FRAGMENTED_MP4 1 2,2",
            "t0.joined" to "3 0".toByteArray(),
            "t0-g0.join.tmp" to init + s[0] + s[1],
            "t0-0.seg" to init,
            "t0-2.seg" to s[1],
            "t0-3.seg" to s[2],
            "t0-4.seg" to s[3],
            complete = true,
        )
        val remux = RecordingRemuxer()

        task(id, remux).run()

        val (first, second) = remux.files.single().single()
        assertArrayEquals(init + s[0] + s[1], first)
        assertArrayEquals(init + s[2] + s[3], second)
        assertFalse("joined parts are deleted", File(dir, "t0-2.seg").exists())
        assertFalse("the init part goes once the track is joined", File(dir, "t0-0.seg").exists())
    }

    @Test
    fun aPartLostFromAStreamMarkedCompleteIsNamedAndFetchedNextTime() = runBlocking {
        val id = newStream("/d/media.m3u8")
        // Every part was marked here, then the second media part went missing.
        val dir = leftBehind(id, "FRAGMENTED_MP4 1 2", "t0-0.seg" to ByteArray(50) { 1 }, "t0-1.seg" to ByteArray(100) { 2 }, complete = true)
        try {
            task(id, RecordingRemuxer()).run()
            fail("a part is missing")
        } catch (e: IOException) {
            // Counted among the media parts: the init part isn't one.
            assertEquals("Part 2 of track 1 is missing", e.message)
        }
        assertFalse("the next start reads the playlist and fetches it", StreamTask.hasAllParts(dir))
    }

    @Test
    fun theVideoIsCombinedInTheStreamsFolderThenCopied() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")

        task(id, RecordingRemuxer()).run()

        val expected = concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts"))
        val dir = files.streamDir(id)
        assertArrayEquals(expected, files.partFile(id).readBytes())
        // Kept until the download is done, in place of the joined track, which has gone.
        assertArrayEquals(expected, File(dir, StreamTask.MUXED_FILE).readBytes())
        assertFalse(File(dir, "t0-g0.join").exists())
    }

    @Test
    fun aCombinedVideoIsCopiedAgainWithoutCombiningAgain() = runBlocking {
        val id = newStream("/ts/media.m3u8")
        // Stopped while copying: the joined track has gone, the combined video is complete.
        val video = ByteArray(3000) { (it % 7).toByte() }
        leftBehind(id, "TRANSPORT_STREAM 0 3", "t0.done" to ByteArray(0), StreamTask.MUXED_FILE to video, complete = true)
        files.partFile(id).writeBytes(ByteArray(10))
        val remux = RecordingRemuxer()

        val result = task(id, remux).run()

        assertTrue("not combined again", remux.calls.isEmpty())
        assertTrue("no network needed: ${hls.requests}", hls.requests.isEmpty())
        assertArrayEquals(video, files.partFile(id).readBytes())
        assertEquals(3000L, result.totalBytes)
    }

    @Test
    fun withoutRoomInAppStorageTheVideoIsCombinedStraightIntoTheDestination() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")

        task(id, RecordingRemuxer(), freeSpace = { 0L }).run()

        val dir = files.streamDir(id)
        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), files.partFile(id).readBytes())
        assertFalse("nothing combined in app storage", File(dir, StreamTask.MUXED_FILE).exists())
        assertTrue("the joined track stays until the download is done", File(dir, "t0-g0.join").exists())
    }

    @Test
    fun aVideoLostWhileBeingPutTogetherIsFetchedAgainOnRetry() = runBlocking {
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = newStream("/ts/media.m3u8")
        // Marked complete and joined, but neither the joined track nor the combined video survived.
        val dir = leftBehind(id, "TRANSPORT_STREAM 0 3", "t0.done" to ByteArray(0), complete = true)
        try {
            task(id, RecordingRemuxer()).run()
            fail("nothing to combine")
        } catch (e: TransferException) {
            assertFalse(e.retryable)
        }
        assertFalse(StreamTask.hasAllParts(dir))
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), remux.calls.single().single())
        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), files.partFile(id).readBytes())
    }

    @Test
    fun aTransportStreamDiscontinuityNeedsNoInit() = runBlocking {
        hls.mount("/ts", "ts", listOf("seg0.ts", "seg1.ts", "seg2.ts"))
        hls.put("/ts/media.m3u8", "#EXTM3U\n#EXTINF:2,\nseg0.ts\n#EXTINF:2,\nseg1.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:2,\nseg2.ts\n#EXT-X-ENDLIST\n")
        val id = newStream("/ts/media.m3u8")
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertEquals(listOf(2), remux.fileCounts.single())
        val (a, b) = remux.files.single().single()
        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts")), a)
        assertArrayEquals(concat(segs("ts", "seg2.ts")), b)
    }

    @Test
    fun aResumeUsesTheCurrentAddressesOfTheMastersQualities() = runBlocking {
        hls.mount("/v", "ts", listOf("seg0.ts", "seg1.ts", "seg2.ts"))
        hls.put("/v/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nmedia.m3u8?t=NEW\n")
        hls.put("/v/media.m3u8", HlsFixtures.bytes("ts/media.m3u8"))
        val master = url("/v/master.m3u8")
        val id = store.insert(
            DownloadEntity(
                url = master, fileName = "clip.mp4", category = FileCategory.VIDEO, status = DownloadStatus.DOWNLOADING, connections = 2,
                createdAt = 0, folder = "Download", kind = DownloadKind.STREAM,
                // What was captured when the link was first checked: its token has expired since.
                streamVideoUrl = url("/v/media.m3u8?t=OLD"),
            ),
        )

        task(id, RecordingRemuxer()).run()

        assertTrue(hls.urls.toString(), "/v/media.m3u8?t=NEW" in hls.urls)
        assertFalse("/v/media.m3u8?t=OLD" in hls.urls)
        assertEquals(url("/v/media.m3u8?t=NEW"), store.get(id)!!.streamVideoUrl)
    }

    @Test
    fun withoutAMasterTheStoredAddressesAreKept() = runBlocking {
        hls.mount("/v", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        val id = store.insert(
            DownloadEntity(
                url = url("/gone/master.m3u8"), fileName = "clip.mp4", category = FileCategory.VIDEO, status = DownloadStatus.DOWNLOADING, connections = 2,
                createdAt = 0, folder = "Download", kind = DownloadKind.STREAM, streamVideoUrl = url("/v/media.m3u8"),
            ),
        )

        task(id, RecordingRemuxer()).run()

        assertEquals(url("/v/media.m3u8"), store.get(id)!!.streamVideoUrl)
    }

    /** A master, its one quality and three parts, every link signed with [token]; links signed otherwise are refused. */
    private fun signed(token: String, parts: Int = 3) {
        hls.token = token
        hls.put("/s/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nmedia.m3u8?t=$token\n")
        val list = (0 until parts).joinToString("") { "#EXTINF:2,\nseg$it.ts?t=$token\n" }
        hls.put("/s/media.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:2\n$list#EXT-X-ENDLIST\n")
    }

    private suspend fun newSignedStream(connections: Int): Long {
        hls.mount("/s", "ts", listOf("seg0.ts", "seg1.ts", "seg2.ts"))
        signed("A")
        val id = newStream("/s/media.m3u8?t=A", connections = connections)
        store.update(id) { it.copy(url = url("/s/master.m3u8")) }
        return id
    }

    @Test
    fun linksThatRunOutHalfwayAreReadAgainAndTheStreamFinishes() = runBlocking {
        for (connections in listOf(1, 3)) {
            val id = newSignedStream(connections)
            // The first part arrives (any of them, with several connections); from then on only links
            // from a playlist read afresh are served.
            listOf("seg0", "seg1", "seg2").forEach { seg -> hls.after("/s/$seg.ts") { signed("B") } }
            val remux = RecordingRemuxer()

            val result = task(id, remux).run()

            assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), remux.calls.single().single())
            assertEquals(result.downloadedBytes, result.totalBytes)
            assertEquals("a resume starts from the fresh address", url("/s/media.m3u8?t=B"), store.get(id)!!.streamVideoUrl)
            hls.requests.clear()
        }
    }

    @Test
    fun aPartRefusedWithFreshLinksTooFailsAsExpired() = runBlocking {
        val id = newSignedStream(connections = 1)
        hls.fail("/s/seg1.ts", 403, times = Int.MAX_VALUE)
        try {
            task(id, RecordingRemuxer()).run()
            fail("seg1 is refused every time")
        } catch (e: TransferException) {
            assertEquals(DownloadError.LINK_EXPIRED, e.error)
        }
        assertEquals("once, then with two fresh links", 3, hls.requestsFor("/s/seg1.ts").size)
    }

    @Test
    fun aPlaylistThatCameBackDifferentIsNotJoinedToTheOldParts() = runBlocking {
        val id = newSignedStream(connections = 1)
        hls.after("/s/seg0.ts") { signed("B", parts = 2) }
        try {
            task(id, RecordingRemuxer()).run()
            fail("the stream is another one now")
        } catch (e: TransferException) {
            assertEquals(DownloadError.FILE_CHANGED, e.error)
        }
    }

    @Test
    fun aHiccupWhileReadingFreshLinksIsTriedAgain() = runBlocking {
        val id = newSignedStream(connections = 1)
        hls.after("/s/seg0.ts") {
            signed("B")
            hls.fail("/s/master.m3u8", 503, times = 2)
        }
        val remux = RecordingRemuxer()

        task(id, remux).run()

        assertArrayEquals(concat(segs("ts", "seg0.ts", "seg1.ts", "seg2.ts")), remux.calls.single().single())
    }

    @Test
    fun freshLinksAreOfTheSameQualityWhenOnlyTheQueryTellsThemApart() = runBlocking {
        val id = newSignedStream(connections = 1)
        fun master(token: String) = hls.put(
            "/s/master.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nmedia.m3u8?q=360&t=$token\n#EXT-X-STREAM-INF:BANDWIDTH=2000\nmedia.m3u8?q=720&t=$token\n",
        )
        master("A")
        store.update(id) { it.copy(streamVideoUrl = url("/s/media.m3u8?q=720&t=A")) }
        hls.after("/s/seg0.ts") { signed("B"); master("B") }

        task(id, RecordingRemuxer()).run()

        assertEquals(url("/s/media.m3u8?q=720&t=B"), store.get(id)!!.streamVideoUrl)
    }

    @Test
    fun freshSubtitlesAreInTheLanguageThatWasChosen() = runBlocking {
        val id = newSignedStream(connections = 1)
        fun master(token: String) = hls.put(
            "/s/master.m3u8",
            "#EXTM3U\n" +
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",URI=\"track.vtt?kind=a&t=$token\"\n" +
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"Deutsch\",LANGUAGE=\"de\",URI=\"track.vtt?lang=de&t=$token\"\n" +
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"English\",LANGUAGE=\"en\",URI=\"track.vtt?lang=en&t=$token\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=1000,SUBTITLES=\"s\"\nmedia.m3u8?t=$token\n",
        )
        master("A")
        hls.put("/s/track.vtt", "WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n")
        store.update(id) { it.copy(subtitleUrl = url("/s/track.vtt?lang=en&t=A"), subtitleLanguage = "en") }
        hls.after("/s/seg0.ts") { signed("B"); master("B") }

        task(id, RecordingRemuxer()).run()

        assertEquals(listOf("/s/track.vtt?lang=en&t=B"), hls.urls.filter { it.startsWith("/s/track.vtt") })
        assertTrue(File(files.streamDir(id), StreamTask.SUBTITLES_FILE).readText().contains("Hello"))
    }

    @Test
    fun bareSoundIsJoinedWithoutTheTagsBetweenItsParts() = runBlocking {
        val frames = List(3) { i -> ByteArray(500) { (i * 50 + it % 50).toByte() } }
        val tag = PackedAudioTest.tagged(900_000)
        frames.forEachIndexed { i, f -> hls.put("/aac/s$i.aac", tag + f) }
        hls.put("/aac/media.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:4\n" + (0..2).joinToString("") { "#EXTINF:4,\ns$it.aac\n" } + "#EXT-X-ENDLIST\n")
        val remuxer = RecordingRemuxer()
        val id = newStream("/aac/media.m3u8")

        task(id, remuxer).run()

        // The first one stays: it says when the sound starts.
        assertArrayEquals(tag + concat(frames), files.partFile(id).readBytes())
    }

    @Test
    fun aLastSliverThatIsNotThereIsLeftOut() = runBlocking {
        fun mpd(seconds: String) = """<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="$seconds"><Period>
            <AdaptationSet mimeType="video/mp4"><SegmentTemplate media="s-${'$'}Number${'$'}.m4s" timescale="1" duration="4"/>
            <Representation id="v" bandwidth="1000" width="640" height="360" codecs="avc1.4d401e"/></AdaptationSet></Period></MPD>"""
        val parts = (1..2).map { n -> ByteArray(300) { n.toByte() }.also { hls.put("/dash/s-$n.m4s", it) } }
        hls.put("/dash/a.mpd", mpd("PT8.1S"))
        val video = (StreamLoader(client).probe(url("/dash/a.mpd"), null) as StreamProbe.Success).info.qualities.first().videoUrl
        val id = newStream("/dash/a.mpd")
        store.update(id) { it.copy(streamVideoUrl = video) }

        task(id, RecordingRemuxer()).run()
        assertArrayEquals(concat(parts), files.partFile(id).readBytes())

        // Most of a segment missing is a part missing.
        hls.put("/dash/b.mpd", mpd("PT11S"))
        val other = (StreamLoader(client).probe(url("/dash/b.mpd"), null) as StreamProbe.Success).info.qualities.first().videoUrl
        val failing = newStream("/dash/b.mpd")
        store.update(failing) { it.copy(streamVideoUrl = other) }
        val failure = runCatching { task(failing, RecordingRemuxer()).run() }.exceptionOrNull()
        assertEquals(DownloadError.NOT_FOUND, (failure as TransferException).error)
    }
}
