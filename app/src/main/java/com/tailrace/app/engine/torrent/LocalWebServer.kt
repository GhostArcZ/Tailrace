package com.tailrace.app.engine.torrent

import com.tailrace.app.data.network.Newcomers
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A web server on this phone's loopback address, for libtorrent to use as an ordinary web seed
 * (BEP 19): libtorrent asks `<url><torrent name>/<file path>` with a `Range`, as it would of any
 * mirror, and this answers from the web link of that file ([WebLink]). It is what lets a link to
 * a single file take part in libtorrent's own scheduling: which piece goes to the link and which
 * to a peer, how much to ask for, what to do when one is slow, and the end game, are all
 * libtorrent's, with no piece held back from it. A file with no link answers 404, which
 * libtorrent takes as "this server doesn't have that file" and goes on without it.
 *
 * Only this phone can reach it (127.0.0.1), and only by a path that holds a random token made for
 * one torrent's run, so another app can't use it to fetch through the user's links. Connections that
 * haven't named a token are few and short-lived ([MAX_STRANGERS], [HEAD_MS]). It answers
 * nothing while web sources aren't allowed ([allowed]: "VPN only" without a VPN).
 */
internal class LocalWebServer(private val allowed: () -> Boolean) : Closeable {
    /** What one torrent's run serves: its linked files (each with one link or more), by path in the torrent, and how many connections are open to it. */
    class Route(val token: String) {
        @Volatile
        var files: Map<String, List<WebLink>> = emptyMap()

        /** Connections libtorrent has open to this route now. */
        val connections = AtomicInteger()
    }

    private val routes = ConcurrentHashMap<String, Route>()
    /** One thread for each connection. Those of libtorrent are few, and strangers are counted: the limit is for what nobody thought of. */
    private val pool = ThreadPoolExecutor(0, MAX_THREADS, 60, TimeUnit.SECONDS, SynchronousQueue()) { r -> Thread(r, "local-web").apply { isDaemon = true } }
    private var socket: ServerSocket? = null

    /** Connections that haven't asked for a route yet. */
    private val strangers = Newcomers(MAX_STRANGERS)

    @Volatile
    var port: Int = 0
        private set

