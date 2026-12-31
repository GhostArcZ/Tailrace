package com.tailrace.app.engine.stream

/**
 * Takes away the empty bytes some servers put behind every picture of a transport stream. They mean
 * nothing, but Android's reader takes a picture to end before them, and what is left of its packet
 * then gives its time to the next picture. So every picture had the time of the one before it. Where
 * pictures are stored in another order than they are shown, the video went back and forth, and
 * players that leave out what comes too late showed about half of it.
 *
 * The packets stay where they are: one with less in it is filled up, as the format has it.
 */
internal object PictureEnds {
    private const val PACKET = TransportTail.PACKET
    private const val SYNC = 0x47.toByte()
    private const val STARTS = 0x40
    private const val SCRAMBLED = 0xc0
    private const val HAS_EXTRA = 0x20
    private const val HAS_PAYLOAD = 0x10
    private const val LENGTH_AT = 4

    /** What a picture's own header takes at least, up to where it says how much more it is. */
    private const val HEADER = 9
    private val PICTURES = 0xe0..0xef

    /** A picture that began in the packet at [first]; [held] is what its packets hold so far, its header of [header] bytes included. */
    private class Picture(val first: Int, val header: Int) {
        var last = first
        var beforeLast = -1
        var held = 0
    }

    /**
     * Trims the pictures in the first [size] bytes of [b], which are whole packets. How a picture ends is
     * known only once the next one starts, so this returns how many bytes are done with: the rest is
     * to be given again, with more behind it. [isEnd]: nothing more comes, and all of it is done with.
     */
    fun trim(b: ByteArray, size: Int, isEnd: Boolean): Int {
        val open = HashMap<Int, Picture>()
        for (at in 0..size - PACKET step PACKET) {
            val flags = b.at(at + 3)
            if (b[at] != SYNC || flags and HAS_PAYLOAD == 0) continue
            val from = payloadOf(b, at)
            if (from >= at + PACKET) continue
            val pid = TransportTail.pidOf(b, at)
            if (b.at(at + 1) and STARTS != 0) {
                val header = if (flags and SCRAMBLED == 0) headerOf(b, from, at + PACKET) else null
                val before = open.remove(pid)
                // What goes on in the next packet of pictures may be cut anywhere, also at a zero that counts.
                if (before != null && header != null && startsUnit(b, from + header, at + PACKET)) end(b, before)
                if (header != null) open[pid] = Picture(at, header)
            } else {
                open[pid]?.let {
                    it.beforeLast = it.last
                    it.last = at
                }
            }
            open[pid]?.let { it.held += at + PACKET - from }
        }
        if (!isEnd) return open.values.minOfOrNull { it.first } ?: (size / PACKET * PACKET)
        for (picture in open.values) {
            // Every part begins with a picture, so the last one of a part is whole.
            if (startsUnit(b, payloadOf(b, picture.first) + picture.header, picture.first + PACKET)) end(b, picture)
        }
        return size
    }

    private fun end(b: ByteArray, picture: Picture) {
        val lengthAt = payloadOf(b, picture.first) + LENGTH_AT
        val length = b.at(lengthAt) shl 8 or b.at(lengthAt + 1)
        // Some of it is missing, or it is over before its packets are.
        if (length != 0 && length + LENGTH_AT + 2 != picture.held) return
        val last = picture.last
        val lastHolds = last + PACKET - dataOf(b, picture, last)
        val empty = emptyAtEnd(b, dataOf(b, picture, last), last + PACKET)
        if (empty == 0) return
        val trimmed: Int
        if (empty < lastHolds) {
            trimmed = empty
            hold(b, last, last + PACKET - payloadOf(b, last) - empty)
        } else {
            // Nothing would be left in the last packet, and one can't be taken out: it gets a byte of the one before.
            val before = picture.beforeLast
            if (before < 0) return
            val more = emptyAtEnd(b, dataOf(b, picture, before), before + PACKET)
            if (before + PACKET - more - dataOf(b, picture, before) < 2) return
            trimmed = empty + more
            val end = b[before + PACKET - more - 1]
            hold(b, before, before + PACKET - payloadOf(b, before) - more - 1)
            hold(b, last, 1)
            b[last + PACKET - 1] = end
        }
        if (length != 0) {
            // Where it is may have changed: it moves with what is in its packet.
            val at = payloadOf(b, picture.first) + LENGTH_AT
            b[at] = (length - trimmed shr 8).toByte()
            b[at + 1] = (length - trimmed).toByte()
        }
    }

    /** The packet at [at] keeps only the first [bytes] of its payload, moved to its end, with filling in front. */
    private fun hold(b: ByteArray, at: Int, bytes: Int) {
        val from = payloadOf(b, at)
        val to = at + PACKET - bytes
        val extra = if (b.at(at + 3) and HAS_EXTRA != 0) b.at(at + 4) else 0
        b.copyInto(b, to, from, from + bytes)
        b[at + 3] = (b.at(at + 3) or HAS_EXTRA).toByte()
        b[at + 4] = (to - at - 5).toByte()
        // The first byte of what is extra says what is in there: nothing, if there was none.
        if (extra == 0 && to > at + 5) b[at + 5] = 0
        for (i in at + 5 + maxOf(1, extra) until to) b[i] = -1
    }

    private fun emptyAtEnd(b: ByteArray, from: Int, end: Int): Int = (end - 1 downTo from).takeWhile { b[it].toInt() == 0 }.size

    /** Where the payload of the packet at [at] starts. */
    private fun payloadOf(b: ByteArray, at: Int) = at + 4 + if (b.at(at + 3) and HAS_EXTRA != 0) 1 + b.at(at + 4) else 0

    /** Where what belongs to the picture itself starts in the packet at [at]. */
    private fun dataOf(b: ByteArray, picture: Picture, at: Int) = payloadOf(b, at) + if (at == picture.first) picture.header else 0

    /** How long the header is that starts at [from], when a picture does and all of it is before [end]. */
    private fun headerOf(b: ByteArray, from: Int, end: Int): Int? {
        if (from + HEADER > end || b[from].toInt() != 0 || b[from + 1].toInt() != 0 || b[from + 2].toInt() != 1 || b.at(from + 3) !in PICTURES) return null
        return (HEADER + b.at(from + HEADER - 1)).takeIf { from + it <= end }
    }

    /** One of the units a picture is made of starts at [from]: two or three zeros and a one. */
    private fun startsUnit(b: ByteArray, from: Int, end: Int): Boolean {
        val one = (from until end).firstOrNull { b[it].toInt() != 0 } ?: return false
        return b[one].toInt() == 1 && one - from >= 2
    }

    private fun ByteArray.at(i: Int) = this[i].toInt() and 0xff
}
