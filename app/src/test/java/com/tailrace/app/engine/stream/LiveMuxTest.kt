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
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import kotlin.concurrent.thread

/** The MP4 made while the parts come in, and what happens when that doesn't work out. */
class LiveMuxTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val store = FakeDownloadStore()
    private val hls = HlsServer()
    private lateinit var files: TempPartFiles
    private val parts = listOf("seg0.ts", "seg1.ts", "seg2.ts")
    private val video by lazy { concat("ts", *parts.toTypedArray()) }

    @Before
    fun setUp() {
        server.start()
        server.dispatcher = hls
        files = TempPartFiles(temp.newFolder())
        hls.mount("/ts", "ts", parts + "media.m3u8")
    }

    @After
    fun tearDown() = server.close()

    private fun concat(dir: String, vararg names: String) = HlsFixtures.saved(names.map { HlsFixtures.bytes("$dir/$it") })

    private fun task(id: Long, remuxer: Remuxer, freeSpace: (File) -> Long = { Long.MAX_VALUE }) = StreamTask(
        id = id, store = store, client = client, loader = StreamLoader(client), files = files, remuxer = remuxer,
        retry = RetryPolicy(delaysMs = listOf(10L, 20L, 30L)), flushIntervalMs = 20, freeSpace = freeSpace,
    )

    private suspend fun newStream(video: String = "/ts/media.m3u8", audio: String? = null): Long = store.insert(
        DownloadEntity(
            url = server.url(video).toString(), fileName = "clip.mp4", mimeType = "video/mp4", category = FileCategory.VIDEO,
            status = DownloadStatus.DOWNLOADING, connections = 1, createdAt = 0, folder = "Download", kind = DownloadKind.STREAM,
            streamVideoUrl = server.url(video).toString(), streamAudioUrl = audio?.let { server.url(it).toString() },
        ),
    )

    private suspend fun until(what: () -> Boolean) = withTimeout(5_000) { while (!what()) delay(5) }

    @Test
    fun `the video is combined while its last part is still on the way`() = runBlocking {
        // Joining rests for a second between two parts: the last one has to take longer than that.
        hls.slow("/ts/seg2.ts", 3_000)
        val id = newStream()
        val remux = GrowingRemuxer()
        val job = launch(Dispatchers.IO) { task(id, remux).run() }

        until { remux.read.get() >= HlsFixtures.bytes("ts/seg0.ts").size + HlsFixtures.bytes("ts/seg1.ts").size }
        assertFalse("not all is here yet", StreamTask.hasAllParts(files.streamDir(id)))
        job.join()

        assertArrayEquals(video, files.partFile(id).readBytes())
        assertEquals(1, remux.started.get())
        assertTrue("nothing left to combine", remux.whole.calls.isEmpty())
        val dir = files.streamDir(id)
        assertFalse("written where it is to be, not copied there", File(dir, StreamTask.MUXED_FILE).exists())
        assertTrue("the joined track stays until the download is done", File(dir, "t0-g0.join").exists())
    }

    @Test
    fun `a video combined during the download isn't combined again when saving it failed`() = runBlocking {
        val id = newStream()
        val remux = GrowingRemuxer()
        task(id, remux).run()
        hls.requests.clear()

        val again = task(id, remux).run()

        assertEquals(1, remux.started.get())
        assertTrue(remux.whole.calls.isEmpty())
        assertTrue("no network needed: ${hls.requests}", hls.requests.isEmpty())
        assertArrayEquals(video, files.partFile(id).readBytes())
        assertEquals(video.size.toLong(), again.totalBytes)
    }

    @Test
    fun `a video lost from its place after it was combined is combined again from the joined tracks`() = runBlocking {
        val id = newStream()
        task(id, GrowingRemuxer()).run()
        files.partFile(id).writeBytes(ByteArray(10))
        val remux = GrowingRemuxer()

        task(id, remux).run()

        assertArrayEquals(video, remux.whole.calls.single().single())
        assertArrayEquals(video, files.partFile(id).readBytes())
    }

    @Test
    fun `a destination that can't be written only costs the time saved`() = runBlocking {
        val id = newStream()
        val remux = GrowingRemuxer()
        var refused = 0
        files = object : TempPartFiles(temp.newFolder()) {
            override suspend fun prepare(download: DownloadEntity): String {
                if (refused++ == 0) throw TransferException(DownloadError.SAVE_FAILED, retryable = false)
                return super.prepare(download)
            }
        }

        task(id, remux).run()

        assertEquals(0, remux.started.get())
        assertArrayEquals(video, files.partFile(id).readBytes())
    }

    @Test
    fun `picture and sound come in side by side`() = runBlocking {
        val v = listOf("video_seg0.ts", "video_seg1.ts", "video_seg2.ts")
        val a = listOf("audio_seg0.ts", "audio_seg1.ts", "audio_seg2.ts", "audio_seg3.ts")
        hls.mount("/s", "split", v + a + listOf("video.m3u8", "audio.m3u8"))
        val id = newStream("/s/video.m3u8", "/s/audio.m3u8")
        val remux = GrowingRemuxer()

        task(id, remux).run()

        val order = hls.requests.filter { it.endsWith(".ts") }.map { it.removePrefix("/s/") }
        assertEquals(listOf("video_seg0.ts", "audio_seg0.ts"), order.take(2))
        assertTrue("$order", order.indexOf("audio_seg1.ts") < order.indexOf("video_seg2.ts"))
        assertArrayEquals(concat("split", *v.toTypedArray()) + concat("split", *a.toTypedArray()), files.partFile(id).readBytes())
        assertTrue(remux.whole.calls.isEmpty())
    }

    @Test
    fun `when it fails the video is combined at the end as before`() = runBlocking {
        val id = newStream()
        val remux = GrowingRemuxer(failWith = IOException("Couldn't combine the stream"))

        task(id, remux).run()

        assertEquals(1, remux.started.get())
        assertArrayEquals(video, remux.whole.calls.single().single())
        assertArrayEquals(video, files.partFile(id).readBytes())
    }

    @Test
    fun `one that ends early without saying so is not used`() = runBlocking {
        val id = newStream()
        val whole = RecordingRemuxer()
        val remux = object : Remuxer {
            override fun mux(inputs: List<List<File>>, output: FileDescriptor) = whole.mux(inputs, output)
            override fun muxGrowing(inputs: List<List<GrowingFile>>, output: FileDescriptor): Boolean {
                // Waits for the end, as the real one would, and has little to show for it.
                val file = inputs.single().single()
                var at = 0L
                val buffer = ByteArray(4096)
                while (true) at += file.readAt(at, buffer, 0, buffer.size).also { if (it < 0) break }
                FileOutputStream(output).write(ByteArray(100))
                return true
            }
        }

        task(id, remux).run()

        assertArrayEquals(video, whole.calls.single().single())
        assertArrayEquals(video, files.partFile(id).readBytes())
    }

    @Test
    fun `one that stops reading far into it is not used`() = runBlocking {
        val id = newStream()
        val whole = RecordingRemuxer()
        val remux = object : Remuxer {
            override fun mux(inputs: List<List<File>>, output: FileDescriptor) = whole.mux(inputs, output)
            override fun muxGrowing(inputs: List<List<GrowingFile>>, output: FileDescriptor): Boolean {
                val file = inputs.single().single()
                while (!file.isComplete) Thread.sleep(5)
                // More than half of it, which its size alone doesn't give away.
                val most = ByteArray(video.size * 7 / 10)
                var at = 0
                while (at < most.size) {
                    val n = file.readAt(at.toLong(), most, at, most.size - at)
                    file.read(at.toLong(), n)
                    at += n
                }
                FileOutputStream(output).write(most)
                return true
            }
        }

        task(id, remux).run()

        assertArrayEquals(video, whole.calls.single().single())
        assertArrayEquals(video, files.partFile(id).readBytes())
    }

    @Test
    fun `running out of memory only costs the time saved`() = runBlocking {
        val id = newStream()
        val whole = RecordingRemuxer()
        val remux = object : Remuxer {
            override fun mux(inputs: List<List<File>>, output: FileDescriptor) = whole.mux(inputs, output)
            override fun muxGrowing(inputs: List<List<GrowingFile>>, output: FileDescriptor): Boolean = throw OutOfMemoryError("a big sample")
        }

        task(id, remux).run()

        assertArrayEquals(video, whole.calls.single().single())
        assertArrayEquals(video, files.partFile(id).readBytes())
    }

    @Test
    fun `a pause ends it at once, and the next start begins it again`() = runBlocking {
        hls.slow("/ts/seg2.ts", 8_000)
        val id = newStream()
        val remux = GrowingRemuxer()
        val job = launch(Dispatchers.IO) { task(id, remux).run() }
        until { remux.read.get() > 0 }

        withTimeout(2_000) { job.cancelAndJoin() }

        val dir = files.streamDir(id)
        assertEquals("its room is free again", 0L, files.partFile(id).length())
        hls.slow("/ts/seg2.ts", 0)
        val asked = hls.requestsFor("/ts/seg0.ts").size
        task(id, remux).run()

        assertEquals("the first part isn't fetched again", asked, hls.requestsFor("/ts/seg0.ts").size)
        assertEquals(2, remux.started.get())
        assertArrayEquals(video, files.partFile(id).readBytes())
        assertTrue(remux.whole.calls.isEmpty())
    }

    @Test
    fun `without room for both the tracks and the video it isn't begun`() = runBlocking {
        val id = newStream()
        val remux = GrowingRemuxer()

        task(id, remux, freeSpace = { video.size / 2L }).run()

        assertEquals(0, remux.started.get())
        assertArrayEquals(video, files.partFile(id).readBytes())
    }

    @Test
    fun `it gives its room back when the room runs short`() = runBlocking {
        hls.slow("/ts/seg1.ts", 300)
        hls.slow("/ts/seg2.ts", 300)
        val id = newStream()
        val remux = GrowingRemuxer()
        var free = Long.MAX_VALUE
        val job = launch(Dispatchers.IO) { task(id, remux, freeSpace = { free }).run() }
        until { remux.read.get() > 0 }
        free = 1_000

        job.join()

        assertEquals("not begun again", 1, remux.started.get())
        assertEquals(1, remux.whole.calls.size)
        assertArrayEquals(video, files.partFile(id).readBytes())
    }

    @Test
    fun `a growing file is read as it grows, across its new name`() {
        val old = File(temp.root, "a.tmp")
        val new = File(temp.root, "a")
        val growing = GrowingFile(old, new)
        val bytes = ByteArray(100_000) { (it * 31).toByte() }
        val read = java.io.ByteArrayOutputStream()
        val reader = thread {
            val buffer = ByteArray(3_000)
            while (true) {
                val n = growing.readAt(read.size().toLong(), buffer, 0, buffer.size)
                if (n < 0) break
                read.write(buffer, 0, n)
            }
        }
        assertEquals("not known yet", -1L, growing.size)
        FileOutputStream(old).use { out ->
            for (from in bytes.indices step 10_000) {
                out.write(bytes, from, 10_000)
                growing.grew(from + 10_000L, complete = false)
                Thread.sleep(2)
            }
        }
        assertTrue(old.renameTo(new))
        growing.grew(bytes.size.toLong(), complete = true)
        reader.join(5_000)

        assertArrayEquals(bytes, read.toByteArray())
        assertEquals(bytes.size.toLong(), growing.size)
        assertFalse(growing.isStopped)
    }

    @Test
    fun `a growing file that was put to rest is opened again`() {
        val file = File(temp.root, "b").apply { writeBytes(ByteArray(100) { it.toByte() }) }
        val growing = GrowingFile(file)
        growing.grew(100, complete = true)
        val buffer = ByteArray(50)
        assertEquals(50, growing.readAt(0, buffer, 0, 50))
        growing.rest()
        assertEquals(50, growing.readAt(50, buffer, 0, 50))
        assertEquals(50.toByte(), buffer[0])
        assertFalse(growing.isStopped)
    }

    @Test
    fun `closing a growing file lets its reader go`() {
        val growing = GrowingFile(File(temp.root, "never"))
        var got = 0
        val reader = thread { got = growing.readAt(0, ByteArray(10), 0, 10) }
        Thread.sleep(50)
        growing.close()
        reader.join(2_000)
        assertFalse(reader.isAlive)
        assertEquals(-1, got)
        assertTrue(growing.isStopped)
    }
}
