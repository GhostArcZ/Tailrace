package com.tailrace.app.engine

import java.io.IOException
import java.nio.channels.FileChannel

/** How much one call copies: large enough to be cheap, small enough that a pause is noticed soon. */
private const val COPY_STEP = 8L shl 20

/**
 * Writes all of [source] into this file from [at] on and returns how much that was. One transfer may
 * copy less than it was asked for, so it goes on until everything is there. [check] runs before each
 * step and stops the copy by throwing.
 */
internal fun FileChannel.appendAll(source: FileChannel, at: Long, check: () -> Unit = {}): Long {
    val size = source.size()
    var copied = 0L
    while (copied < size) {
        check()
        val n = transferFrom(source, at + copied, minOf(COPY_STEP, size - copied))
        if (n <= 0) throw IOException("Copied only $copied of $size bytes")
        copied += n
    }
    return size
}
