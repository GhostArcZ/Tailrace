package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.SegmentEntity
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.HttpProber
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random

class DownloadTaskTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val store = FakeDownloadStore()
    private lateinit var files: TempPartFiles

    @Before
    fun setUp() {
        server.start()
        files = TempPartFiles(temp.newFolder())
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun bytes(size: Int) = Random(SEED).nextBytes(size)

    private fun task(id: Long) = DownloadTask(
        id = id,
        store = store,
        client = client,
        prober = HttpProber(client),
        files = files,
        retry = RetryPolicy(delaysMs = listOf(10L, 20L, 30L)),
        flushIntervalMs = 50,
    )

    private suspend fun newDownload(connections: Int): Long = store.insert(
        DownloadEntity(
            url = server.url("/files/data.bin").toString(),
            fileName = "data.bin",
            category = FileCategory.OTHER,
            status = DownloadStatus.DOWNLOADING,
            connections = connections,
            createdAt = 0,
            folder = "Download",
        ),
    )

    @Test
    fun rangeServerSplitsIntoSegmentsAndAssemblesTheFile() = runBlocking {
        val body = bytes(8 * MIB + 123)
        val fileServer = FileServer(body)
        server.dispatcher = fileServer
        val id = newDownload(connections = 8)

        val result = task(id).run()

        assertArrayEquals(body, files.partFile(id).readBytes())
        assertEquals(body.size.toLong(), result.totalBytes)
        assertTrue(result.resumable)
        val ranges = fileServer.gets.map { it.headers["Range"] }
        assertEquals(8, ranges.size)
        assertEquals(8, ranges.toSet().size)
        assertTrue(fileServer.gets.all { it.headers["Accept-Encoding"] == "identity" })
        assertEquals(body.size.toLong(), store.segments(id).sumOf { it.written })
        assertEquals(body.size.toLong(), store.get(id)!!.downloadedBytes)
    }

    @Test
    fun serverWithoutRangesUsesOneConnection() = runBlocking {
        val body = bytes(3 * MIB)
        val fileServer = FileServer(body, supportsRanges = false)
        server.dispatcher = fileServer
        val id = newDownload(connections = 8)

        val result = task(id).run()

        assertArrayEquals(body, files.partFile(id).readBytes())
        assertFalse(result.resumable)
        assertEquals(1, store.segments(id).size)
        // One probe GET (Range: bytes=0-0, answered with 200) and one full download.
        assertEquals(listOf("bytes=0-0", null), fileServer.gets.map { it.headers["Range"] })
    }

    @Test
    fun resumeRequestsOnlyMissingBytesWithIfRange() = runBlocking {
        val body = bytes(2 * MIB)
        val fileServer = FileServer(body, etag = "\"abc\"")
        server.dispatcher = fileServer
        val id = preparePartial(body, etag = "\"abc\"", writtenFirst = 300_000, writtenSecond = 10)

        task(id).run()

        assertArrayEquals(body, files.partFile(id).readBytes())
        val half = body.size / 2
        assertEquals(
            setOf("bytes=300000-${half - 1}", "bytes=${half + 10}-${body.size - 1}"),
            fileServer.gets.map { it.headers["Range"] }.toSet(),
        )
        assertTrue(fileServer.gets.all { it.headers["If-Range"] == "\"abc\"" })
        assertTrue("HEAD probe must not run on resume", fileServer.requests.none { it.method == "HEAD" })
    }

    @Test
    fun fullResponseInsteadOf206MeansTheFileChanged() = runBlocking {
        val body = bytes(2 * MIB)
        // The server now serves a different version: If-Range fails and it answers 200.
        server.dispatcher = FileServer(body, etag = "\"new\"")
        val id = preparePartial(body, etag = "\"old\"", writtenFirst = 500_000, writtenSecond = 0)

        try {
            task(id).run()
            fail("expected FILE_CHANGED")
        } catch (e: TransferException) {
            assertEquals(DownloadError.FILE_CHANGED, e.error)
            assertFalse(e.retryable)
        }
        // Progress made before the failure is still saved.
        assertEquals(500_000L, store.segments(id)[0].written)
    }

    @Test
    fun midDownloadDisconnectsAreRetriedAndResumed() = runBlocking {
        val body = bytes(4 * MIB)
        val fileServer = FileServer(body, disconnects = 3)
        server.dispatcher = fileServer
        val id = newDownload(connections = 4)

        task(id).run()

        assertArrayEquals(body, files.partFile(id).readBytes())
        assertTrue("disconnected segments are requested again", fileServer.gets.size > 4)
    }

    @Test
    fun progressThatDidNotChangeIsNotSavedAgain() = runBlocking {
        server.dispatcher = FileServer(bytes(2 * MIB), stallBody = true)
        val id = newDownload(connections = 2)
        val job = launch(Dispatchers.IO) { task(id).run() }

        // Twenty of its intervals.
        delay(1_000)
        job.cancelAndJoin()

        assertEquals(1, store.progressSaves)
    }

    @Test
    fun cancellingStopsAStalledTransferPromptly() = runBlocking {
        val fileServer = FileServer(bytes(2 * MIB), stallBody = true)
        server.dispatcher = fileServer
        val id = newDownload(connections = 2)
        val job = launch(Dispatchers.IO) { task(id).run() }
        withTimeout(5_000) { while (fileServer.gets.size < 2) delay(10) }
        delay(200)
        val started = System.nanoTime()
        job.cancelAndJoin()
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("cancel took $tookMs ms", tookMs < 2_000)
    }

    @Test
    fun progressIsPersistedWhileRunning() = runBlocking {
        val body = bytes(2 * MIB)
        server.dispatcher = FileServer(body)
        val id = newDownload(connections = 2)
        task(id).run()
        assertTrue(store.progressSaves >= 1)
    }

    @Test
    fun aDeletedPartIsDownloadedAgainInsteadOfSavedWithHoles() = runBlocking {
        val body = bytes(2 * MIB)
        server.dispatcher = FileServer(body)
        val id = preparePartial(body, "\"v1\"", writtenFirst = 300_000, writtenSecond = 200_000)
        // Deleted in a file manager while the download was paused: the progress saved is now wrong.
        files.partFile(id).delete()

        task(id).run()

        assertArrayEquals(body, files.partFile(id).readBytes())
    }

    @Test
    fun aPartLongerThanTheFileIsCutToItsSize() = runBlocking {
        val body = bytes(2 * MIB)
        server.dispatcher = FileServer(body)
        val id = preparePartial(body, "\"v1\"", writtenFirst = 300_000, writtenSecond = 200_000)
        RandomAccessFile(files.partFile(id), "rw").use { it.setLength(body.size + 4096L) }

        task(id).run()

        assertArrayEquals(body, files.partFile(id).readBytes())
    }

    @Test
    fun anotherSizeMeansTheFileChangedEvenWithoutAnEtag() = runBlocking {
        // No ETag and no date were ever given, so no If-Range is sent and the server answers 206
        // happily: the total in Content-Range is the only sign that this is another file.
        val body = bytes(2 * MIB)
        val id = preparePartial(body, etag = "\"abc\"", writtenFirst = 500_000, writtenSecond = 0)
        store.update(id) { it.copy(etag = null) }
        server.dispatcher = FileServer(bytes(2 * MIB + 5_000))

        try {
            task(id).run()
            fail("expected FILE_CHANGED")
        } catch (e: TransferException) {
            assertEquals(DownloadError.FILE_CHANGED, e.error)
            assertFalse(e.retryable)
        }
    }

    @Test
    fun aFileOfUnknownSizeEndsWhereTheLastTryEnded() = runBlocking {
        // An earlier try (the server sent something longer then) left more in the part than the file has.
        val body = bytes(300_000)
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): mockwebserver3.MockResponse =
                if (request.method == "HEAD") {
                    mockwebserver3.MockResponse.Builder().code(405).build()
                } else {
                    // Chunked: no Content-Length, so the size stays unknown.
                    mockwebserver3.MockResponse.Builder().code(200).chunkedBody(okio.Buffer().write(body), 8 * 1024).build()
                }
        }
        val id = newDownload(connections = 1)
        val part = files.partFile(id).apply { parentFile?.mkdirs() }
        part.writeBytes(ByteArray(500_000) { 7 })
        store.update(id) { it.copy(partLocation = part.absolutePath) }

        val result = task(id).run()

        assertArrayEquals(body, part.readBytes())
        assertEquals(body.size.toLong(), result.totalBytes)
    }

    /** A resumable download with two segments partly on disk, as after process death. */
    private suspend fun preparePartial(body: ByteArray, etag: String, writtenFirst: Long, writtenSecond: Long): Long {
        val half = body.size / 2L
        val id = store.insert(
            DownloadEntity(
                url = server.url("/files/data.bin").toString(),
                fileName = "data.bin",
                category = FileCategory.OTHER,
                status = DownloadStatus.DOWNLOADING,
                totalBytes = body.size.toLong(),
                resumable = true,
                etag = etag,
                connections = 2,
                createdAt = 0,
                folder = "Download",
            ),
        )
        store.replaceSegments(
            id,
            listOf(
                SegmentEntity(id, 0, 0, half - 1, writtenFirst),
                SegmentEntity(id, 1, half, body.size - 1L, writtenSecond),
            ),
        )
        RandomAccessFile(files.partFile(id).apply { parentFile?.mkdirs() }, "rw").use { raf ->
            raf.setLength(body.size.toLong())
            raf.seek(0)
            raf.write(body, 0, writtenFirst.toInt())
            raf.seek(half)
            raf.write(body, half.toInt(), writtenSecond.toInt())
        }
        return id
    }

    private companion object {
        const val MIB = 1 shl 20
        const val SEED = 42
    }

    private fun page() = object : mockwebserver3.Dispatcher() {
        override fun dispatch(request: mockwebserver3.RecordedRequest) =
            mockwebserver3.MockResponse.Builder().addHeader("Content-Type", "text/html; charset=utf-8")
                .apply { if (request.method != "HEAD") body("<html>This link has expired</html>") }.build()
    }

    @Test
    fun aPageInPlaceOfTheFileIsAnExpiredLinkNotAFinishedDownload() = runBlocking {
        server.dispatcher = page()
        val id = newDownload(connections = 4)
        store.update(id) { it.copy(fileName = "film.mp4", mimeType = "video/mp4") }
        try {
            task(id).run()
            fail("saved a page as the film")
        } catch (e: TransferException) {
            assertEquals(DownloadError.LINK_EXPIRED, e.error)
            assertFalse(e.retryable)
        }
    }

    @Test
    fun aPageInPlaceOfTheRestOfAFileIsAnExpiredLink() = runBlocking {
        val body = bytes(3 * MIB)
        // Checked while it was still good, and run out by the time the file is asked for.
        val file = FileServer(body, supportsRanges = false)
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest) =
                if (request.method == "HEAD" || request.headers["Range"] == "bytes=0-0") file.dispatch(request) else page().dispatch(request)
        }
        val id = newDownload(connections = 1)
        try {
            task(id).run()
            fail("saved a page as the file")
        } catch (e: TransferException) {
            assertEquals(DownloadError.LINK_EXPIRED, e.error)
        }
    }

    @Test
    fun aPageDownloadedOnPurposeIsSaved() = runBlocking {
        server.dispatcher = page()
        val id = newDownload(connections = 1)
        store.update(id) { it.copy(fileName = "article.html", mimeType = "text/html") }
        task(id).run()
        assertTrue(files.partFile(id).readText().contains("expired"))
    }

    @Test
    fun aServerThatIgnoresRangesAfterAllIsAskedForTheWholeFile() = runBlocking {
        val body = bytes(8 * MIB)
        // The check for ranges is answered as if they worked; every real request gets the whole file.
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): mockwebserver3.MockResponse {
                val b = mockwebserver3.MockResponse.Builder().addHeader("ETag", "\"v1\"")
                if (request.method == "HEAD") b.addHeader("Accept-Ranges", "bytes")
                return b.code(200).body(okio.Buffer().write(body)).build()
            }
        }
        val id = newDownload(connections = 4)

        val done = withTimeout(30_000) { task(id).run() }

        assertArrayEquals(body, files.partFile(id).readBytes())
        assertFalse("can't be resumed", done.resumable)
        assertEquals(1, store.segments(id).size)
        assertEquals(body.size.toLong(), store.get(id)!!.downloadedBytes)
    }
}
