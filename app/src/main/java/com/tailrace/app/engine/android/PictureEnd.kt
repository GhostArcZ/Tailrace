package com.tailrace.app.engine.android

/**
 * How long an MP4's last picture has to last. Pictures that are stored in another order than they are
 * shown wait in the file, for as long as the furthest of them is brought forward, and an "edit" from the
 * system's writer takes that wait off again. When the pictures start after the sound, the writer takes
 * off less, or nothing, but the edit is no longer for it. So it ends too soon, and a player that goes by
 * it leaves out the last pictures. The last one is given what is missing instead. And when they start
 * with the sound or before it, the writer still ends where the last one shown begins: it is told the end.
 */
internal class PictureEnd {
    private var first = 0L
    private var top = Long.MIN_VALUE
    private val end = TrackEnd()

    /** How long pictures wait in the file. */
    private var wait = 0L

    /** A picture was written that shows at [time]. */
    fun add(time: Long) {
        if (top == Long.MIN_VALUE) first = time else wait = maxOf(wait, top - time)
        top = maxOf(top, time)
        end.add(time)
    }

    /** When the last picture is over; null when it needn't be said. */
    fun time(): Long? {
        return if (wait > 0) end.time()?.plus(minOf(first, wait)) else null
    }
}
