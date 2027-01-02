package com.tailrace.app.data.network

import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The Browser's local HTTP proxy relay for authenticated Browser proxies (both SOCKS5 and HTTP).
 * Android WebView's `ProxyController` cannot authenticate to SOCKS5 proxies, and relying on
 * `WebViewClient.onReceivedHttpAuthRequest` for upstream HTTP proxies exposes proxy credentials to
 * same-host origins and breaks ServiceWorkers. Instead, [ProxySync] points WebView at this local
 * `127.x.x.x:port` HTTP proxy with a per-process secret, and the relay signs in upstream:
 * - For SOCKS5, via [Socks5Client] (RFC 1928 / RFC 1929) with `ATYP=3` remote DNS resolution and
 *   no dependency on the process-wide `java.net.Authenticator`.
 * - For HTTP, via upstream `CONNECT` or absolute-form forwarding with `Proxy-Authorization`
 *   injected; upstream `407` responses are turned into `502 Bad Gateway` so they never reach WebView.
 *
 * Established tunnels and responses run on [NioTunnelPump] (one selector thread) while short-lived
 * handshakes run on a bounded worker pool. Nothing here ever connects directly.
 */
@Singleton
class BrowserRelay internal constructor(
    /** How long a connection may sit before its request (and the wait for an upstream proxy's answer). */
    private val idleMs: Int,
    private val handshakeMs: Int,
) {
    @Inject constructor() : this(IDLE_MS, HANDSHAKE_MS)

    private val random = SecureRandom()
    private val password: String = ByteArray(SECRET_BYTES).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val address: InetAddress = InetAddress.getByAddress(byteArrayOf(127, part(), part(), part()))
    private val expectedBytes = ("Basic " + Base64.getEncoder().encodeToString("$USER:$password".toByteArray(Charsets.UTF_8)))
        .toByteArray(Charsets.ISO_8859_1)

    private data class Upstream(
        val type: ProxyType,
        val host: String,
        val port: Int,
        val auth: Boolean,
        val username: String,
        val password: String,
    ) {
        val httpAuthHeader: String? = if (type == ProxyType.HTTP && auth) {
            "Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
        } else {
            null
        }
    }

    @Volatile
    private var upstream: Upstream? = null

    @Volatile
    private var server: ServerSocketChannel? = null

    /** Channels currently in handshake before handoff to [pump], closed on proxy change or shutdown. */
    private val handshaking: MutableSet<SocketChannel> = ConcurrentHashMap.newKeySet()
    private val pump = NioTunnelPump()

    /** Connections that haven't signed in: more of them than threads would leave the Browser's own waiting behind. */
    private val newcomers = Newcomers(MAX_NEWCOMERS)

    private val threadSeq = AtomicInteger()
    /**
     * Each connection waiting for its request (the WebView opens some ahead of time) or for an
     * answer holds a thread: up to [MAX_HANDSHAKES] at once, with idle ones let go. A pool that only
     * grows past its core size once its queue is full would serve two at a time and leave the rest
     * queued behind idle connections.
     */
    private val handshakes = ThreadPoolExecutor(
        MAX_HANDSHAKES,
        MAX_HANDSHAKES,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(QUEUED_HANDSHAKES),
        ThreadFactory { r -> Thread(r, "browser-relay-${threadSeq.incrementAndGet()}").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    private fun part(): Byte = (1 + random.nextInt(254)).toByte()

    /**
     * Passes the Browser's connections to [proxy] from now on and returns where to send them
     * ("address:port"). Connections made for another proxy (or sign-in) are cut off.
     */
    @Synchronized
    fun open(proxy: ProxySettings): String {
        val next = Upstream(
            type = proxy.type,
            host = proxy.host.trim().removePrefix("[").removeSuffix("]"),
            port = proxy.port,
            auth = proxy.auth,
            username = proxy.username,
            password = proxy.password,
        )
        if (upstream != next) {
            upstream = next
            cutOff()
        }
        val running = server?.takeIf { it.isOpen }
            ?: ServerSocketChannel.open().apply {
                bind(InetSocketAddress(address, 0), BACKLOG)
                server = this
                Thread({ accept(this) }, "browser-relay-accept").apply {
                    isDaemon = true
                    start()
                }
            }
        val port = (running.localAddress as InetSocketAddress).port
        return "${address.hostAddress}:$port"
    }

    @Synchronized
    fun close() {
        upstream = null
        server?.let { runCatching { it.close() } }
        server = null
        ArrayList(handshaking).forEach(::endChannel)
        pump.shutdown()
    }

    /** The user name and password when it is this relay asking for them, null for anyone else. */
    fun loginFor(host: String, realm: String?): Pair<String, String>? {
        val running = server?.takeIf { it.isOpen } ?: return null
        val port = (running.localAddress as? InetSocketAddress)?.port ?: return null
        val relay = realm == REALM && (host == address.hostAddress || host == "${address.hostAddress}:$port")
        return if (relay) USER to password else null
    }

    private fun cutOff() {
        ArrayList(handshaking).forEach(::endChannel)
        pump.closeAll()
    }

    /**
     * [client] and [remote] are the [pump]'s from here on. It has them before [handshaking] lets go,
     * so there is no moment in which [cutOff] finds them in neither.
     */
    private fun handOver(
        client: SocketChannel,
        remote: SocketChannel,
        initialClientToRemote: ByteArray = ByteArray(0),
        initialRemoteToClient: ByteArray = ByteArray(0),
        answerOnly: Boolean = false,
    ) {
        pump.bridge(client, remote, initialClientToRemote, initialRemoteToClient, answerOnly)
        handshaking.remove(client)
        handshaking.remove(remote)
    }

    private fun endChannel(channel: SocketChannel) {
        handshaking.remove(channel)
        runCatching { channel.close() }
    }

    private fun accept(listener: ServerSocketChannel) {
        while (listener.isOpen) {
            val client = try {
                listener.accept()
            } catch (e: IOException) {
                break
            }
            handshaking.add(client)
            newcomers.add(client)
            try {
                handshakes.execute {
                    var handedOff = false
                    try {
                        handedOff = serve(client)
                    } catch (_: Throwable) {
                        // Connection dropped or malformed.
                    } finally {
                        newcomers.remove(client)
                        handshaking.remove(client)
                        if (!handedOff) runCatching { client.close() }
                    }
                }
            } catch (_: RejectedExecutionException) {
                newcomers.remove(client)
                runCatching { reply(client, "503 Service Unavailable", close = true) }
                endChannel(client)
            }
        }
    }

    /** Returns true if [client] was handed off to [pump] (which now owns its lifecycle). */
    private fun serve(client: SocketChannel): Boolean {
        client.socket().soTimeout = idleMs
        client.socket().tcpNoDelay = true
        var preloaded = ByteArray(0)
        while (true) {
            val head = client.readHead(preloaded) ?: return false
            val request = head.lines.first().split(' ')
            if (request.size != 3) {
                return refuse(client, "400 Bad Request")
            }
            val (method, target, version) = request
            if (!version.startsWith("HTTP/1.", ignoreCase = true) || !head.wellFormed) {
                return refuse(client, "400 Bad Request")
            }

            val authHeader = head.header("proxy-authorization")?.toByteArray(Charsets.ISO_8859_1) ?: ByteArray(0)
            if (!MessageDigest.isEqual(authHeader, expectedBytes)) {
                val hasTransferEncoding = head.hasTransferEncoding
                val contentLength = head.contentLength
                // Read to its end so that the next request can follow, but not for ever: anybody can come this far.
                val mustClose = hasTransferEncoding || contentLength == null || contentLength > MAX_UNSIGNED_BODY
                reply(
                    client,
                    "407 Proxy Authentication Required",
                    close = mustClose,
                    extra = "Proxy-Authenticate: Basic realm=\"$REALM\"\r\n",
                )
                if (mustClose) return false
                preloaded = client.passBody(head.leftover, contentLength, to = null)
                continue
            }

            newcomers.remove(client)
            client.socket().soTimeout = 0
            return if (method.equals("CONNECT", ignoreCase = true)) {
                tunnel(client, target, head.leftover)
            } else {
                forward(client, method, target, head)
            }
        }
    }

    /** HTTPS and WebSockets: a plain pipe to `host:port` through the upstream proxy. */
    private fun tunnel(client: SocketChannel, target: String, clientLeftover: ByteArray): Boolean {
        val (host, port) = parseConnectTarget(target) ?: return refuse(client, "400 Bad Request")
        val way = upstream ?: return refuse(client, "502 Bad Gateway")
        return when (way.type) {
            ProxyType.SOCKS5 -> tunnelViaSocks5(client, way, host, port, clientLeftover)
            ProxyType.HTTP -> tunnelViaHttpProxy(client, way, host, port, clientLeftover)
            ProxyType.OFF -> refuse(client, "502 Bad Gateway")
        }
    }

    private fun tunnelViaSocks5(
        client: SocketChannel,
        way: Upstream,
        host: String,
        port: Int,
        clientLeftover: ByteArray,
    ): Boolean {
        val remote = try {
            connectSocks(way, host, port)
        } catch (e: Socks5Exception) {
            return refuse(client, e.failure.httpStatus)
        }
        if (upstream !== way) {
            endChannel(remote)
            return refuse(client, "502 Bad Gateway")
        }
        try {
            client.writeAll("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        } catch (e: IOException) {
            // The page gave up meanwhile: the way out it had asked for goes with it.
            endChannel(remote)
            return false
        }
        handOver(client, remote, initialClientToRemote = clientLeftover)
        return true
    }

    private fun tunnelViaHttpProxy(
        client: SocketChannel,
        way: Upstream,
        host: String,
        port: Int,
        clientLeftover: ByteArray,
    ): Boolean {
        val remote = connectHttpProxy(way) ?: return refuse(client, "502 Bad Gateway")
        try {
            val formattedHost = if (host.contains(':')) "[$host]:$port" else "$host:$port"
            val req = buildString {
                append("CONNECT ").append(formattedHost).append(" HTTP/1.1\r\n")
                append("Host: ").append(formattedHost).append("\r\n")
                way.httpAuthHeader?.let { append(it).append("\r\n") }
                append("\r\n")
            }
            remote.socket().soTimeout = handshakeMs
            remote.writeAll(req.toByteArray(Charsets.ISO_8859_1))
            val resp = remote.readHead() ?: run {
                endChannel(remote)
                return refuse(client, "502 Bad Gateway")
            }
            val code = resp.lines.first().split(' ').getOrNull(1)?.toIntOrNull()
            // Any 2xx is a yes (RFC 9110 §9.3.6).
            if (code == null || code !in 200..299) {
                endChannel(remote)
                val status = when (code) {
                    403 -> "403 Forbidden"
                    504 -> "504 Gateway Timeout"
                    else -> "502 Bad Gateway"
                }
                return refuse(client, status)
            }
            if (upstream !== way) {
                endChannel(remote)
                return refuse(client, "502 Bad Gateway")
            }
            remote.socket().soTimeout = 0
            client.writeAll("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            handOver(
                client = client,
                remote = remote,
                initialClientToRemote = clientLeftover,
                initialRemoteToClient = resp.leftover,
            )
            return true
        } catch (e: IOException) {
            endChannel(remote)
            return refuse(client, "502 Bad Gateway")
        }
    }

    /** A plain HTTP request: forwarded through the upstream SOCKS5 or HTTP proxy. */
    private fun forward(client: SocketChannel, method: String, target: String, head: HttpHead): Boolean {
        val url = target.toHttpUrlOrNull()?.takeIf { target.startsWith("http://", ignoreCase = true) } ?: return refuse(client, "400 Bad Request")
        val contentLength = head.contentLength
        val hasTransferEncoding = head.hasTransferEncoding
        // Reject conflicting Content-Length + Transfer-Encoding or invalid Content-Length (RFC 9112 §6.3).
        if (contentLength == null || (hasTransferEncoding && head.hasContentLength)) {
            return refuse(client, "400 Bad Request")
        }
        // Its end couldn't be told.
        if (hasTransferEncoding && !head.header("transfer-encoding").equals("chunked", ignoreCase = true)) {
            return refuse(client, "501 Not Implemented")
        }
        val way = upstream ?: return refuse(client, "502 Bad Gateway")
        val remote = when (way.type) {
            ProxyType.SOCKS5 -> try {
                connectSocks(way, url.host, url.port)
            } catch (e: Socks5Exception) {
                return refuse(client, e.failure.httpStatus)
            }
            ProxyType.HTTP -> connectHttpProxy(way) ?: return refuse(client, "502 Bad Gateway")
            ProxyType.OFF -> return refuse(client, "502 Bad Gateway")
        }
        try {
            if (upstream !== way) throw IOException("Proxy changed")
            val isUpgrade = head.header("upgrade") != null
            val requestLine = if (way.type == ProxyType.HTTP) {
                "$method $target HTTP/1.1"
            } else {
                val start = target.indexOfAny(charArrayOf('/', '?'), "http://".length)
                val path = if (start < 0) "/" else target.substring(start).let { if (it.startsWith('/')) it else "/$it" }
                "$method $path HTTP/1.1"
            }
            val cleaned = head.passedOn(keepUpgrade = isUpgrade).toMutableList()
            if (way.type == ProxyType.HTTP) {
                way.httpAuthHeader?.let { cleaned += it }
            }
            if (isUpgrade) {
                cleaned += "Connection: Upgrade"
            } else {
                cleaned += "Connection: close"
            }
            remote.writeHead(listOf(requestLine) + cleaned)

            // The body (if any) goes before the answer is waited for, so servers don't deadlock.
            val remainingClient = if (hasTransferEncoding) {
                client.passChunkedBody(head.leftover, to = remote)
            } else {
                client.passBody(head.leftover, contentLength, to = remote)
            }
            // Until the server answers, however long that takes; not once the page is gone, or a server
            // that never does would keep this thread, and enough of them every page's.
            val early = ByteArrayOutputStream().apply { write(remainingClient) }
            remote.socket().soTimeout = CLIENT_CHECK_MS
            val respHead = readAndRelayResponseHead(client, remote, whileWaiting = { client.takeWhatCame(early, HttpHeadReader.MAX_SIZE) }) ?: run {
                endChannel(remote)
                return false
            }
            remote.socket().soTimeout = 0
            handOver(
                client = client,
                remote = remote,
                initialClientToRemote = early.toByteArray(),
                initialRemoteToClient = respHead.leftover,
                // Another request on this connection has the relay's own password in it, and goes nowhere: the
                // page was told that the connection ends with this answer.
                answerOnly = respHead.lines.first().split(' ').getOrNull(1) != "101",
            )
            return true
        } catch (e: IOException) {
            endChannel(remote)
            runCatching { reply(client, "502 Bad Gateway", close = true) }
            return false
        }
    }

    /**
     * Reads upstream response headers (looping through non-101 1xx interim responses), turns any
     * 407 challenge into 502 Bad Gateway (a site's too: to the WebView it would be the relay asking),
     * writes the sanitized response head to [client], and returns the final [HttpHead] (carrying any
     * leftover response body bytes).
     */
    private fun readAndRelayResponseHead(client: SocketChannel, remote: SocketChannel, whileWaiting: () -> Unit): HttpHead? {
        var carry = ByteArray(0)
        while (true) {
            val response = remote.readHead(carry, whileWaiting) ?: run {
                reply(client, "502 Bad Gateway", close = true)
                return null
            }
            val statusLine = response.lines.first()
            val code = statusLine.split(' ').getOrNull(1)
            if (code == "407") {
                reply(client, "502 Bad Gateway", close = true)
                return null
            }
            val interim = code?.startsWith("1") == true && code != "101"
            val upgraded = code == "101"
            val passed = if (interim) {
                response.lines
            } else if (upgraded) {
                listOf(statusLine) + response.passedOn(keepUpgrade = true) + "Connection: Upgrade"
            } else {
                listOf(statusLine) + response.passedOn(keepUpgrade = false) + "Connection: close"
            }
            client.writeHead(passed)
            if (!interim) return response
            carry = response.leftover
        }
    }

    /** The connections to the proxy are in [handshaking] before they are made: one that hangs ends with a change of the proxy too. */
    private fun connectSocks(way: Upstream, host: String, port: Int): SocketChannel {
        var opened: SocketChannel? = null
        return try {
            Socks5Client.connect(
                proxyHost = way.host,
                proxyPort = way.port,
                auth = way.auth,
                username = way.username,
                password = way.password,
                targetHost = host,
                targetPort = port,
                connectTimeoutMs = CONNECT_MS,
                handshakeTimeoutMs = handshakeMs,
                onOpen = {
                    opened = it
                    begin(it, way)
                },
            )
        } catch (e: Socks5Exception) {
            opened?.let(::endChannel)
            throw e
        }
    }

    private fun connectHttpProxy(way: Upstream): SocketChannel? {
        val channel = SocketChannel.open()
        return try {
            begin(channel, way)
            channel.socket().tcpNoDelay = true
            channel.socket().connect(InetSocketAddress(way.host, way.port), CONNECT_MS)
            if (upstream !== way) throw IOException("Proxy changed")
            channel
        } catch (_: IOException) {
            endChannel(channel)
            null
        }
    }

    private fun begin(channel: SocketChannel, way: Upstream) {
        handshaking.add(channel)
        if (upstream !== way) throw IOException("Proxy changed")
    }

    /** Answers [client] with [status] and nothing more: false, for "not handed over". */
    private fun refuse(client: SocketChannel, status: String): Boolean {
        reply(client, status, close = true)
        return false
    }

    private fun reply(channel: SocketChannel, status: String, close: Boolean, extra: String = "") {
        val connection = if (close) "Connection: close\r\n" else ""
        channel.writeAll("HTTP/1.1 $status\r\n${extra}Content-Length: 0\r\n$connection\r\n".toByteArray(Charsets.ISO_8859_1))
    }

    private companion object {
        const val USER = "tailrace"
        const val REALM = "Tailrace"
        const val SECRET_BYTES = 16
        const val BACKLOG = 64
        const val CONNECT_MS = 20_000
        const val HANDSHAKE_MS = 20_000

        /** How often it is looked whether the page still waits for a server that hasn't answered. */
        const val CLIENT_CHECK_MS = 1_000
        const val MAX_HANDSHAKES = 64

        /** More than the WebView keeps open to a proxy (32), and well under [MAX_HANDSHAKES]. */
        const val MAX_NEWCOMERS = 40
        const val QUEUED_HANDSHAKES = 128

        /** What is read of a request that hasn't signed in. */
        const val MAX_UNSIGNED_BODY = 64 * 1024L

        /** How long a connection may sit before its request (the WebView opens some ahead of time). */
        const val IDLE_MS = 5 * 60 * 1_000
    }
}
