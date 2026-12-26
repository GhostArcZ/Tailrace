package com.tailrace.app.engine.http

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.DownloadTask
import com.tailrace.app.engine.FakeDownloadStore
import com.tailrace.app.engine.FileServer
import com.tailrace.app.engine.RetryPolicy
import com.tailrace.app.engine.TempPartFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** A download's connections are real ones on servers that speak HTTP/2, and servers that take nothing else still work. */
class SeparateConnectionsTest {
    @get:Rule val temp = TemporaryFolder()

    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val server = MockWebServer().apply {
        useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
    }
    private val usual = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build().let {
        OkHttpClient.Builder().sslSocketFactory(it.sslSocketFactory(), it.trustManager).build()
    }
    private val client = usual.withSeparateConnections()
    private val seen = CopyOnWriteArrayList<RecordedRequest>()

    @After fun tearDown() = server.close()

    private fun serve(answer: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                return answer(request)
            }
        }
        server.start()
    }

    private suspend fun get(path: String = "/file", with: OkHttpClient = client): Pair<Int, String> =
        with.executeCancellable(Request.Builder().url(server.url(path)).build()) { it.code to it.body.string() }

    private val RecordedRequest.isHttp2 get() = version == "HTTP/2"

    @Test
    fun `each connection of a download is one of its own`() = runBlocking {
        val body = Random(1).nextBytes(4 shl 20)
        val files = FileServer(body).apply { throttleBytes = 256L * 1024 }
        server.dispatcher = files
        server.start()
        val store = FakeDownloadStore()
        val parts = TempPartFiles(temp.newFolder())
        val id = store.insert(
            DownloadEntity(
                url = server.url("/data.bin").toString(), fileName = "data.bin", category = FileCategory.OTHER,
                status = DownloadStatus.DOWNLOADING, connections = 4, createdAt = 0, folder = "Download",
            ),
        )
        DownloadTask(id = id, store = store, client = client, prober = HttpProber(usual), files = parts, retry = RetryPolicy()).run()

        assertArrayEquals(body, parts.partFile(id).readBytes())
        val ranges = files.gets.filter { !it.isHttp2 }
        assertEquals(4, ranges.map { it.connectionIndex }.toSet().size)
    }

    @Test
    fun `a server that takes only HTTP 2 is asked the usual way, and stays so`() = runBlocking {
        serve { MockResponse(code = if (it.isHttp2) 200 else 505, body = "data") }

        assertEquals(200 to "data", get())
        assertEquals(200 to "data", get())
        assertEquals(listOf(false, true, true), seen.map { it.isHttp2 })
    }

    @Test
    fun `a server that drops HTTP 1 connections is asked the usual way`() = runBlocking {
        serve {
            if (it.isHttp2) MockResponse(body = "data") else MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build()
        }
        assertEquals(200 to "data", get())
    }

    @Test
    fun `a refusal both ways is reported and nothing is learned from it`() = runBlocking {
        serve { MockResponse(code = 403) }
        assertEquals(403, get().first)
        assertEquals(403, get().first)
        // Asked both ways again: the next link of this host may well work on its own connection.
        assertEquals(listOf(false, true, false, true), seen.map { it.isHttp2 })
    }

    @Test
    fun `once a server took separate connections, a refusal is about something else`() = runBlocking {
        serve { MockResponse(code = if (it.url.encodedPath == "/gone") 403 else 200) }
        assertEquals(200, get().first)
        assertEquals(403, get("/gone").first)
        assertTrue(seen.none { it.isHttp2 })
        assertEquals(2, seen.size)
    }

    @Test
    fun `a server that says when to come back is not asked again at once`() = runBlocking {
        serve { MockResponse.Builder().code(429).addHeader("Retry-After", "30").build() }
        assertEquals(429, get().first)
        assertEquals(1, seen.size)
    }

    @Test
    fun `cancelling ends a request made the usual way`() = runBlocking {
        serve {
            if (it.isHttp2) MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).body("late").build() else MockResponse(code = 505)
        }
        val job = launch(Dispatchers.IO) { runCatching { get() } }
        withTimeout(10_000) { while (seen.none { it.isHttp2 }) delay(20) }
        withTimeout(5_000) { job.cancelAndJoin() }
    }

    @Test
    fun `requests at once to a server that takes only HTTP 2 all succeed`() = runBlocking {
        serve { MockResponse(code = if (it.isHttp2) 200 else 505, body = "data") }
        val all = List(6) { async(Dispatchers.IO) { get("/$it") } }.awaitAll()
        assertTrue(all.all { it == 200 to "data" })
    }
}
