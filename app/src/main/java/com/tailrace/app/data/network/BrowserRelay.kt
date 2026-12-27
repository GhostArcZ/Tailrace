package com.tailrace.app.data.network

import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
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
    ) {
        pump.bridge(client, remote, initialClientToRemote, initialRemoteToClient)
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
            try {
                handshakes.execute {
                    var handedOff = false
                    try {
                        handedOff = serve(client)
                    } catch (_: Throwable) {
                        // Connection dropped or malformed.
                    } finally {
                        handshaking.remove(client)
                        if (!handedOff) runCatching { client.close() }
                    }
                }
            } catch (_: RejectedExecutionException) {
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
            val head = readHead(client, preloaded) ?: return false
            val request = head.lines.first().split(' ')
            if (request.size != 3) {
                reply(client, "400 Bad Request", close = true)
                return false
            }
            val (method, target, version) = request
            if (!version.startsWith("HTTP/1.", ignoreCase = true)) {
                reply(client, "400 Bad Request", close = true)
                return false
            }

            val authHeader = head.lines.header("proxy-authorization")?.toByteArray(Charsets.ISO_8859_1) ?: ByteArray(0)
            if (!MessageDigest.isEqual(authHeader, expectedBytes)) {
                val hasTransferEncoding = head.lines.header("transfer-encoding") != null
                val contentLength = validateContentLength(head.lines)
                val mustClose = hasTransferEncoding || contentLength == null
                reply(
                    client,
                    "407 Proxy Authentication Required",
                    close = mustClose,
                    extra = "Proxy-Authenticate: Basic realm=\"$REALM\"\r\n",
                )
                if (mustClose) return false
                preloaded = skipBody(client, head.leftover, contentLength) ?: return false
                continue
            }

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
        val (host, port) = parseConnectTarget(target) ?: run {
            reply(client, "400 Bad Request", close = true)
            return false
        }
        val way = upstream ?: run {
            reply(client, "502 Bad Gateway", close = true)
            return false
        }
        return when (way.type) {
            ProxyType.SOCKS5 -> tunnelViaSocks5(client, way, host, port, clientLeftover)
            ProxyType.HTTP -> tunnelViaHttpProxy(client, way, host, port, clientLeftover)
            ProxyType.OFF -> {
                reply(client, "502 Bad Gateway", close = true)
                false
            }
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
            )
        } catch (e: Socks5Exception) {
            reply(client, e.failure.httpStatus, close = true)
            return false
        }
        handshaking.add(remote)
        if (upstream !== way) {
            endChannel(remote)
            reply(client, "502 Bad Gateway", close = true)
            return false
        }
        try {
            writeAll(client, "HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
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
        val remote = connectHttpProxy(way) ?: run {
            reply(client, "502 Bad Gateway", close = true)
            return false
        }
        handshaking.add(remote)
        try {
            val formattedHost = if (host.contains(':')) "[$host]:$port" else "$host:$port"
            val req = buildString {
                append("CONNECT ").append(formattedHost).append(" HTTP/1.1\r\n")
                append("Host: ").append(formattedHost).append("\r\n")
                way.httpAuthHeader?.let { append(it).append("\r\n") }
                append("\r\n")
            }
            remote.socket().soTimeout = handshakeMs
            writeAll(remote, req.toByteArray(Charsets.ISO_8859_1))
            val resp = readHead(remote) ?: run {
                endChannel(remote)
                reply(client, "502 Bad Gateway", close = true)
                return false
            }
            val code = resp.lines.first().split(' ').getOrNull(1)?.toIntOrNull()
            if (code != 200) {
                endChannel(remote)
                val status = when (code) {
                    403 -> "403 Forbidden"
                    504 -> "504 Gateway Timeout"
                    else -> "502 Bad Gateway"
                }
                reply(client, status, close = true)
                return false
            }
            if (upstream !== way) {
                endChannel(remote)
                reply(client, "502 Bad Gateway", close = true)
                return false
            }
            remote.socket().soTimeout = 0
            writeAll(client, "HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            handOver(
                client = client,
                remote = remote,
                initialClientToRemote = clientLeftover,
                initialRemoteToClient = resp.leftover,
            )
            return true
        } catch (e: IOException) {
            endChannel(remote)
            reply(client, "502 Bad Gateway", close = true)
            return false
        }
    }

    /** A plain HTTP request: forwarded through the upstream SOCKS5 or HTTP proxy. */
    private fun forward(client: SocketChannel, method: String, target: String, head: ParsedHead): Boolean {
        val url = target.toHttpUrlOrNull()?.takeIf { target.startsWith("http://", ignoreCase = true) } ?: run {
            reply(client, "400 Bad Request", close = true)
            return false
        }
        val contentLength = validateContentLength(head.lines)
        val hasTransferEncoding = head.lines.header("transfer-encoding") != null
        // Reject conflicting Content-Length + Transfer-Encoding or invalid Content-Length (RFC 9112 §6.3).
        if (contentLength == null || (hasTransferEncoding && head.lines.any { it.substringBefore(':').trim().equals("content-length", ignoreCase = true) })) {
            reply(client, "400 Bad Request", close = true)
            return false
        }
        val way = upstream ?: run {
            reply(client, "502 Bad Gateway", close = true)
            return false
        }
        val remote = when (way.type) {
            ProxyType.SOCKS5 -> try {
                Socks5Client.connect(
                    proxyHost = way.host,
                    proxyPort = way.port,
                    auth = way.auth,
                    username = way.username,
                    password = way.password,
                    targetHost = url.host,
                    targetPort = url.port,
                    connectTimeoutMs = CONNECT_MS,
                    handshakeTimeoutMs = handshakeMs,
                )
            } catch (e: Socks5Exception) {
                reply(client, e.failure.httpStatus, close = true)
                return false
            }
            ProxyType.HTTP -> connectHttpProxy(way) ?: run {
                reply(client, "502 Bad Gateway", close = true)
                return false
            }
            ProxyType.OFF -> {
                reply(client, "502 Bad Gateway", close = true)
                return false
            }
        }
        handshaking.add(remote)
        try {
            if (upstream !== way) throw IOException("Proxy changed")
            val isUpgrade = head.lines.header("upgrade") != null
            val requestLine = if (way.type == ProxyType.HTTP) {
                "$method $target HTTP/1.1"
            } else {
                val start = target.indexOfAny(charArrayOf('/', '?'), "http://".length)
                val path = if (start < 0) "/" else target.substring(start).let { if (it.startsWith('/')) it else "/$it" }
                "$method $path HTTP/1.1"
            }
            val cleaned = sanitizeHeaders(head.lines.drop(1), keepUpgrade = isUpgrade).toMutableList()
            if (way.type == ProxyType.HTTP) {
                way.httpAuthHeader?.let { cleaned += it }
            }
            if (isUpgrade) {
                cleaned += "Connection: Upgrade"
            } else {
                cleaned += "Connection: close"
            }
            val requestBytes = (listOf(requestLine) + cleaned).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
            writeAll(remote, requestBytes)

            if (hasTransferEncoding) {
                // Rare chunked plain-HTTP upload: stream bidirectionally on blocking channels without handing off to pump.
                if (head.leftover.isNotEmpty()) writeAll(remote, head.leftover)
                val upstreamSender = Thread({
                    runCatching { copyBlocking(client, remote) }
                    // It ends when the page's side is closed: nobody waits for the answer any more.
                    runCatching { remote.close() }
                }, "browser-relay-chunked-up").apply {
                    isDaemon = true
                    start()
                }
                val respHead = readAndRelayResponseHead(client, remote, way) ?: run {
                    endChannel(remote)
                    return false
                }
                if (respHead.leftover.isNotEmpty()) writeAll(client, respHead.leftover)
                copyBlocking(remote, client)
                runCatching { upstreamSender.join(1_000) }
                endChannel(remote)
                return false
            }

            // Send fixed-length body (if any) before waiting for upstream response so servers don't deadlock.
            val remainingClient = forwardFixedBody(client, remote, head.leftover, contentLength)
            // Until the server answers, however long that takes; not once the page is gone, or a server
            // that never does would keep this thread, and enough of them every page's.
            val early = ByteArrayOutputStream().apply { write(remainingClient) }
            remote.socket().soTimeout = CLIENT_CHECK_MS
            val respHead = readAndRelayResponseHead(client, remote, way, whileWaiting = { takeWhatCame(client, early) }) ?: run {
                endChannel(remote)
                return false
            }
            remote.socket().soTimeout = 0
            handOver(
                client = client,
                remote = remote,
                initialClientToRemote = early.toByteArray(),
                initialRemoteToClient = respHead.leftover,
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
     * upstream 407 challenge into 502 Bad Gateway, writes the sanitized response head to [client],
     * and returns the final [ParsedHead] (carrying any leftover response body bytes).
     */
    private fun readAndRelayResponseHead(client: SocketChannel, remote: SocketChannel, way: Upstream, whileWaiting: (() -> Unit)? = null): ParsedHead? {
        var carry = ByteArray(0)
        while (true) {
            val response = readHead(remote, carry, whileWaiting) ?: run {
                reply(client, "502 Bad Gateway", close = true)
                return null
            }
            val statusLine = response.lines.first()
            val code = statusLine.split(' ').getOrNull(1)
            if (way.type == ProxyType.HTTP && code == "407") {
                reply(client, "502 Bad Gateway", close = true)
                return null
            }
            val interim = code?.startsWith("1") == true && code != "101"
            val upgraded = code == "101"
            val passed = if (interim) {
                response.lines
            } else if (upgraded) {
                listOf(statusLine) + sanitizeHeaders(response.lines.drop(1), keepUpgrade = true) + "Connection: Upgrade"
            } else {
                listOf(statusLine) + sanitizeHeaders(response.lines.drop(1), keepUpgrade = false) + "Connection: close"
            }
            writeAll(client, passed.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
            if (!interim) return response
            carry = response.leftover
        }
    }

    private fun connectHttpProxy(way: Upstream): SocketChannel? {
        val channel = SocketChannel.open()
        return try {
            channel.socket().tcpNoDelay = true
            channel.socket().connect(InetSocketAddress(way.host, way.port), CONNECT_MS)
            if (upstream !== way) throw IOException("Proxy changed")
            channel
        } catch (_: IOException) {
            runCatching { channel.close() }
            null
        }
    }

    /**
     * Forwards [contentLength] bytes from [leftover] and then [client] to [remote], returning any
     * bytes read beyond [contentLength] (pipelined data or WebSocket frames).
     */
    private fun forwardFixedBody(
        client: SocketChannel,
        remote: SocketChannel,
        leftover: ByteArray,
        contentLength: Long,
    ): ByteArray {
        if (contentLength == 0L) return leftover
        val fromLeftover = minOf(leftover.size.toLong(), contentLength).toInt()
        if (fromLeftover > 0) writeAll(remote, leftover, 0, fromLeftover)
        var left = contentLength - fromLeftover
        val buf = ByteBuffer.allocate(BUFFER)
        while (left > 0) {
            buf.clear()
            if (left < buf.capacity()) buf.limit(left.toInt())
            val n = client.read(buf)
            if (n < 0) throw IOException("Client closed mid-body")
            buf.flip()
            while (buf.hasRemaining()) remote.write(buf)
            left -= n
        }
        return if (fromLeftover < leftover.size) leftover.copyOfRange(fromLeftover, leftover.size) else ByteArray(0)
    }

    private fun copyBlocking(from: SocketChannel, to: SocketChannel) {
        val buf = ByteBuffer.allocate(BUFFER)
        while (true) {
            buf.clear()
            val n = from.read(buf)
            if (n < 0) return
            buf.flip()
            while (buf.hasRemaining()) to.write(buf)
        }
    }

    private fun skipBody(channel: SocketChannel, leftover: ByteArray, bytes: Long): ByteArray? {
        if (bytes == 0L) return leftover
        val fromLeftover = minOf(leftover.size.toLong(), bytes).toInt()
        var left = bytes - fromLeftover
        val buf = ByteBuffer.allocate(BUFFER)
        while (left > 0) {
            buf.clear()
            if (left < buf.capacity()) buf.limit(left.toInt())
            val n = readSome(channel, buf)
            if (n < 0) return null
            left -= n
        }
        return if (fromLeftover < leftover.size) leftover.copyOfRange(fromLeftover, leftover.size) else ByteArray(0)
    }

    private fun reply(channel: SocketChannel, status: String, close: Boolean, extra: String = "") {
        val connection = if (close) "Connection: close\r\n" else ""
        writeAll(channel, "HTTP/1.1 $status\r\n${extra}Content-Length: 0\r\n$connection\r\n".toByteArray(Charsets.ISO_8859_1))
    }

    private fun writeAll(channel: SocketChannel, data: ByteArray, offset: Int = 0, length: Int = data.size) {
        val buf = ByteBuffer.wrap(data, offset, length)
        while (buf.hasRemaining()) channel.write(buf)
    }

    internal data class ParsedHead(val lines: List<String>, val leftover: ByteArray)

    /** What [client] sent meanwhile goes to [into], without waiting for more. Throws when it is closed. */
    private fun takeWhatCame(client: SocketChannel, into: ByteArrayOutputStream) {
        val buf = ByteBuffer.allocate(HEAD_CHUNK)
        client.configureBlocking(false)
        try {
            while (into.size() < MAX_HEAD) {
                buf.clear()
                val n = client.read(buf)
                if (n < 0) throw IOException("The page is gone")
                if (n == 0) return
                into.write(buf.array(), 0, n)
            }
        } finally {
            client.configureBlocking(true)
        }
    }

    /** [whileWaiting]: called each time the read timeout passes with nothing read, instead of giving up. */
    private fun readHead(channel: SocketChannel, preloaded: ByteArray = ByteArray(0), whileWaiting: (() -> Unit)? = null): ParsedHead? {
        val bytes = ByteArrayOutputStream()
        if (preloaded.isNotEmpty()) {
            bytes.write(preloaded)
            findHeaderEnd(bytes.toByteArray())?.let { endIdx ->
                return splitHead(bytes.toByteArray(), endIdx)
            }
        }
        val chunk = ByteBuffer.allocate(HEAD_CHUNK)
        while (bytes.size() < MAX_HEAD) {
            chunk.clear()
            val n = try {
                readSome(channel, chunk)
            } catch (e: java.net.SocketTimeoutException) {
                (whileWaiting ?: throw e)()
                continue
            }
            if (n < 0) return null
            if (n == 0) continue
            bytes.write(chunk.array(), 0, n)
            val all = bytes.toByteArray()
            val endIdx = findHeaderEnd(all)
            if (endIdx != null) return splitHead(all, endIdx)
        }
        return null
    }

    /**
     * Reads what has arrived on a blocking [channel] into [buf], within the socket's read timeout:
     * a channel's own read ignores `SO_TIMEOUT` and would wait for ever; the socket's stream keeps it.
     */
    private fun readSome(channel: SocketChannel, buf: ByteBuffer): Int {
        val socket = channel.socket()
        if (socket.soTimeout == 0) return channel.read(buf)
        val n = socket.getInputStream().read(buf.array(), buf.arrayOffset() + buf.position(), buf.remaining())
        if (n > 0) buf.position(buf.position() + n)
        return n
    }

    private fun splitHead(all: ByteArray, endIdx: Int): ParsedHead {
        val headText = String(all, 0, endIdx, Charsets.ISO_8859_1)
        val bodyStart = endIdx + 4
        val leftover = if (bodyStart < all.size) all.copyOfRange(bodyStart, all.size) else ByteArray(0)
        return ParsedHead(headText.split("\r\n"), leftover)
    }

    private fun findHeaderEnd(buf: ByteArray): Int? {
        for (i in 0..buf.size - 4) {
            if (buf[i] == '\r'.code.toByte() &&
                buf[i + 1] == '\n'.code.toByte() &&
                buf[i + 2] == '\r'.code.toByte() &&
                buf[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
        }
        return null
    }

    private fun List<String>.header(name: String): String? =
        drop(1).firstOrNull { it.substringBefore(':').trim().equals(name, ignoreCase = true) }?.substringAfter(':')?.trim()

    internal companion object {
        const val USER = "tailrace"
        const val REALM = "Tailrace"
        const val SECRET_BYTES = 16
        const val BACKLOG = 64
        const val BUFFER = 16 * 1024
        const val HEAD_CHUNK = 8 * 1024
        const val MAX_HEAD = 64 * 1024
        const val CONNECT_MS = 20_000
        const val HANDSHAKE_MS = 20_000

        /** How often it is looked whether the page still waits for a server that hasn't answered. */
        const val CLIENT_CHECK_MS = 1_000
        const val MAX_HANDSHAKES = 64
        const val QUEUED_HANDSHAKES = 128

        /** How long a connection may sit before its request (the WebView opens some ahead of time). */
        const val IDLE_MS = 5 * 60 * 1_000

        private val BASE_HOP_BY_HOP = setOf(
            "connection",
            "keep-alive",
            "proxy-connection",
            "proxy-authenticate",
            "proxy-authorization",
            "te",
            "trailer",
        )

        /**
         * Parses an RFC 9110 §9.3.6 CONNECT authority-form target (`host:port` or `[ipv6]:port`),
         * rejecting paths, userinfo, whitespace, or ports outside 1..65535.
         */
        fun parseConnectTarget(target: String): Pair<String, Int>? {
            if (target.isEmpty() || target.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' || it == '@' }) return null
            val host: String
            val portStr: String
            if (target.startsWith('[')) {
                val close = target.indexOf(']')
                if (close <= 1 || close + 2 >= target.length || target[close + 1] != ':') return null
                host = target.substring(1, close)
                portStr = target.substring(close + 2)
            } else {
                val colon = target.indexOf(':')
                if (colon <= 0 || colon != target.lastIndexOf(':')) return null
                host = target.substring(0, colon)
                portStr = target.substring(colon + 1)
            }
            if (host.isEmpty() || portStr.isEmpty() || !portStr.all { it.isDigit() }) return null
            val port = portStr.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return host to port
        }

        /**
         * Validates `Content-Length` headers (RFC 9112 §6.3): returns 0 if absent, or null if any
         * value is non-numeric, negative, or multiple `Content-Length` headers disagree.
         */
        fun validateContentLength(lines: List<String>): Long? {
            val values = lines.drop(1)
                .filter { it.substringBefore(':').trim().equals("content-length", ignoreCase = true) }
                .map { line ->
                    val raw = line.substringAfter(':', "").trim()
                    if (raw.isEmpty() || !raw.all { it.isDigit() }) return null
                    raw.toLongOrNull() ?: return null
                }
            if (values.isEmpty()) return 0L
            val first = values.first()
            return if (values.all { it == first }) first else null
        }

        /**
         * Strips RFC 9110 §7.6.1 hop-by-hop headers plus any header names listed in `Connection:`.
         * Keeps `Upgrade` only when [keepUpgrade] is true (WebSocket handshakes / 101 responses).
         */
        fun sanitizeHeaders(headers: List<String>, keepUpgrade: Boolean = false): List<String> {
            val fromConnection = headers
                .filter { it.substringBefore(':').trim().equals("connection", ignoreCase = true) }
                .flatMap { it.substringAfter(':', "").split(',') }
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
            val strip = HashSet<String>(BASE_HOP_BY_HOP.size + fromConnection.size + 1).apply {
                addAll(BASE_HOP_BY_HOP)
                addAll(fromConnection)
                if (!keepUpgrade) add("upgrade")
            }
            return headers.filterNot { it.substringBefore(':').trim().lowercase() in strip }
        }
    }
}
