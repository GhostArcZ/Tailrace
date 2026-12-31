package com.tailrace.app.data.network

import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel

// Reading and writing a blocking channel, as the Browser's relay does before a connection is [NioTunnelPump]'s.

private const val BUFFER = 16 * 1024
private const val HEAD_CHUNK = 8 * 1024

internal fun SocketChannel.writeAll(data: ByteArray, offset: Int = 0, length: Int = data.size) {
    val buf = ByteBuffer.wrap(data, offset, length)
    while (buf.hasRemaining()) write(buf)
}

internal fun SocketChannel.writeHead(lines: List<String>) =
    writeAll(lines.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray(Charsets.ISO_8859_1))

/**
 * Reads what has arrived into [buf], within the socket's read timeout: a channel's own read ignores
 * `SO_TIMEOUT` and would wait for ever; the socket's stream keeps it.
 */
private fun SocketChannel.readSome(buf: ByteBuffer): Int {
    val socket = socket()
    if (socket.soTimeout == 0) return read(buf)
    val n = socket.getInputStream().read(buf.array(), buf.arrayOffset() + buf.position(), buf.remaining())
    if (n > 0) buf.position(buf.position() + n)
    return n
}

/**
 * The next message's head, of which [preloaded] has arrived already; null when the other side ends
 * before it is complete, or it is too long. [whileWaiting]: called each time the read timeout passes
 * with nothing read, instead of giving up.
 */
internal fun SocketChannel.readHead(preloaded: ByteArray = ByteArray(0), whileWaiting: (() -> Unit)? = null): HttpHead? {
    val reader = HttpHeadReader()
    reader.add(preloaded)?.let { return it }
    val chunk = ByteBuffer.allocate(HEAD_CHUNK)
    while (!reader.tooLong) {
        chunk.clear()
        val n = try {
            readSome(chunk)
        } catch (e: SocketTimeoutException) {
            (whileWaiting ?: throw e)()
            continue
        }
        if (n < 0) return null
        reader.add(chunk.array(), n)?.let { return it }
    }
    return null
}

/** What has arrived, handed to [into] without waiting for more. Throws when the other side is gone, or sends more than [max] bytes ahead of its answer. */
internal fun SocketChannel.takeWhatCame(into: java.io.ByteArrayOutputStream, max: Int) {
    val buf = ByteBuffer.allocate(HEAD_CHUNK)
    configureBlocking(false)
    try {
        while (true) {
            buf.clear()
            val n = read(buf)
            if (n < 0) throw IOException("The page is gone")
            if (n == 0) return
            if (into.size() + n > max) throw IOException("Too much before the answer")
            into.write(buf.array(), 0, n)
        }
    } finally {
        configureBlocking(true)
    }
}

/**
 * Reads [bytes] bytes of a body, of which [leftover] has arrived already, and hands them to [to] (or
 * drops them). Returns what came after the body.
 */
internal fun SocketChannel.passBody(leftover: ByteArray, bytes: Long, to: SocketChannel?): ByteArray {
    val fromLeftover = minOf(leftover.size.toLong(), bytes).toInt()
    if (fromLeftover > 0) to?.writeAll(leftover, 0, fromLeftover)
    var left = bytes - fromLeftover
    if (left > 0) {
        val buf = ByteBuffer.allocate(BUFFER)
        while (left > 0) {
            buf.clear()
            if (left < buf.capacity()) buf.limit(left.toInt())
            val n = readSome(buf)
            if (n < 0) throw IOException("Closed mid-body")
            to?.writeAll(buf.array(), 0, n)
            left -= n
        }
    }
    return leftover.copyOfRange(fromLeftover, leftover.size)
}

/**
 * The same for a body sent in chunks (RFC 9112 §7.1), whose length only its own marks tell: handed on
 * as it is, up to and with the empty line after its last chunk. Returns what came after it.
 */
internal fun SocketChannel.passChunkedBody(leftover: ByteArray, to: SocketChannel): ByteArray {
    val body = ChunkedBody()
    val buf = ByteBuffer.allocate(maxOf(BUFFER, leftover.size))
    buf.put(leftover)
    while (true) {
        val n = buf.position()
        val own = body.take(buf.array(), n)
        to.writeAll(buf.array(), 0, own)
        if (body.over) return buf.array().copyOfRange(own, n)
        buf.clear()
        if (readSome(buf) < 0) throw IOException("Closed mid-body")
    }
}

/** Follows a chunked body to its end. */
internal class ChunkedBody {
    private enum class At { SIZE, EXTENSION, SIZE_END, DATA, DATA_END, DATA_END_FEED, TRAILER, TRAILER_LINE, LAST_FEED, OVER }

    private var at = At.SIZE
    private var left = 0L
    private var digits = 0
    private var trailers = 0

    val over: Boolean get() = at == At.OVER

    /** How many of the [count] bytes of [data] are the body's; all of them until it is [over]. Throws when they are no chunked body. */
    fun take(data: ByteArray, count: Int): Int {
        var i = 0
        while (i < count && at != At.OVER) {
            if (at == At.DATA) {
                val some = minOf(left, (count - i).toLong()).toInt()
                i += some
                left -= some
                if (left == 0L) at = At.DATA_END
            } else {
                mark(data[i++].toInt().toChar())
            }
        }
        return i
    }

    private fun mark(c: Char) {
        at = when (at) {
            At.SIZE -> when {
                c.isHexDigit() -> {
                    if (++digits > MAX_DIGITS) throw IOException("A chunk can't be that long")
                    left = left * 16 + c.digitToInt(16)
                    At.SIZE
                }
                digits == 0 -> throw IOException("Not a chunk's length")
                c == '\r' -> At.SIZE_END
                c == ';' || c == ' ' || c == '\t' -> At.EXTENSION
                else -> throw IOException("Not a chunk's length")
            }
            At.EXTENSION -> if (c == '\r') At.SIZE_END else counted(c, At.EXTENSION)
            At.SIZE_END -> {
                expect(c, '\n')
                digits = 0
                trailers = 0
                if (left == 0L) At.TRAILER else At.DATA
            }
            At.DATA_END -> expect(c, '\r', At.DATA_END_FEED)
            At.DATA_END_FEED -> expect(c, '\n', At.SIZE)
            At.TRAILER -> if (c == '\r') At.LAST_FEED else counted(c, At.TRAILER_LINE)
            At.TRAILER_LINE -> if (c == '\n') At.TRAILER else counted(c, At.TRAILER_LINE)
            At.LAST_FEED -> expect(c, '\n', At.OVER)
            At.DATA, At.OVER -> at
        }
    }

    private fun expect(c: Char, wanted: Char, then: At = at): At = if (c == wanted) then else throw IOException("Not a chunked body")

    /** What isn't looked at: a line feed alone in it, which some take for its end, or too much of it isn't taken. */
    private fun counted(c: Char, then: At): At {
        if (c == '\n' || ++trailers > MAX_EXTRA) throw IOException("Not a chunked body")
        return then
    }

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private companion object {
        const val MAX_DIGITS = 15
        const val MAX_EXTRA = 64 * 1024
    }
}
