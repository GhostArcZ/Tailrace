package com.tailrace.app.engine

import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.HttpProber
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HttpProberTest {
    private val server = MockWebServer()
    private val prober = HttpProber(OkHttpClient())

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    private fun respond(block: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = block(request)
        }
    }

    @Test
    fun headWithRangesAndContentDisposition() = runBlocking {
        respond {
            MockResponse.Builder()
                .addHeader("Content-Length", "1218000000")
                .addHeader("Accept-Ranges", "bytes")
                .addHeader("ETag", "\"e1\"")
                .addHeader("Content-Type", "video/mp4")
                .addHeader("Content-Disposition", "attachment; filename*=UTF-8''mountain%20trail.mp4")
                .build()
        }
        val result = (prober.probe(server.url("/dl?id=7").toString()) as ProbeOutcome.Success).result
        assertEquals("mountain trail.mp4", result.fileName)
        assertEquals(1_218_000_000L, result.totalBytes)
        assertTrue(result.resumable)
        assertEquals("\"e1\"", result.etag)
        assertEquals(FileCategory.VIDEO, result.category)
    }

    @Test
    fun aLinkSignedForGetOnlyIsAskedAgainWithAGet() = runBlocking {
        // S3 and CloudFront sign the method: HEAD on a link signed for GET is a 403.
        respond { request ->
            when (request.method) {
                "HEAD" -> MockResponse.Builder().code(403).build()
                else -> MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 0-0/5000").body("x").build()
            }
        }
        val result = (prober.probe(server.url("/signed/file.zip?X-Amz-Signature=abc").toString()) as ProbeOutcome.Success).result
        assertEquals(5000L, result.totalBytes)
        assertTrue(result.resumable)
    }

    @Test
    fun aGetRefusedTooIsTheAnswer() = runBlocking {
        respond { MockResponse.Builder().code(403).build() }
        assertEquals(ProbeOutcome.HttpError(403), prober.probe(server.url("/private/file.zip").toString()))
    }

    @Test
    fun headRefusedFallsBackToOneByteRange() = runBlocking {
        respond { request ->
            when (request.method) {
                "HEAD" -> MockResponse.Builder().code(405).build()
                else -> MockResponse.Builder()
                    .code(206)
                    .addHeader("Content-Range", "bytes 0-0/5000")
                    .body("x")
                    .build()
            }
        }
        val result = (prober.probe(server.url("/files/archive.zip").toString()) as ProbeOutcome.Success).result
        assertEquals(5000L, result.totalBytes)
        assertTrue(result.resumable)
        assertEquals("archive.zip", result.fileName)
        assertEquals(FileCategory.ARCHIVE, result.category)
    }

    @Test
    fun followsRedirectsAndReportsTheFinalUrl() = runBlocking {
        respond { request ->
            if (request.url.encodedPath == "/old") {
                MockResponse.Builder().code(302).addHeader("Location", "/new/report.pdf").build()
            } else {
                MockResponse.Builder().addHeader("Content-Length", "10").addHeader("Accept-Ranges", "bytes").build()
            }
        }
        val result = (prober.probe(server.url("/old").toString()) as ProbeOutcome.Success).result
        assertTrue(result.finalUrl.endsWith("/new/report.pdf"))
        assertEquals("report.pdf", result.fileName)
    }

    @Test
    fun errorsAndBadInput() = runBlocking {
        respond { MockResponse.Builder().code(403).build() }
        assertEquals(ProbeOutcome.HttpError(403), prober.probe(server.url("/secret").toString()))
        assertEquals(ProbeOutcome.InvalidUrl, prober.probe("ftp://example.com/file"))
    }

    @Test
    fun aCheckThatIsCancelledDoesNotWaitForTheServer() = runBlocking {
        respond { MockResponse.Builder().headersDelay(8, java.util.concurrent.TimeUnit.SECONDS).build() }
        val job = launch(kotlinx.coroutines.Dispatchers.IO) { prober.probe(server.url("/slow.bin").toString()) }
        kotlinx.coroutines.withTimeout(5_000) { while (server.requestCount == 0) kotlinx.coroutines.delay(10) }

        val took = kotlin.system.measureTimeMillis { kotlinx.coroutines.withTimeout(5_000) { job.cancelAndJoin() } }

        assertTrue("stopped in $took ms, not when the server answered", took < 1_000)
    }

    @Test
    fun zeroByteFileWith416RangeIsEmptySuccess() = runBlocking {
        respond { request ->
            when (request.method) {
                "HEAD" -> MockResponse.Builder().code(405).build()
                else -> MockResponse.Builder()
                    .code(416)
                    .addHeader("Content-Range", "bytes */0")
                    .addHeader("Content-Type", "text/plain")
                    .build()
            }
        }
        val result = (prober.probe(server.url("/files/empty.txt").toString()) as ProbeOutcome.Success).result
        assertEquals(0L, result.totalBytes)
        assertEquals("empty.txt", result.fileName)
    }

    @Test
    fun aHeadThatSaysZeroBytesIsCheckedWithAGet() = runBlocking {
        respond { request ->
            when (request.method) {
                "HEAD" -> MockResponse.Builder().addHeader("Content-Length", "0").addHeader("Accept-Ranges", "bytes").build()
                else -> MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 0-0/5000").body("x").build()
            }
        }
        val result = (prober.probe(server.url("/file.bin").toString()) as ProbeOutcome.Success).result
        assertEquals(5000L, result.totalBytes)
    }

    private fun nameOf(path: String, type: String, disposition: String? = null): String = runBlocking {
        respond {
            MockResponse.Builder().addHeader("Content-Length", "10").addHeader("Accept-Ranges", "bytes").addHeader("Content-Type", type)
                .apply { disposition?.let { addHeader("Content-Disposition", it) } }
                .build()
        }
        (prober.probe(server.url(path).toString()) as ProbeOutcome.Success).result.fileName
    }

    @Test
    fun aLinkWithoutAnExtensionIsNamedByItsType() {
        assertEquals("42.pdf", nameOf("/reports/42", "application/pdf"))
        assertEquals("with parameters", "42.pdf", nameOf("/reports/42", "application/pdf; charset=binary"))
        assertEquals("a version is no extension", "release-1.2.zip", nameOf("/release-1.2", "application/zip"))
        assertEquals("a script's name", "download.pdf", nameOf("/download.php?id=3", "application/pdf"))
        assertEquals("the server's own name", "summary.pdf", nameOf("/x", "application/pdf", "attachment; filename=summary"))
    }

    @Test
    fun aNameThatSaysWhatItIsStaysAsItIs() {
        assertEquals("photo.jpeg", nameOf("/photo.jpeg", "image/jpeg"))
        assertEquals("backup.tar.gz", nameOf("/backup.tar.gz", "application/x-gzip"))
        assertEquals("a page", "index.php", nameOf("/index.php", "text/html"))
        assertEquals("a type that says nothing", "blob", nameOf("/blob", "application/octet-stream"))
    }

    @Test
    fun plainTextSaysNothingAboutTheName() {
        assertEquals("Makefile", nameOf("/Makefile", "text/plain"))
        assertEquals("Makefile", nameOf("/x", "text/plain; charset=utf-8", "attachment; filename=\"Makefile\""))
        assertEquals("a script's source", "index.php", nameOf("/main/index.php", "text/plain; charset=utf-8"))
    }

    @Test
    fun aNumberAfterAnExtensionBelongsToTheName() {
        assertEquals("movie.7z.001", nameOf("/movie.7z.001", "application/x-7z-compressed"))
        assertEquals("clip.mp4.002", nameOf("/clip.mp4.002", "video/mp4"))
        assertEquals("libz.so.1.3", nameOf("/libz.so.1.3", "application/gzip"))
        assertEquals("only a version", "tool-1.2.3.zip", nameOf("/tool-1.2.3", "application/zip"))
    }

    @Test
    fun theNameTheSiteUsesIsKeptForItsChecksumFile() = runBlocking {
        respond { MockResponse.Builder().addHeader("Content-Length", "10").addHeader("Accept-Ranges", "bytes").addHeader("Content-Type", "application/gzip").build() }
        val result = (prober.probe(server.url("/dist/tool").toString()) as ProbeOutcome.Success).result
        assertEquals("tool.gz", result.fileName)
        assertEquals("tool", result.publishedName)
    }

    @Test
    fun peekingNeverAsksForTheFile() = runBlocking {
        val methods = java.util.concurrent.CopyOnWriteArrayList<String>()
        var code = 200
        respond {
            methods += it.method.orEmpty()
            MockResponse.Builder().code(code).addHeader("Content-Length", "5000000").addHeader("Content-Type", "video/mp4").build()
        }
        val url = server.url("/once/film.mp4").toString()
        val result = (prober.peek(url) as ProbeOutcome.Success).result
        assertEquals(5_000_000L, result.totalBytes)
        assertEquals("it didn't say that it gives parts", false, result.resumable)
        code = 405
        assertEquals("the server won't say", null, prober.peek(url))
        code = 404
        assertEquals(ProbeOutcome.HttpError(404), prober.peek(url))
        assertEquals(listOf("HEAD", "HEAD", "HEAD"), methods)
    }

    @Test
    fun aServerThatDropsHeadRequestsIsAskedForOneByte() = runBlocking {
        respond { request ->
            if (request.method == "HEAD") {
                MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build()
            } else {
                MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 0-0/500").body("x").build()
            }
        }
        val result = (prober.probe(server.url("/a.zip").toString()) as ProbeOutcome.Success).result
        assertEquals(500L, result.totalBytes)
        assertEquals(null, prober.peek(server.url("/a.zip").toString()))
    }

    /** Some servers leave a HEAD unanswered: it isn't waited for as long as an answer may take. */
    @Test
    fun aServerThatNeverAnswersHeadIsAskedWithAGet() = runBlocking {
        respond { request ->
            if (request.method == "HEAD") MockResponse.Builder().headersDelay(60, java.util.concurrent.TimeUnit.SECONDS).build()
            else MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 0-0/5000").addHeader("Content-Type", "video/mp4").body("x").build()
        }
        val started = System.nanoTime()
        val outcome = HttpProber(OkHttpClient.Builder().readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()).probe(server.url("/film.mp4").toString())
        assertEquals(5000L, (outcome as ProbeOutcome.Success).result.totalBytes)
        assertTrue(System.nanoTime() - started < 15_000_000_000L)
    }

    @Test
    fun whenABusyServerSaysToAskAgainIsPassedOn() = runBlocking {
        respond { MockResponse.Builder().code(503).addHeader("Retry-After", "7").build() }
        assertEquals(ProbeOutcome.HttpError(503, retryAfterSeconds = 7), prober.probe(server.url("/a.zip").toString()))
    }

    @Test
    fun aVeryLongNameKeepsItsExtension() {
        val name = com.tailrace.app.engine.http.HttpHeaders.sanitizeFileName("a".repeat(300) + ".mp4")
        assertEquals("a".repeat(196) + ".mp4", name)
        assertEquals(200, com.tailrace.app.engine.http.HttpHeaders.sanitizeFileName("b".repeat(300)).length)
    }
}
