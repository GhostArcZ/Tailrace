package com.tailrace.app.engine

/**
 * Rolling-window speed: bytes per second over the last [windowMs] of samples.
 */
class SpeedMeter(private val windowMs: Long = 3_000) {
    private val times = ArrayDeque<Long>()
    private val totals = ArrayDeque<Long>()

    @Synchronized
    fun record(nowMs: Long, totalBytes: Long) {
        if (totals.isEmpty() || totalBytes > totals.last() || lastGrowthMs == Long.MIN_VALUE) {
            if (lastGrowthMs != Long.MIN_VALUE && totals.isNotEmpty()) growthGapMs = nowMs - lastGrowthMs
            lastGrowthMs = nowMs
        }
        times.addLast(nowMs)
        totals.addLast(totalBytes)
        while (times.size > 1 && nowMs - times.first() > windowMs) {
            times.removeFirst()
            totals.removeFirst()
        }
    }

    /** When the total last grew. */
    private var lastGrowthMs = Long.MIN_VALUE

    /** How long the total took to grow last time: a slow, capped download grows in steps seconds apart. */
    private var growthGapMs = 0L

    @Synchronized
    fun bytesPerSecond(): Long {
        if (times.size < 2) return 0
        // Nothing arrived for a while (stopped, finished, stalled): no speed now, rather than the
        // window's average winding down for seconds. "A while" is longer for a download that
        // grows in steps seconds apart (a very low speed limit reads small chunks that far apart),
        // or its speed would keep dropping to nothing between them.
        val stallMs = (growthGapMs * 3 / 2).coerceIn(STALL_MS, MAX_STALL_MS)
        if (times.last() - lastGrowthMs > stallMs) return 0
        val span = times.last() - times.first()
        if (span <= 0) return 0
        return ((totals.last() - totals.first()).coerceAtLeast(0) * MS_PER_S / span)
    }

    @Synchronized
    fun reset() {
        times.clear()
        totals.clear()
        lastGrowthMs = Long.MIN_VALUE
        growthGapMs = 0
    }

    private companion object {
        const val MS_PER_S = 1_000L
        const val STALL_MS = 1_500L
        const val MAX_STALL_MS = 10_000L
    }
}
