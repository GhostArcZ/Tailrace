package com.tailrace.app.engine.android

/**
 * How long an MP4's last picture has to last. Pictures that are stored in another order than they are
 * shown get an "edit" from the system's writer, which says what of them plays. When they start a little
 * after the sound it begins that much later, but is no longer for it, so it ends too soon: a player that
 * goes by it leaves out the last pictures. The last one is given that much more time instead.
 */
internal class PictureEnd {
    private var first = 0L
    private var top = Long.MIN_VALUE
    private var second = Long.MIN_VALUE
    private var isReordered = false

    /** A picture was written that shows at [time]. */
    fun add(time: Long) {
        if (top == Long.MIN_VALUE) first = time
        if (time < top) isReordered = true
        if (time > top) {
            second = top
            top = time
        } else if (time > second) {
            second = time
        }
    }

    /** When the last picture is over; null when it needn't be said. */
    fun time(): Long? {
        if (!isReordered || first <= 0) return null
        return top + (top - second).coerceAtMost(LONGEST_US) + first
    }

    private companion object {
        /** A picture that stands for longer than this isn't what the last one goes by. */
        const val LONGEST_US = 1_000_000L
    }
}
