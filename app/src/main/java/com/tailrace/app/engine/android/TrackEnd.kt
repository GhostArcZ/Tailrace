package com.tailrace.app.engine.android

/**
 * When a track is over, worked out from its samples as they pass. Bare AAC frames say how long they
 * last; a picture doesn't, and is taken to show for as long as the one shown before it did.
 */
internal class TrackEnd {
    private var top = Long.MIN_VALUE
    private var second = Long.MIN_VALUE
    private var reach = Long.MIN_VALUE

    /** A sample plays at [time], for [length]; 0 when it doesn't say. They needn't come in the order they are shown. */
    fun add(time: Long, length: Long = 0) {
        if (time > top) {
            second = top
            top = time
        } else if (time > second && time < top) {
            second = time
        }
        if (length > 0) reach = maxOf(reach, time + length)
    }

    /** Null while there was no sample. */
    fun time(): Long? = when {
        top == Long.MIN_VALUE -> null
        reach > top -> reach
        second == Long.MIN_VALUE -> top + USUAL_US
        else -> top + (top - second).coerceAtMost(LONGEST_US)
    }

    private companion object {
        /** With one picture there is nothing to go by. */
        const val USUAL_US = 40_000L

        /** A picture that stands for longer than this isn't what the last one goes by. */
        const val LONGEST_US = 1_000_000L
    }
}
