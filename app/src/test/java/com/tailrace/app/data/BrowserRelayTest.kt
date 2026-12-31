package com.tailrace.app.data

import com.tailrace.app.data.network.BrowserRelay
import com.tailrace.app.data.network.NioTunnelPump
import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Verifies [BrowserRelay] for both authenticated SOCKS5 (via native RFC 1928/1929 [Socks5Client])
 * and authenticated HTTP upstreams, RFC 9110 hop-by-hop sanitization, strict validation, and the
 * shared [NioTunnelPump].
 */
class BrowserRelayTest {
    private val origin = MockWebServer()
    private lateinit var socks: TestSocks
    private val routing = ProxyRouting()
    private val relay = BrowserRelay()
    private lateinit var settings: ProxySettings

    /** A name only the proxy knows: reaching it shows the proxy was asked, and did the looking up. */
    private val site = "only-the-proxy-knows.invalid"

    @Before
    fun start() {
        origin.start()
        socks = TestSocks(origin.port)
        settings = ProxySettings(type = ProxyType.SOCKS5, host = "127.0.0.1", port = socks.port, auth = true, username = "tester", password = "secret")
        routing.install()
        routing.update(settings)
    }

    @After
    fun stop() {
        relay.close()
        socks.close()
        origin.close()
        java.net.Authenticator.setDefault(null)
    }

