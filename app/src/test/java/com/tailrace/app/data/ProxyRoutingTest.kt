package com.tailrace.app.data

import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A changed proxy setting moves requests over: no connection made the old way is used again. */
class ProxyRoutingTest {
    private val origin = MockWebServer()

    /** Stands in for an HTTP proxy: a plain request through it arrives here instead of at [origin]. */
    private val proxy = MockWebServer()
    private val routing = ProxyRouting()

    @Before
    fun start() {
        origin.start()
        proxy.start()
        repeat(4) {
            origin.enqueue(MockResponse(body = "direct"))
            proxy.enqueue(MockResponse(body = "proxied"))
        }
    }

    @After
    fun stop() {
        origin.close()
        proxy.close()
    }

    private fun through(forDownloads: Boolean = true, forBrowser: Boolean = true) =
        ProxySettings(type = ProxyType.HTTP, host = "127.0.0.1", port = proxy.port, forDownloads = forDownloads, forBrowser = forBrowser)

    private fun OkHttpClient.get(): String =
        newCall(Request.Builder().url(origin.url("/file")).build()).execute().use { it.body.string() }

    @Test
    fun aConnectionKeptFromBeforeIsNotReused() {
        val client = routing.route(OkHttpClient.Builder()).build()
        assertEquals("direct", client.get())
        routing.update(through())
        routing.closeOutdated()
        assertEquals("proxied", client.get())
        routing.update(ProxySettings())
        routing.closeOutdated()
        assertEquals("direct", client.get())
    }

    @Test
    fun aTransferUnderWayIsCutOff() {
        origin.close()
        val slow = MockWebServer()
        slow.start()
        slow.enqueue(MockResponse.Builder().body("x".repeat(100_000)).throttleBody(1_000, 100, TimeUnit.MILLISECONDS).build())
        val client = routing.route(OkHttpClient.Builder()).build()
        client.newCall(Request.Builder().url(slow.url("/big")).build()).execute().use { response ->
            val source = response.body.source()
            source.require(1_000)
            routing.update(through())
            routing.closeOutdated()
            assertThrows(IOException::class.java) { source.readByteString() }
        }
        slow.close()
    }

    @Test
    fun aRequestNeverGoesOverTheOldWayEvenIfItsConnectionWasMissed() {
        val client = routing.route(OkHttpClient.Builder()).build()
        assertEquals("direct", client.get())
        // The setting changes and nothing closes the kept connection.
        routing.update(through())
        assertThrows(IOException::class.java) { client.get() }
        assertEquals("proxied", client.get())
        assertEquals(1, origin.requestCount)
    }

    @Test
    fun whatTheBrowserLooksUpFollowsTheBrowserChoice() {
        val downloads = routing.route(OkHttpClient.Builder()).build()
        val browser = routing.route(OkHttpClient.Builder(), asBrowser = true).build()
        routing.update(through(forDownloads = false))
        assertEquals("direct", downloads.get())
        assertEquals("proxied", browser.get())
        routing.update(through(forBrowser = false))
        routing.closeOutdated()
        assertEquals("proxied", downloads.get())
        assertEquals("direct", browser.get())
    }

    @Test
    fun nothingConnectsBeforeTheSavedSettingIsRead() {
        routing.expectSettings()
        var chosen: Proxy? = null
        val asking = thread { chosen = routing.selector.select(URI("https://example.com/")).single() }
        asking.join(200)
        assertTrue("answered before the setting was read", asking.isAlive)
        routing.update(through())
        asking.join(2_000)
        assertEquals(Proxy.Type.HTTP, chosen?.type())
    }

    /**
     * What the Browser's WebRTC block goes by on the UI thread: returns true conservatively without
     * blocking while settings are still loading, then tracks the saved setting once loaded.
     */
    @Test
    fun whetherTheBrowserIsProxiedFailsClosedWithoutBlocking() {
        routing.expectSettings()
        val started = System.nanoTime()
        assertTrue(routing.browserProxied())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("browserProxied blocked for ${elapsedMs}ms", elapsedMs < 200)
        routing.update(through())
        assertTrue(routing.browserProxied())
        routing.update(through(forBrowser = false))
        assertFalse(routing.browserProxied())
        routing.update(ProxySettings())
        assertFalse(routing.browserProxied())
    }

    @Test
    fun browserProxyAppliedTracksReadinessAndRevisions() {
        assertFalse(routing.browserProxyApplied.value.ready)
        routing.markBrowserProxyApplied(proxied = true)
        assertTrue(routing.browserProxyApplied.value.ready)
        assertTrue(routing.browserProxyApplied.value.proxied)
        val rev1 = routing.browserProxyApplied.value.revision
        routing.markBrowserProxyApplied(proxied = false)
        assertFalse(routing.browserProxyApplied.value.proxied)
        assertEquals(rev1 + 1, routing.browserProxyApplied.value.revision)
    }

