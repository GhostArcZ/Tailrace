package com.tailrace.app.engine

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A file server that serves at most [limit] downloads at once, like many sites do (an IP or
 * a session may hold two connections, or one). Others are turned away as [refusal] says. Honors
 * `Range`. [bytesPerSecond] is per connection, to keep transfers overlapping.
 */
class LimitedServer(
    private val body: ByteArray,
    @Volatile var limit: Int,
    private val refusal: Refusal = Refusal.UNAVAILABLE,
    private val bytesPerSecond: Long = 2_000_000,
) : AutoCloseable {
    enum class Refusal { UNAVAILABLE, FORBIDDEN, TOO_MANY, ERROR, DROP }

    private val server = ServerSocket(0)
    private val serving = AtomicInteger(0)
    val maxServing = AtomicInteger(0)
    val refused = AtomicInteger(0)
    val requests = AtomicInteger(0)

    val port: Int get() = server.localPort
    fun url(path: String) = "http://localhost:$port$path"

    init {
        thread(isDaemon = true, name = "limited-server") {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: Exception) {
                    return@thread
                }
                thread(isDaemon = true) { handle(socket) }
            }
        }
    }

    private fun handle(socket: Socket) = socket.use {
        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        val request = reader.readLine() ?: return
        var range: String? = null
        while (true) {
            val line = reader.readLine() ?: return
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        requests.incrementAndGet()
        val out = socket.getOutputStream()
        val method = request.substringBefore(' ')
        // Admission: the number being served right now, counted from this request to its last byte.
        val now = serving.incrementAndGet()
        try {
            if (now > limit) {
                refused.incrementAndGet()
                when (refusal) {
                    Refusal.UNAVAILABLE -> out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    Refusal.FORBIDDEN -> out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    Refusal.TOO_MANY -> out.write("HTTP/1.1 429 Too Many Requests\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    Refusal.ERROR -> out.write("HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    Refusal.DROP -> Unit
                }
                out.flush()
                return
            }
            maxServing.updateAndGet { maxOf(it, now) }
            var start = 0
            var end = body.size - 1
            range?.let { Regex("bytes=(\\d+)-(\\d*)").matchEntire(it) }?.let { m ->
                start = m.groupValues[1].toInt()
                end = m.groupValues[2].toIntOrNull() ?: (body.size - 1)
            }
            val partial = range != null
            val length = end - start + 1
            out.write(
                (
                    (if (partial) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $start-$end/${body.size}\r\n" else "HTTP/1.1 200 OK\r\n") +
                        "Accept-Ranges: bytes\r\nETag: \"v1\"\r\nContent-Length: $length\r\nConnection: close\r\n\r\n"
                    ).toByteArray(),
            )
            if (method == "HEAD") return
            var sent = 0
            val chunk = 32 * 1024
            while (sent < length) {
                val n = minOf(chunk, length - sent)
                out.write(body, start + sent, n)
                out.flush()
                sent += n
                Thread.sleep(n * 1000L / bytesPerSecond)
            }
        } finally {
            serving.decrementAndGet()
        }
    }

    override fun close() = server.close()
}