    /** A client that uses the relay the way the WebView does: signs in when asked. */
    private fun browser(at: String): OkHttpClient {
        val (user, password) = relay.loginFor(at, "Tailrace")!!
        return OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(at.host(), at.port())))
            .proxyAuthenticator { _, response ->
                if (response.request.header("Proxy-Authorization") != null) {
                    null
                } else {
                    response.request.newBuilder().header("Proxy-Authorization", Credentials.basic(user, password)).build()
                }
            }
            .build()
    }

    private fun String.host() = substringBefore(':')

    private fun String.port() = substringAfter(':').toInt()

    private fun signIn(at: String): String {
        val (user, password) = relay.loginFor(at, "Tailrace")!!
        return "Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray()) + "\r\n"
    }

    private fun Socket.send(text: String) = getOutputStream().apply { write(text.toByteArray()) }.flush()

    /** The answer's head, byte by byte so nothing after it is taken. */
    private fun Socket.head(): String {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val b = getInputStream().read()
            if (b < 0) break
            text.append(b.toChar())
        }
        return text.toString()
    }

    private fun connectTo(at: String) = Socket(at.host(), at.port()).apply { soTimeout = 5_000 }

    @Test
    fun aPlainPageIsFetchedThroughTheProxyWithoutGlobalAuthenticator() {
        java.net.Authenticator.setDefault(null)
        origin.enqueue(MockResponse(body = "the page"))
        val at = relay.open(settings)
        val request = Request.Builder().url("http://$site:${origin.port}/a%20page?q=1&r=%2F").build()
        assertEquals("the page", browser(at).newCall(request).execute().use { it.body.string() })
        assertEquals(listOf("$site:${origin.port}"), socks.asked)
        val seen = origin.takeRequest()
        assertEquals("GET /a%20page?q=1&r=%2F HTTP/1.1", seen.requestLine)
        assertNull(seen.headers["Proxy-Authorization"])
    }

    @Test
    fun whatAFormSendsArrivesWhole() {
        origin.enqueue(MockResponse(body = "ok"))
        val at = relay.open(settings)
        val sent = "field=" + "x".repeat(100_000)
        val request = Request.Builder().url("http://$site:${origin.port}/form").post(sent.toRequestBody()).build()
        assertEquals("ok", browser(at).newCall(request).execute().use { it.body.string() })
        assertEquals(sent, origin.takeRequest().body?.utf8())
    }

    @Test
    fun aBodySentInPiecesArrivesWholeAndIsAnsweredAtOnce() {
        origin.enqueue(MockResponse(body = "got it"))
        val at = relay.open(settings)
        val started = System.nanoTime()
        connectTo(at).use { page ->
            page.send("POST http://$site/form HTTP/1.1\r\nHost: $site\r\nTransfer-Encoding: chunked\r\n${signIn(at)}\r\n5\r\nhello\r\n")
            page.send("6\r\n world\r\n0\r\n\r\n")
            assertTrue(page.head().startsWith("HTTP/1.1 200"))
            assertEquals("got it", String(page.getInputStream().readNBytes(6)))
        }
        assertTrue("without a pause at its end", System.nanoTime() - started < 900_000_000L)
        assertEquals("hello world", origin.takeRequest(5, TimeUnit.SECONDS)?.body?.utf8())
    }

    @Test
    fun aSecondRequestOnAConnectionNeverReachesTheServer() {
        java.net.ServerSocket(0).use { server ->
            server.soTimeout = 5_000
            val way = TestSocks(server.localPort)
            try {
                val at = relay.open(settings.copy(port = way.port))
                connectTo(at).use { page ->
                    page.send("GET http://$site/one HTTP/1.1\r\nHost: $site\r\n${signIn(at)}\r\nGET http://$site/two HTTP/1.1\r\nHost: $site\r\n${signIn(at)}\r\n")
                    val remote = server.accept().apply { soTimeout = 5_000 }
                    assertTrue(remote.head().startsWith("GET /one"))
                    remote.send("HTTP/1.1 200 OK\r\nContent-Length: 20\r\n\r\n0123456789")
                    assertTrue(page.head().contains("Connection: close"))
                    page.send("GET http://$site/three HTTP/1.1\r\n${signIn(at)}\r\n")
                    remote.soTimeout = 300
                    assertThrows(java.net.SocketTimeoutException::class.java) { remote.getInputStream().read() }
                    remote.send("abcdefghij")
                    remote.close()
                    assertEquals("0123456789abcdefghij", String(page.getInputStream().readAllBytes()))
                }
            } finally {
                way.close()
            }
        }
    }

    @Test
    fun aSpaceBeforeAColonAndALongBodyWithoutASignInAreRefused() {
        val at = relay.open(settings)
        connectTo(at).use { page ->
            page.send("POST http://$site/ HTTP/1.1\r\nHost: $site\r\nContent-Length : 5\r\n${signIn(at)}\r\nhello")
            assertTrue(page.head().startsWith("HTTP/1.1 400"))
        }
        connectTo(at).use { page ->
            page.send("POST http://$site/ HTTP/1.1\r\nHost: $site\r\nContent-Length: 9000000\r\n\r\n")
            assertTrue(page.head().contains("Connection: close"))
            assertEquals(-1, page.getInputStream().read())
        }
    }

    @Test
    fun aSitesOwnWishForAProxySignInIsNotPassedOn() {
        origin.enqueue(MockResponse(code = 407, headers = okhttp3.Headers.headersOf("Proxy-Authenticate", "Basic realm=\"Tailrace\"")))
        val at = relay.open(settings)
        connectTo(at).use { page ->
            page.send("GET http://$site/ HTTP/1.1\r\nHost: $site\r\n${signIn(at)}\r\n")
            assertTrue(page.head().startsWith("HTTP/1.1 502"))
        }
    }

    @Test
    fun httpsIsTunnelledOnceSignedIn() {
        origin.enqueue(MockResponse(body = "through the tunnel"))
        val at = relay.open(settings)
        connectTo(at).use { socket ->
            socket.send("CONNECT $site:${origin.port} HTTP/1.1\r\n\r\n")
            val refused = socket.head()
            assertTrue(refused, refused.startsWith("HTTP/1.1 407"))
            assertTrue(refused, refused.contains("Proxy-Authenticate: Basic realm=\"Tailrace\""))
            // Nothing is asked of the proxy for someone who hasn't signed in.
            assertTrue(socks.asked.isEmpty())
            // The same connection, signed in.
            socket.send("CONNECT $site:${origin.port} HTTP/1.1\r\n${signIn(at)}\r\n")
            assertTrue(socket.head().startsWith("HTTP/1.1 200"))
            socket.send("GET /inside HTTP/1.1\r\nHost: $site\r\n\r\n")
            val length = socket.head().lines().first { it.startsWith("content-length", ignoreCase = true) }.substringAfter(':').trim().toInt()
            assertEquals("through the tunnel", String(socket.getInputStream().readNBytes(length)))
        }
        assertEquals(listOf("$site:${origin.port}"), socks.asked)
    }

    @Test
    fun idleConnectionsOpenedAheadDoNotHoldUpOthers() {
        // The WebView opens connections before it has a request for them: more of them than a
        // couple must not keep a signed-in request from being answered.
        origin.enqueue(MockResponse(body = "not held up"))
        val at = relay.open(settings)
        val idle = List(6) { connectTo(at) }
        try {
            Thread.sleep(200)
            val request = Request.Builder().url("http://$site:${origin.port}/").build()
            val quick = browser(at).newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
            assertEquals("not held up", quick.newCall(request).execute().use { it.body.string() })
        } finally {
            idle.forEach { it.close() }
        }
    }

    @Test
    fun manyConnectionsThatNeverSignInMakeWay() {
        origin.enqueue(MockResponse(body = "not held up"))
        val at = relay.open(settings)
        val idle = List(150) { connectTo(at) }
        try {
            assertEquals("the oldest is closed", -1, idle.first().getInputStream().read())
            val quick = browser(at).newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
            assertEquals("not held up", quick.newCall(Request.Builder().url("http://$site:${origin.port}/").build()).execute().use { it.body.string() })
        } finally {
            idle.forEach { it.close() }
        }
    }

    @Test
    fun aTunnelClosedAtOneEndEndsWhenNothingMoreComes() {
        val pump = NioTunnelPump(lingerMs = 300)
        java.nio.channels.ServerSocketChannel.open().bind(InetSocketAddress("127.0.0.1", 0)).use { server ->
            val ended = CountDownLatch(1)
            val page = java.nio.channels.SocketChannel.open(server.localAddress)
            val client = server.accept()
            val remote = java.nio.channels.SocketChannel.open(server.localAddress)
            val site = server.accept()
            try {
                pump.bridge(client, remote) { ended.countDown() }
                page.close()
                // The site is told, and says nothing: it isn't waited for without end.
                assertEquals(-1, site.read(java.nio.ByteBuffer.allocate(1)))
                assertTrue(ended.await(5, TimeUnit.SECONDS))
            } finally {
                page.close()
                site.close()
                pump.shutdown()
            }
        }
    }

    @Test
    fun aConnectionThatNeverAsksIsLetGo() {
        val quickRelay = BrowserRelay(idleMs = 300, handshakeMs = 300)
        try {
            val at = quickRelay.open(settings)
            connectTo(at).use { socket ->
                // Nothing is sent: the relay ends the connection once it has waited long enough.
                assertEquals(-1, socket.getInputStream().read())
            }
        } finally {
            quickRelay.close()
        }
    }

    @Test
    fun aRefusedSignInAtTheProxyFailsAndNothingGoesAroundIt() {
        val wrong = settings.copy(password = "mistyped")
        val at = relay.open(wrong)
        connectTo(at).use { socket ->
            socket.send("CONNECT 127.0.0.1:${origin.port} HTTP/1.1\r\n${signIn(at)}\r\n")
            assertTrue(socket.head().startsWith("HTTP/1.1 502"))
        }
        assertEquals(0, origin.requestCount)
    }

    @Test
    fun socks5ErrorCodesMapToProperHttpStatuses() {
        socks.nextReplyCode = 0x02 // Connection not allowed by ruleset -> 403
        val at = relay.open(settings)
        connectTo(at).use { socket ->
            socket.send("CONNECT $site:443 HTTP/1.1\r\n${signIn(at)}\r\n")
            assertTrue(socket.head().startsWith("HTTP/1.1 403"))
        }
        socks.nextReplyCode = 0x06 // TTL expired -> 504
        connectTo(at).use { socket ->
            socket.send("CONNECT $site:443 HTTP/1.1\r\n${signIn(at)}\r\n")
            assertTrue(socket.head().startsWith("HTTP/1.1 504"))
        }
    }

    @Test
    fun upstreamHttpProxyWithAuthTunnelsAndForwardsWithoutLeaking407() {
        val expectedUpstreamAuth = "Basic " + Base64.getEncoder().encodeToString("httpuser:httppass".toByteArray())
        val httpProxyServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val seenRequests = CopyOnWriteArrayList<String>()
        val proxyThread = thread(isDaemon = true) {
            // 1. CONNECT tunnel
            httpProxyServer.accept().use { client ->
                val head = client.head()
                val lines = head.split("\r\n")
                seenRequests += lines.first()
                assertTrue(lines.any { it.equals("Proxy-Authorization: $expectedUpstreamAuth", ignoreCase = true) })
                client.send("HTTP/1.1 200 Connection Established\r\n\r\n")
                Socket("127.0.0.1", origin.port).use { target ->
                    val up = thread(isDaemon = true) { runCatching { client.getInputStream().copyTo(target.getOutputStream()) }.also { runCatching { target.shutdownOutput() } } }
                    runCatching { target.getInputStream().copyTo(client.getOutputStream()) }
                    up.join(1_000)
                }
            }
            // 2. Plain HTTP GET
            httpProxyServer.accept().use { client ->
                val head = client.head()
                val lines = head.split("\r\n")
                seenRequests += lines.first()
                assertTrue(lines.any { it.equals("Proxy-Authorization: $expectedUpstreamAuth", ignoreCase = true) })
                val body = "via-http-proxy".toByteArray()
                client.getOutputStream().write(
                    ("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray() + body,
                )
                client.getOutputStream().flush()
            }
            // 3. Upstream rejects auth with 407 -> relay must reply 502 (never forward 407)
            httpProxyServer.accept().use { client ->
                client.head()
                client.send("HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"Upstream\"\r\nContent-Length: 0\r\n\r\n")
            }
        }
        try {
            origin.enqueue(MockResponse(body = "inside-http-tunnel"))
            val httpSettings = ProxySettings(
                type = ProxyType.HTTP,
                host = "127.0.0.1",
                port = httpProxyServer.localPort,
                auth = true,
                username = "httpuser",
                password = "httppass",
            )
            val at = relay.open(httpSettings)

            // 1. CONNECT
            connectTo(at).use { socket ->
                socket.send("CONNECT $site:${origin.port} HTTP/1.1\r\n${signIn(at)}\r\n")
                assertTrue(socket.head().startsWith("HTTP/1.1 200"))
                socket.send("GET /secret HTTP/1.1\r\nHost: $site\r\n\r\n")
                val length = socket.head().lines().first { it.startsWith("content-length", ignoreCase = true) }.substringAfter(':').trim().toInt()
                assertEquals("inside-http-tunnel", String(socket.getInputStream().readNBytes(length)))
            }

            // 2. Plain HTTP
            val plain = browser(at).newCall(Request.Builder().url("http://$site:${origin.port}/plain").build()).execute().use { it.body.string() }
            assertEquals("via-http-proxy", plain)

            // 3. Upstream 407 -> 502
            connectTo(at).use { socket ->
                socket.send("CONNECT $site:443 HTTP/1.1\r\n${signIn(at)}\r\n")
                assertTrue(socket.head().startsWith("HTTP/1.1 502"))
            }

            assertEquals(listOf("CONNECT $site:${origin.port} HTTP/1.1", "GET http://$site:${origin.port}/plain HTTP/1.1"), seenRequests)
        } finally {
            httpProxyServer.close()
            proxyThread.join(2_000)
        }
    }

    @Test
    fun stripsHopByHopHeadersAndRejectsInvalidConnectOrContentLength() {
        origin.enqueue(MockResponse(body = "clean"))
        val at = relay.open(settings)
        connectTo(at).use { socket ->
            socket.send(
                "GET http://$site:${origin.port}/headers HTTP/1.1\r\n" +
                    "Host: $site:${origin.port}\r\n" +
                    "Connection: X-Custom-Hop, Keep-Alive\r\n" +
                    "X-Custom-Hop: secret-hop\r\n" +
                    "X-End-To-End: preserved\r\n" +
                    signIn(at) +
                    "\r\n",
            )
            val respHead = socket.head()
            assertTrue(respHead.startsWith("HTTP/1.1 200"))
            val seen = origin.takeRequest()
            assertNull(seen.headers["X-Custom-Hop"])
            assertNull(seen.headers["Proxy-Authorization"])
            assertEquals("preserved", seen.headers["X-End-To-End"])
        }

        // CONNECT without port -> 400
        connectTo(at).use { socket ->
            socket.send("CONNECT $site HTTP/1.1\r\n${signIn(at)}\r\n")
            assertTrue(socket.head().startsWith("HTTP/1.1 400"))
        }

        // Conflicting Content-Length -> 400
        connectTo(at).use { socket ->
            socket.send(
                "POST http://$site:${origin.port}/bad HTTP/1.1\r\n" +
                    "Host: $site:${origin.port}\r\n" +
                    "Content-Length: 5\r\n" +
                    "Content-Length: 10\r\n" +
                    signIn(at) +
                    "\r\n",
            )
            assertTrue(socket.head().startsWith("HTTP/1.1 400"))
        }
    }

    @Test
    fun concurrentTunnelsRunOverSingleSelectorWithHalfClose() {
        val count = 6
        repeat(count) { i -> origin.enqueue(MockResponse(body = "tunnel-$i")) }
        val at = relay.open(settings)
        val latch = CountDownLatch(count)
        val results = CopyOnWriteArrayList<String>()
        for (i in 0 until count) {
            thread(isDaemon = true) {
                runCatching {
                    connectTo(at).use { socket ->
                        socket.send("CONNECT $site:${origin.port} HTTP/1.1\r\n${signIn(at)}\r\n")
                        assertTrue(socket.head().startsWith("HTTP/1.1 200"))
                        socket.send("GET /$i HTTP/1.1\r\nHost: $site\r\nConnection: close\r\n\r\n")
                        socket.shutdownOutput()
                        val length = socket.head().lines().first { it.startsWith("content-length", ignoreCase = true) }.substringAfter(':').trim().toInt()
                        results += String(socket.getInputStream().readNBytes(length))
                    }
                }
                latch.countDown()
            }
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertEquals(count, results.size)
        assertTrue(results.all { it.startsWith("tunnel-") })
    }

    @Test
    fun aChangedProxyCutsOffWhatIsOpen() {
        val at = relay.open(settings)
        connectTo(at).use { socket ->
            socket.send("CONNECT $site:${origin.port} HTTP/1.1\r\n${signIn(at)}\r\n")
            assertTrue(socket.head().startsWith("HTTP/1.1 200"))
            relay.open(settings.copy(username = "someone-else"))
            val end = try {
                socket.getInputStream().read()
            } catch (e: java.net.SocketException) {
                -1
            }
            assertEquals(-1, end)
        }
    }

    /** The change can come right as the tunnel is handed over: it must be found then too. */
    @Test
    fun aProxyChangedAtTheMomentOfTheHandOverCutsOffTheTunnel() {
        repeat(100) { n ->
            val at = relay.open(settings)
            connectTo(at).use { socket ->
                socket.send("CONNECT $site:${origin.port} HTTP/1.1\r\n${signIn(at)}\r\n")
                assertTrue(socket.head().startsWith("HTTP/1.1 200"))
                relay.open(settings.copy(username = "someone-else"))
                val end = try {
                    socket.getInputStream().read()
                } catch (e: java.net.SocketException) {
                    -1
                }
                assertEquals("round $n", -1, end)
            }
        }
    }

    @Test
    fun onlyTheRelayItselfIsGivenItsPassword() {
        val at = relay.open(settings)
        assertTrue(at, at.startsWith("127."))
        // The WebView names who asks by address alone: the relay has one of its own.
        assertNotNull(relay.loginFor(at.host(), "Tailrace"))
        assertNotNull(relay.loginFor(at, "Tailrace"))
        assertNull(relay.loginFor("127.0.0.1", "Tailrace"))
        assertNull(relay.loginFor("${at.host()}:${at.port() + 1}", "Tailrace"))
        assertNull(relay.loginFor("example.com", "Tailrace"))
        assertNull(relay.loginFor(at.host(), "A site's own login"))
        relay.close()
        assertNull(relay.loginFor(at.host(), "Tailrace"))
    }

    @Test
    fun aSignInOnlyBeingTestedDoesNotStay() {
        routing.remember(settings.copy(password = "mistyped"))
        routing.forgetDrafts()
        val used = java.net.Authenticator.requestPasswordAuthentication("127.0.0.1", null, socks.port, "SOCKS5", "SOCKS authentication", null)
        assertEquals("secret", String(used.password))
    }

    @Test
    fun switchingProtocolsBridgesFramesUntilClose() {
        val wsServer = ServerSocket(0, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val wsSocks = TestSocks(wsServer.localPort)
        val wsSettings = settings.copy(port = wsSocks.port)
        val serverThread = thread(isDaemon = true) {
            runCatching {
                wsServer.accept().use { client ->
                    client.soTimeout = 5_000
                    val head = client.head()
                    if (head.startsWith("GET /ws")) {
                        client.send("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n")
                        val buf = ByteArray(4)
                        java.io.DataInputStream(client.getInputStream()).readFully(buf)
                        client.getOutputStream().write(buf)
                        client.getOutputStream().flush()
                    }
                }
            }
        }
        try {
            routing.update(wsSettings)
            val at = relay.open(wsSettings)
            connectTo(at).use { socket ->
                socket.send(
                    "GET http://$site:${wsServer.localPort}/ws HTTP/1.1\r\n" +
                        "Host: $site:${wsServer.localPort}\r\n" +
                        "Upgrade: websocket\r\n" +
                        "Connection: Upgrade\r\n" +
                        signIn(at) +
                        "\r\n",
                )
                assertTrue(socket.head().startsWith("HTTP/1.1 101"))
                socket.send("PING")
                assertEquals("PING", String(socket.getInputStream().readNBytes(4)))
            }
        } finally {
            wsServer.close()
            wsSocks.close()
            serverThread.join(2_000)
        }
    }

    /** SOCKS5 with a user name and password ("tester", "secret"); every name leads to [target] on this machine. */
    private class TestSocks(private val target: Int) {
        private val server = ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val port: Int = server.localPort
        val asked = CopyOnWriteArrayList<String>()
        @Volatile
        var nextReplyCode: Int = 0

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (e: IOException) {
                        break
                    }
                    thread(isDaemon = true) { runCatching { serve(client) }.also { client.close() } }
                }
            }
        }

        fun close() = server.close()

        private fun serve(client: Socket) {
            val input = java.io.DataInputStream(client.getInputStream())
            val output = client.getOutputStream()
            input.readByte()
            repeat(input.readByte().toInt()) { input.readByte() }
            output.write(byteArrayOf(5, 2))
            input.readByte()
            val user = String(ByteArray(input.readByte().toInt()).also(input::readFully))
            val password = String(ByteArray(input.readByte().toInt()).also(input::readFully))
            val ok = user == "tester" && password == "secret"
            output.write(byteArrayOf(1, if (ok) 0 else 1))
            if (!ok) return
            input.readFully(ByteArray(3))
            val host = when (input.readByte().toInt()) {
                3 -> String(ByteArray(input.readByte().toInt()).also(input::readFully))
                else -> "an address, not a name"
            }
            val wanted = input.readUnsignedShort()
            asked.add("$host:$wanted")
            val rep = nextReplyCode
            if (rep != 0) {
                output.write(byteArrayOf(5, rep.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
                return
            }
            output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            Socket("127.0.0.1", target).use { remote ->
                val up = thread(isDaemon = true) { runCatching { input.copyTo(remote.getOutputStream()) }.also { runCatching { remote.shutdownOutput() } } }
                runCatching { remote.getInputStream().copyTo(output) }
                client.close()
                up.join(1_000)
            }
        }
    }

    @Test
    fun aServerThatNeverAnswersIsLetGoOnceThePageIsGone() {
        java.net.ServerSocket(0).use { silent ->
            silent.soTimeout = 5_000
            val way = TestSocks(silent.localPort)
            try {
                val at = relay.open(settings.copy(port = way.port))
                val page = connectTo(at)
                page.send("GET http://$site/ HTTP/1.1\r\nHost: $site\r\n${signIn(at)}\r\n")
                val server = silent.accept().apply { soTimeout = 10_000 }
                server.head()
                page.close()
                assertEquals("the connection to it is closed", -1, server.getInputStream().read())
            } finally {
                way.close()
            }
        }
    }
}
