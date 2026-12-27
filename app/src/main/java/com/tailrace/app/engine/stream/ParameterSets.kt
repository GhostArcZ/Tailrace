package com.tailrace.app.engine.stream

/**
 * The settings a decoder needs before an H.264 or HEVC picture (its parameter sets). An MP4 holds
 * one set for the whole video, but a stream's parts can come from different encoders (an advert in
 * a show). Put in front of a key frame, as a transport stream has them, they hold from there on.
 */
object ParameterSets {
    /**
     * Where in the picture [sample] (its first [size] bytes, each unit behind a start code) the
     * settings go: at the start, or after the unit that marks it. -1 when it has its own, or isn't made of such units.
     */
    fun placeIn(sample: ByteArray, size: Int, hevc: Boolean): Int {
        var at = startCode(sample, 0, size)
        if (at != 0) return -1
        var place = 0
        while (at >= 0) {
            val unit = at + codeLength(sample, at)
            if (unit >= size) return place
            val first = sample[unit].toInt() and 0xFF
            val type = if (hevc) (first shr 1) and 0x3F else first and 0x1F
            when {
                type in (if (hevc) HEVC_SETS else AVC_SETS) -> return -1
                // The picture itself: nothing after it matters.
                type <= (if (hevc) HEVC_LAST_PICTURE else AVC_LAST_PICTURE) -> return place
            }
            val next = startCode(sample, unit, size)
            if (type == (if (hevc) HEVC_DELIMITER else AVC_DELIMITER)) place = if (next < 0) size else next
            at = next
        }
        return place
    }

    /** Where the next start code (00 00 01, or 00 00 00 01) is from [from] on; -1 for none. */
    private fun startCode(data: ByteArray, from: Int, size: Int): Int {
        var i = from
        while (i + 2 < size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) return i
                if (i + 3 < size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) return i
            }
            i++
        }
        return -1
    }

    private fun codeLength(data: ByteArray, at: Int): Int = if (data[at + 2].toInt() == 1) 3 else 4

    private val AVC_SETS = 7..8
    private const val AVC_DELIMITER = 9
    private const val AVC_LAST_PICTURE = 5
    private val HEVC_SETS = 32..34
    private const val HEVC_DELIMITER = 35
    private const val HEVC_LAST_PICTURE = 31
}