    /** Starts listening (once); returns the port. */
    @Synchronized
    fun start(): Int {
        socket?.let { return port }
        val s = ServerSocket(0, BACKLOG, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        socket = s
        port = s.localPort
        pool.execute {
            while (!s.isClosed) {
                val client = try {
                    s.accept()
                } catch (e: IOException) {
                    break
                }
                strangers.add(client)
                try {
                    pool.execute { serve(client) }
                } catch (e: RejectedExecutionException) {
                    strangers.remove(client)
                    runCatching { client.close() }
                }
            }
        }
        return port
    }

    fun newRoute(): Route = Route(token()).also { routes[it.token] = it }

    fun remove(route: Route) {
        routes.remove(route.token)
        route.files = emptyMap()
    }

    /** The web seed URL libtorrent is given for connection [n] of [route] ([generation] makes a new one after a reset). */
    fun url(route: Route, generation: Int, n: Int): String = "http://127.0.0.1:${start()}/$PATH/${route.token}/$generation-$n/"

    @Synchronized
    override fun close() {
        socket?.close()
        socket = null
        routes.clear()
        pool.shutdownNow()
    }

    private fun serve(client: Socket) {
        var counted: Route? = null
        try {
            client.use {
                client.tcpNoDelay = true
                client.soTimeout = HEAD_MS
                val input = BufferedInputStream(client.getInputStream(), 8192)
                val out = client.getOutputStream()
                while (true) {
                    val head = readHead(input) ?: break
                    val outcome = answer(head, out) { route ->
                        if (counted == null) {
                            strangers.remove(client)
                            client.soTimeout = IDLE_MS
                            counted = route
                            route.connections.incrementAndGet()
                        }
                    }
                    if (!outcome) break
                }
            }
        } catch (e: IOException) {
            // The client went (or was idle too long): nothing to answer.
        } catch (e: InterruptedException) {
            // The server is closed while a request waited for its link.
        } catch (e: RuntimeException) {
            // This request's own trouble, never the app's: libtorrent sees it closed and asks again.
            android.util.Log.w("LocalWebServer", "request failed", e)
        } finally {
            strangers.remove(client)
            counted?.connections?.decrementAndGet()
        }
    }

    /** One request: answered on [out]. False when the connection should close after it. */
    private fun answer(head: String, out: OutputStream, onRoute: (Route) -> Unit): Boolean {
        val lines = head.split("\r\n")
        val first = lines[0].split(' ')
        if (first.size < 2) return respond(out, 400, close = true)
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val at = lines[i].indexOf(':')
            if (at > 0) headers[lines[i].substring(0, at).trim().lowercase()] = lines[i].substring(at + 1).trim()
        }
        val connection = headers["connection"].orEmpty()
        // HTTP/1.0 closes unless asked not to.
        val close = connection.equals("close", ignoreCase = true) ||
            first.getOrNull(2) != "HTTP/1.1" && !connection.equals("keep-alive", ignoreCase = true)
        if (first[0] != "GET") return respond(out, 405, close = true)
        // A body would be read as the next request.
        if (headers["transfer-encoding"] != null || (headers["content-length"] ?: "0") != "0") return respond(out, 400, close = true)
        val segments = first[1].substringBefore('?').removePrefix("/").split('/', limit = 4)
        // Whoever doesn't know the token gets one try on each connection.
        if (segments.size < 4 || segments[0] != PATH) return respond(out, 404, close = true)
        val route = routes[segments[1]] ?: return respond(out, 404, close = true)
        onRoute(route)
        if (!allowed()) return respond(out, 503, retryAfter = 30, close = close)
        val candidates = route.files[percentDecode(segments[3])]?.takeIf { it.isNotEmpty() } ?: return respond(out, 404, close = close)
        val size = candidates.first().fileSize
        val range = parseRange(headers["range"], size)
        if (range == null) return respond(out, 416, contentRange = "bytes */$size", close = close)
        val (from, to) = range
        // Of several links to the file the one with the fewest requests open first; one that can't serve
        // it (gone, busy) leaves it to the next.
        var busy: LinkBusy? = null
        var link: WebLink? = null
        var body: WebLink.Body? = null
        for (candidate in candidates.filter { it.usable }.sortedBy { it.openRequests }) {
            try {
                body = candidate.open(from, to - from + 1)
                link = candidate
                break
            } catch (_: LinkGone) {
                // Marked unusable by candidate; try the next link.
            } catch (e: LinkBusy) {
                busy = e
            } catch (e: IOException) {
                busy = LinkBusy(WebLink.RETRY_AFTER_S, e.message ?: "error")
            } catch (e: OutOfMemoryError) {
                // Too much at once: libtorrent asks again, and the app goes on.
                busy = LinkBusy(WebLink.RETRY_AFTER_S, "out of memory")
            } catch (e: RuntimeException) {
                busy = LinkBusy(WebLink.RETRY_AFTER_S, e.message ?: "error")
            }
        }
        if (body == null || link == null) {
            return if (busy != null) respond(out, 503, retryAfter = busy.retryAfterSeconds, close = close) else respond(out, 404, close = close)
        }
        body.use {
            val length = "Content-Length" to (to - from + 1).toString()
            if (headers["range"] == null) {
                writeHead(out, 200, length, close = close)
            } else {
                writeHead(out, 206, length, "Content-Range" to "bytes $from-$to/$size", close = close)
            }
            val buffer = ByteArray(CHUNK)
            var left = to - from + 1
            while (left > 0) {
                val n = body.stream.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                // The web server stopped short: libtorrent sees a short body and asks again.
                if (n < 0) return false
                out.write(buffer, 0, n)
                link.sent(n.toLong())
                left -= n
            }
            out.flush()
        }
        return !close
    }

    private fun respond(out: OutputStream, code: Int, retryAfter: Int? = null, contentRange: String? = null, close: Boolean): Boolean {
        val extra = ArrayList<Pair<String, String>>()
        extra += "Content-Length" to "0"
        retryAfter?.let { extra += "Retry-After" to it.toString() }
        contentRange?.let { extra += "Content-Range" to it }
        writeHead(out, code, *extra.toTypedArray(), close = close)
        out.flush()
        return !close
    }

