package com.tailrace.app.engine

/**
 * The speeds of the last minute, one for each second, oldest first: what the graphs show. The clock
 * that records them ticks about once a second; a tick that comes a little late, or is missed, counts
 * as the speed around it, and a longer silence as nothing moving.
 */
class SpeedHistory(private val size: Int = SECONDS) {
    private val speeds = ArrayDeque<Long>(size)
    private var lastMs = 0L

    /** Adds [bytesPerSecond] at [nowMs]; returns the last minute as it is now. */
    fun record(nowMs: Long, bytesPerSecond: Long): List<Long> {
        val speed = bytesPerSecond.coerceAtLeast(0)
        if (speeds.isNotEmpty()) {
            // Rounded, so a beat that is some tenths off is still one second. A clock set back counts as one too.
            val passed = ((nowMs - lastMs + HALF_SECOND_MS) / SECOND_MS).coerceAtLeast(1)
            when {
                passed >= size -> speeds.clear()
                else -> repeat((passed - 1).toInt()) { add(if (passed <= MISSED_AT_MOST) speed else 0) }
            }
        }
        add(speed)
        lastMs = nowMs
        return speeds.toList()
    }

    private fun add(speed: Long) {
        if (speeds.size == size) speeds.removeFirst()
        speeds.addLast(speed)
    }

    companion object {
        const val SECONDS = 60
        private const val SECOND_MS = 1_000L
        private const val HALF_SECOND_MS = 500L
        private const val MISSED_AT_MOST = 3L
    }
}
