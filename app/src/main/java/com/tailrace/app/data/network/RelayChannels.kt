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

/** What has arrived, handed to [into] without waiting for more, until it has [max] bytes. Throws when the other side is gone. */
internal fun SocketChannel.takeWhatCame(into: java.io.ByteArrayOutputStream, max: Int) {
    val buf = ByteBuffer.allocate(HEAD_CHUNK)
    configureBlocking(false)
    try {
        while (into.size() < max) {
            buf.clear()
            val n = read(buf)
            if (n < 0) throw IOException("The page is gone")
            if (n == 0) return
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

internal fun SocketChannel.copyTo(to: SocketChannel) {
    val buf = ByteBuffer.allocate(BUFFER)
    while (true) {
        buf.clear()
        val n = read(buf)
        if (n < 0) return
        to.writeAll(buf.array(), 0, n)
    }
}