    private fun writeHead(out: OutputStream, code: Int, vararg headers: Pair<String, String>, close: Boolean) {
        val text = StringBuilder("HTTP/1.1 $code ${reason(code)}\r\n")
        headers.forEach { (k, v) -> text.append(k).append(": ").append(v).append("\r\n") }
        text.append("Accept-Ranges: bytes\r\n")
        if (close) text.append("Connection: close\r\n")
        text.append("\r\n")
        out.write(text.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        400 -> "Bad Request"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        416 -> "Range Not Satisfiable"
        503 -> "Service Unavailable"
        else -> "Error"
    }

    /** The request's head (up to the blank line), or null when the client closed before sending one. */
    private fun readHead(input: BufferedInputStream): String? {
        val bytes = ByteArrayOutputStream()
        var state = 0
        var started = 0L
        while (true) {
            val b = try {
                input.read()
            } catch (e: SocketException) {
                return null
            } catch (e: java.net.SocketTimeoutException) {
                return null
            }
            if (b < 0) return null
            bytes.write(b)
            // Sent a byte at a time, it would hold its thread for as long as it likes.
            if (started == 0L) started = System.nanoTime()
            if (bytes.size() > MAX_HEAD || System.nanoTime() - started > HEAD_MS * 1_000_000L) return null
            // "\r\n\r\n" ends it.
            state = when {
                b == '\r'.code -> if (state == 2) 3 else 1
                b == '\n'.code && (state == 1 || state == 3) -> state + 1
                else -> 0
            }
            if (state == 4) return bytes.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r\n\r\n")
        }
    }

    companion object {
        /** The first part of every path it answers, and of every URL it hands out. */
        const val PATH = "dtw"

        private const val BACKLOG = 64
        private const val CHUNK = 64 * 1024
        private const val MAX_HEAD = 16 * 1024
        private const val IDLE_MS = 120_000

        /** How long a request's head may take, and the first one to come. */
        private const val HEAD_MS = 10_000
        private const val MAX_STRANGERS = 64
        private const val MAX_THREADS = 512

        private val LOCAL_SEED = Regex("""^http://127\.0\.0\.1:\d+/$PATH/""")

        /** A web seed URL this server handed out (those never belong in resume data or a shared .torrent). */
        fun isLocalSeed(url: String): Boolean = LOCAL_SEED.containsMatchIn(url)

        /** Whether [endpoint] (libtorrent4j writes "tcp://127.0.0.1:41234"; a mapped IPv4 address is "[::ffff:127.0.0.1]:41234") is a connection to port [port] of this phone. */
        fun isLocalEndpoint(endpoint: String, port: Int): Boolean {
            if (port == 0) return false
            val at = endpoint.substringAfter("://")
            return at == "127.0.0.1:$port" || at == "[::ffff:127.0.0.1]:$port"
        }

        private fun token(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /** `bytes=a-b`, `bytes=a-` or none (the whole file), as first and last byte; null when it can't be met. */
        fun parseRange(header: String?, size: Long): Pair<Long, Long>? {
            if (size <= 0) return null
            if (header == null) return 0L to size - 1
            val m = Regex("""^bytes=(\d*)-(\d*)$""").matchEntire(header.trim()) ?: return null
            val a = m.groupValues[1]
            val b = m.groupValues[2]
            return when {
                a.isEmpty() && b.isEmpty() -> null
                // "the last n bytes"
                a.isEmpty() -> {
                    val n = b.toLongOrNull() ?: return null
                    if (n <= 0) null else maxOf(0L, size - n) to size - 1
                }
                else -> {
                    val from = a.toLongOrNull() ?: return null
                    val to = if (b.isEmpty()) size - 1 else minOf(b.toLongOrNull() ?: return null, size - 1)
                    if (from >= size || to < from) null else from to to
                }
            }
        }

        /** `%xx` escapes undone (UTF-8); a `+` stays a plus. */
        fun percentDecode(text: String): String {
            if ('%' !in text) return text
            val out = ByteArrayOutputStream(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '%' && i + 2 < text.length) {
                    val hi = Character.digit(text[i + 1], 16)
                    val lo = Character.digit(text[i + 2], 16)
                    if (hi >= 0 && lo >= 0) {
                        out.write(hi * 16 + lo)
                        i += 3
                        continue
                    }
                }
                val cp = text.codePointAt(i)
                out.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
                i += Character.charCount(cp)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}
