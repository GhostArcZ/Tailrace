package com.tailrace.app.engine.http

import okio.BufferedSource
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Reads a body in larger pieces than the network layer hands out (8 KB at most at a time): each piece
 * costs a write, and in the shared folders every write goes through the system's storage layer. What
 * comes in quickly is gathered until the buffer is full; as soon as a read had to wait, what is
 * there is returned, so a slow connection's bytes are written and counted as they come.
 */
internal class BurstReader(private val source: BufferedSource, private val nanoTime: () -> Long = System::nanoTime) {
    private var failure: IOException? = null

    /**
     * Fills [into] from its position with what comes, at least a byte, and returns how much that was;
     * -1 at the end. A connection that breaks after some bytes still gives those: the next call fails.
     */
    fun read(into: ByteBuffer): Int {
        failure?.let { throw it }
        var count = 0
        var before = nanoTime()
        while (into.hasRemaining()) {
            val n = try {
                source.read(into)
            } catch (e: IOException) {
                if (count == 0) throw e
                failure = e
                break
            }
            // An end that is reached again on the next call.
            if (n < 0) return if (count == 0) -1 else count
            count += n
            val after = nanoTime()
            if (after - before > QUICK_NANOS) break
            before = after
        }
        return count
    }

    private companion object {
        /** A read that took longer waited for the network. */
        const val QUICK_NANOS = 4_000_000L
    }
}