    @Test
    fun draftSocksLoginIsScopedToTheTestingThread() {
        routing.install()
        val saved = ProxySettings(
            type = ProxyType.SOCKS5,
            host = "127.0.0.1",
            port = 1080,
            auth = true,
            username = "saved-user",
            password = "saved-password",
        )
        val draft = saved.copy(username = "draft-user", password = "wrong-password")
        routing.update(saved)

        var seenOnOtherThread: String? = null
        val seenOnTestThread = routing.withDraftSocksLogin(draft) {
            val worker = thread {
                val auth = java.net.Authenticator.requestPasswordAuthentication(
                    "127.0.0.1", null, 1080, "SOCKS5", "", "SOCKS5",
                )
                seenOnOtherThread = auth?.let { "${it.userName}:${String(it.password)}" }
            }
            worker.join(2_000)
            val auth = java.net.Authenticator.requestPasswordAuthentication(
                "127.0.0.1", null, 1080, "SOCKS5", "", "SOCKS5",
            )
            auth?.let { "${it.userName}:${String(it.password)}" }
        }

        assertEquals("draft-user:wrong-password", seenOnTestThread)
        assertEquals("saved-user:saved-password", seenOnOtherThread)
        // Once the test finishes, even the test thread sees the saved credentials again.
        val after = java.net.Authenticator.requestPasswordAuthentication(
            "127.0.0.1", null, 1080, "SOCKS5", "", "SOCKS5",
        )
        assertEquals("saved-user:saved-password", after?.let { "${it.userName}:${String(it.password)}" })
    }

    @Test
    fun unauthenticatedDraftDoesNotFallbackToSavedSocksLogin() {
        routing.install()
        val saved = ProxySettings(
            type = ProxyType.SOCKS5,
            host = "127.0.0.1",
            port = 1080,
            auth = true,
            username = "saved-user",
            password = "saved-password",
        )
        val unauthDraft = saved.copy(auth = false, username = "", password = "")
        routing.update(saved)

        val seenOnTestThread = routing.withDraftSocksLogin(unauthDraft) {
            java.net.Authenticator.requestPasswordAuthentication(
                "127.0.0.1", null, 1080, "SOCKS5", "", "SOCKS5",
            )
        }
        assertEquals(null, seenOnTestThread)
    }

    @Test
    fun changingOnlyProxyCredentialsInvalidatesKeptProxiedConnections() {
        val client = routing.route(OkHttpClient.Builder()).build()
        val first = through().copy(auth = true, username = "u1", password = "p1")
        routing.update(first)
        assertEquals("proxied", client.get())
        // Changing password keeps the exact same host:port Proxy object, yet must invalidate kept connections.
        routing.update(first.copy(password = "p2"))
        assertThrows(IOException::class.java) { client.get() }
        assertEquals("proxied", client.get())
    }

    /** java.net.URI can't read a host with an underscore, and OkHttp then connects without asking for a proxy. */
    @Test
    fun aHostTheProxyIsNotAskedAboutIsNotReachedDirectly() {
        val looked = mutableListOf<String>()
        val plain = Dns { name -> looked += name; listOf(java.net.InetAddress.getByName("127.0.0.1")) }
        val client = routing.route(OkHttpClient.Builder().dns(plain)).build()
        val odd = "http://a_b.example.com:${origin.port}/file"
        fun OkHttpClient.ask() = newCall(Request.Builder().url(odd).build()).execute().use { it.body.string() }
        assertEquals("direct", client.ask())
        looked.clear()
        routing.update(through())
        // The connection from before is not used again either.
        assertThrows(IOException::class.java) { client.ask() }
        assertThrows(IOException::class.java) { client.ask() }
        assertTrue(looked.isEmpty())
        assertEquals(1, origin.requestCount)
        // Neither by a client made from it for the Browser, which follows its own choice.
        val browser = routing.route(client.newBuilder(), asBrowser = true).build()
        assertThrows(IOException::class.java) { browser.ask() }
        routing.update(through(forBrowser = false))
        assertEquals("direct", browser.ask())
    }

    @Test
    fun theProxysOwnNameIsLookedUp() {
        val looked = mutableListOf<String>()
        val plain = Dns { name -> looked += name; listOf(java.net.InetAddress.getByName("127.0.0.1")) }
        val client = routing.route(OkHttpClient.Builder().dns(plain)).build()
        routing.update(through().copy(host = "proxy.example"))
        assertEquals("proxied", client.newCall(Request.Builder().url("http://files.example/a").build()).execute().use { it.body.string() })
        assertEquals(listOf("proxy.example"), looked)
    }

    /** The saved setting never came: going out directly would be a guess, and the wrong one for who has a proxy. */
    @Test
    fun aSettingThatDoesNotComeLetsNothingOut() {
        routing.expectSettings()
        val client = routing.route(OkHttpClient.Builder()).build()
        assertThrows(IOException::class.java) { client.get() }
        assertEquals(0, origin.requestCount)
        routing.update(ProxySettings())
        assertEquals("direct", client.get())
    }

    @Test
    fun theProxysSignInIsNotWrittenOut() {
        val text = through().copy(auth = true, username = "someone", password = "secret").toString()
        assertFalse(text, "secret" in text || "someone" in text)
    }
}
