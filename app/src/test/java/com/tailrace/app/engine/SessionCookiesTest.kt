package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.http.SessionCookieInterceptor
import com.tailrace.app.engine.http.SessionCookies
import com.tailrace.app.engine.http.session
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** The browser's cookies, user agent and referrer reaching the engine's requests. */
class SessionCookiesTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()

    /** Cookies by host, like the WebView's store; remembers what responses set. */
    private class FakeCookies(private val byHost: Map<String, String>) : SessionCookies {
        val stored = mutableListOf<Pair<String, List<String>>>()
        override fun headerFor(url: HttpUrl, privateSession: String?): String? = byHost[url.host]
        override fun store(url: HttpUrl, setCookieHeaders: List<String>, privateSession: String?) {
            stored += url.host to setCookieHeaders
        }
    }

    private fun client(cookies: SessionCookies) =
        OkHttpClient.Builder().addNetworkInterceptor(SessionCookieInterceptor(cookies)).build()

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    private fun respond(block: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = block(request)
        }
    }

    @Test
    fun requestsWithoutASessionNeverGetCookies() {
        respond { MockResponse.Builder().addHeader("Set-Cookie", "x=1").build() }
        val cookies = FakeCookies(mapOf("localhost" to "sid=abc", "127.0.0.1" to "sid=abc"))
        client(cookies).newCall(Request.Builder().url(server.url("/f")).build()).execute().close()
        assertNull(server.takeRequest().headers["Cookie"])
        assertTrue("a plain download must not touch the browser's cookies", cookies.stored.isEmpty())
    }

    /** A page can store any text in a cookie; the WebView hands it back as it is, and the request must still go. */
    @Test
    fun aCookieWithCharactersOutsideAsciiIsSentAsIs() {
        respond { MockResponse.Builder().build() }
        val cookies = FakeCookies(mapOf(server.hostName to "name=café; sid=abc"))
        val session = BrowserSession("TestAgent/1.0", "https://example.com/files")
        client(cookies).newCall(Request.Builder().url(server.url("/f")).session(session).build()).execute().close()
        val sent = server.takeRequest()
        assertEquals("name=café; sid=abc", sent.headers["Cookie"])
    }

    @Test
    fun aCookieWithALineBreakIsNotSent() {
        respond { MockResponse.Builder().build() }
        val cookies = FakeCookies(mapOf(server.hostName to "sid=abc\r\nX-Injected: 1"))
        val session = BrowserSession("TestAgent/1.0", "https://example.com/files")
        client(cookies).newCall(Request.Builder().url(server.url("/f")).session(session).build()).execute().close()
        val sent = server.takeRequest()
        assertNull(sent.headers["Cookie"])
        assertNull(sent.headers["X-Injected"])
    }

    @Test
    fun aBrowserRequestCarriesCookiesAgentAndReferrer() {
        respond { MockResponse.Builder().build() }
        val cookies = FakeCookies(mapOf(server.hostName to "sid=abc; theme=dark"))
        val session = BrowserSession("TestAgent/1.0", "https://example.com/files")
        client(cookies).newCall(Request.Builder().url(server.url("/f")).session(session).build()).execute().close()
        val sent = server.takeRequest()
        assertEquals("sid=abc; theme=dark", sent.headers["Cookie"])
        assertEquals("TestAgent/1.0", sent.headers["User-Agent"])
        assertEquals("https://example.com/files", sent.headers["Referer"])
    }

    @Test
    fun eachRedirectHopGetsOnlyItsOwnHostsCookies() {
        // Same server under two names: "127.0.0.1" redirects to "localhost".
        val other = server.url("/final").newBuilder().host(if (server.hostName == "localhost") "127.0.0.1" else "localhost").build()
        respond { request ->
            if (request.url.encodedPath == "/start") {
                MockResponse.Builder().code(302).addHeader("Location", other.toString()).build()
            } else {
                MockResponse.Builder().build()
            }
        }
        val cookies = FakeCookies(mapOf("localhost" to "a=1", "127.0.0.1" to "b=2"))
        client(cookies).newCall(
            Request.Builder().url(server.url("/start")).session(BrowserSession(null, null)).build(),
        ).execute().close()
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals(cookies.byHostFor(first.url.host), first.headers["Cookie"])
        assertEquals(cookies.byHostFor(second.url.host), second.headers["Cookie"])
        assertFalse("a hop must not see another site's cookie", first.headers["Cookie"] == second.headers["Cookie"])
    }

    @Test
    fun aRedirectToAnotherServerIsToldTheSiteNotThePage() {
        val other = server.url("/final").newBuilder().host(if (server.hostName == "localhost") "127.0.0.1" else "localhost").build()
        respond { request ->
            when (request.url.encodedPath) {
                "/start" -> MockResponse.Builder().code(302).addHeader("Location", "/next").build()
                "/next" -> MockResponse.Builder().code(302).addHeader("Location", other.toString()).build()
                else -> MockResponse.Builder().build()
            }
        }
        fun refererSeen(page: String): List<String?> {
            client(FakeCookies(emptyMap())).newCall(Request.Builder().url(server.url("/start")).session(BrowserSession(null, page)).build()).execute().close()
            return List(3) { server.takeRequest().headers["Referer"] }
        }

        assertEquals(listOf("http://a.example:81/mail?id=7", "http://a.example:81/mail?id=7", "http://a.example:81/"), refererSeen("http://a.example:81/mail?id=7"))
        // From an encrypted page to a server without encryption: nothing.
        assertEquals(listOf("https://a.example/mail", "https://a.example/mail", null), refererSeen("https://a.example/mail"))
    }

    private fun FakeCookies.byHostFor(host: String) = headerFor(HttpUrl.Builder().scheme("http").host(host).build())

    @Test
    fun cookiesAResponseSetsAreKeptForTheBrowser() {
        respond { MockResponse.Builder().addHeader("Set-Cookie", "dl=token1; Path=/").addHeader("Set-Cookie", "b=2").build() }
        val cookies = FakeCookies(emptyMap())
        client(cookies).newCall(
            Request.Builder().url(server.url("/f")).session(BrowserSession(null, null)).build(),
        ).execute().close()
        assertEquals(listOf(server.hostName to listOf("dl=token1; Path=/", "b=2")), cookies.stored)
    }

    @Test
    fun probeAsksWithTheSession() = runBlocking {
        respond { MockResponse.Builder().addHeader("Content-Length", "10").addHeader("Accept-Ranges", "bytes").build() }
        val client = client(FakeCookies(mapOf(server.hostName to "sid=abc")))
        val result = HttpProber(client).probe(server.url("/f").toString(), BrowserSession("Agent/2", "https://example.com/p"))
        assertTrue(result is ProbeOutcome.Success)
        val sent = server.takeRequest()
        assertEquals("sid=abc", sent.headers["Cookie"])
        assertEquals("Agent/2", sent.headers["User-Agent"])
    }

    /** A file that is only there for a logged-in browser: 403 without the cookie. */
    private fun loginOnly(body: ByteArray, seen: MutableList<RecordedRequest>) = object : Dispatcher() {
        val files = FileServer(body)
        override fun dispatch(request: RecordedRequest): MockResponse {
            seen += request
            return if (request.headers["Cookie"] == "sid=abc") {
                files.dispatch(request)
            } else {
                MockResponse.Builder().code(403).build()
            }
        }
    }

    private fun download(session: BrowserSession?, body: ByteArray, cookies: SessionCookies): Pair<DownloadTask, Pair<FakeDownloadStore, Long>> {
        val client = client(cookies)
        val store = FakeDownloadStore()
        val id = runBlocking {
            store.insert(
                DownloadEntity(
                    url = server.url("/private/data.bin").toString(),
                    fileName = "data.bin",
                    category = FileCategory.OTHER,
                    status = DownloadStatus.DOWNLOADING,
                    connections = 4,
                    createdAt = 0,
                    folder = "Download",
                    browserSession = session != null,
                    userAgent = session?.userAgent,
                    referer = session?.referer,
                ),
            )
        }
        val files = TempPartFiles(temp.newFolder())
        val task = DownloadTask(
            id = id,
            store = store,
            client = client,
            prober = HttpProber(client),
            files = files,
            retry = RetryPolicy(delaysMs = listOf(10L)),
            flushIntervalMs = 50,
        )
        return task to (store to id)
    }

    @Test
    fun aLoggedInDownloadCompletesThroughTheEngine() = runBlocking {
        val body = Random(7).nextBytes(1_500_000)
        val seen = mutableListOf<RecordedRequest>()
        server.dispatcher = loginOnly(body, seen)
        val session = BrowserSession("Agent/3", "https://example.com/page")
        val (task, stored) = download(session, body, FakeCookies(mapOf(server.hostName to "sid=abc")))

        val result = task.run()

        assertEquals(body.size.toLong(), result.totalBytes)
        assertEquals(body.size.toLong(), stored.first.get(stored.second)!!.downloadedBytes)
        assertTrue(seen.isNotEmpty())
        assertTrue("every request, probe and segments, carried the session", seen.all { it.headers["User-Agent"] == "Agent/3" && it.headers["Referer"] == "https://example.com/page" })
    }

    @Test
    fun theSameLinkWithoutASessionStillFails() = runBlocking {
        val body = Random(7).nextBytes(100_000)
        server.dispatcher = loginOnly(body, mutableListOf())
        val (task, _) = download(null, body, FakeCookies(mapOf(server.hostName to "sid=abc")))

        val failure = runCatching { task.run() }.exceptionOrNull()

        assertTrue("expected a failure, got $failure", failure is TransferException)
    }

    @Test
    fun aSessionKeepsOnlyWhatAHeaderCanCarry() {
        val session = BrowserSession.of("Mozilla/5.0 (Linux; Android 15) Chrome/130", "https://example.com/page?x=1#frag")
        assertEquals("Mozilla/5.0 (Linux; Android 15) Chrome/130", session.userAgent)
        assertEquals("https://example.com/page?x=1", session.referer)
        assertEquals("https://example.com/page", BrowserSession.of(null, "https://me:secret@example.com/page").referer)
        assertNull(BrowserSession.of("agent éè", null).userAgent)
        assertNull(BrowserSession.of("  ", null).userAgent)
        assertNull(BrowserSession.of(null, "not a url").referer)
        assertNull(BrowserSession.of(null, "javascript:alert(1)").referer)
    }
}
