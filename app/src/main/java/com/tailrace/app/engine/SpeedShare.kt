package com.tailrace.app.engine

/**
 * One speed limit shared by takers that each keep to a limit of their own: all file downloads
 * together ([SpeedLimiter]) and each torrent (libtorrent's limit for it). Given the whole limit
 * each, a file and a torrent together went twice as fast as Settings says.
 */
object SpeedShare {
    /** What a taker used in the last second ([rate]) and the part of the limit it had then ([share]; 0: none yet). */
    data class Use(val rate: Long, val share: Long)

    /**
     * Each one's part of [limit], never more than it together. One that used nearly all of its part
     * may want more; another is left what it uses and some room to speed up in. Who asks for less
     * than an equal part gets that, and the rest is split among the others.
     */
    fun split(limit: Long, uses: List<Use>): List<Long> {
        if (uses.isEmpty()) return emptyList()
        val room = limit / ROOM_PART / uses.size
        val wants = uses.map { if (it.share <= 0 || it.rate >= it.share * HUNGRY) limit else (it.rate * GROWTH).toLong() + room }
        val shares = LongArray(uses.size)
        var left = limit
        wants.withIndex().sortedBy { it.value }.forEachIndexed { done, (i, want) ->
            shares[i] = minOf(want, left / (uses.size - done))
            left -= shares[i]
        }
        // What nobody wants now is there for whoever speeds up first.
        val spare = left / uses.size
        // Never 0: that would mean "no limit".
        return shares.map { (it + spare).coerceAtLeast(1) }
    }

    /** At this much of its part, a taker is held back by it. */
    private const val HUNGRY = 0.85
    private const val GROWTH = 1.25

    /** One part in this many is kept as room for the ones that use little, all together. */
    private const val ROOM_PART = 20
}
