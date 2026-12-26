package com.tailrace.app.engine.segment

/** A byte range [start]..[endInclusive]; [endInclusive] is -1 when the total size is unknown. */
data class ByteSpan(val start: Long, val endInclusive: Long) {
    val isOpenEnded: Boolean get() = endInclusive < 0
    val length: Long get() = if (isOpenEnded) -1 else endInclusive - start + 1
}

object SegmentPlanner {
    /** Segments are never smaller than this, so small files don't open pointless connections. */
    const val MIN_SEGMENT_BYTES = 1L shl 20

    /**
     * Splits [totalBytes] into up to [connections] contiguous ranges whose sizes differ by at most
     * one byte. Unknown size ([totalBytes] null) or no range support gives one open-ended span.
     */
    fun plan(totalBytes: Long?, connections: Int, resumable: Boolean, minSegment: Long = MIN_SEGMENT_BYTES): List<ByteSpan> {
        if (totalBytes == null || !resumable) {
            return listOf(ByteSpan(0, if (totalBytes == null) -1 else totalBytes - 1))
        }
        if (totalBytes <= 0) return listOf(ByteSpan(0, -1))
        val maxBySize = ((totalBytes + minSegment - 1) / minSegment).coerceAtLeast(1)
        val n = connections.coerceAtLeast(1).toLong().coerceAtMost(maxBySize).toInt()
        val base = totalBytes / n
        val extra = totalBytes % n
        var start = 0L
        return List(n) { i ->
            val size = base + if (i < extra) 1 else 0
            ByteSpan(start, start + size - 1).also { start += size }
        }
    }
}
