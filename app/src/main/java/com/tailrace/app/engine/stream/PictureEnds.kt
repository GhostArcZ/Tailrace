package com.tailrace.app.engine.stream

/**
 * Takes away the empty bytes some servers put behind every picture of a transport stream. They mean
 * nothing, but Android's reader takes a picture to end before them, and what is left of its packet
 * then gives its time to the next picture. So every picture had the time of the one before it. Where
 * pictures are stored in another order than they are shown, the video went back and forth, and
 * players that leave out what comes too late showed about half of it.
 *
 * The packets stay where they are: one with less in it is filled up, as the format has it. A zero
 * is taken away only where the picture is known to be over: a server may also cut a stream into
 * parts in the middle of one, right behind a zero that counts. One of these per run of parts.
 */
internal class PictureEnds {
    /** The streams in the middle of a picture whose start is done with, and which doesn't say how long it is. */
    private val begun = HashSet<Int>()

    /**
     * A picture whose first packet here is at [first]; [held] is what its packets hold so far, its header of [header] bytes included.
     * [length]: what it says it weighs, 0 when it doesn't.
     */
    private class Picture(val first: Int, val header: Int, val length: Int) {
        var last = first
        var beforeLast = -1
        var held = 0
    }

    /**
     * Trims the pictures in the first [size] bytes of [b], which are whole packets. How a picture ends is
     * known only once the next one starts, so this returns how many bytes are done with: the rest is
     * to be given again, with more behind it. With [goesOn] all of it is done with; it says of a stream
     * whether what comes next goes on with the picture begun here, which then keeps all it has.
     */
    fun trim(b: ByteArray, size: Int, goesOn: ((Int) -> Boolean)? = null): Int {
        val open = HashMap<Int, Picture>()
        for (at in 0..size - PACKET step PACKET) {
            val flags = b.at(at + 3)
            if (b[at] != SYNC || flags and HAS_PAYLOAD == 0) continue
            val from = payloadOf(b, at)
            if (from >= at + PACKET) continue
            val pid = TransportTail.pidOf(b, at)
            if (b.at(at + 1) and STARTS != 0) {
                val header = headerAt(b, at)
                // What goes on in the next packet of pictures may be cut anywhere, also at a zero that counts.
                open.remove(pid)?.let { if (header != null && startsUnit(b, from + header, at + PACKET)) end(b, it) }
                begun -= pid
                if (header != null) open[pid] = Picture(at, header, b.at(from + LENGTH_AT) shl 8 or b.at(from + LENGTH_AT + 1))
            } else {
                val picture = open[pid]
                if (picture != null) {
                    picture.beforeLast = picture.last
                    picture.last = at
                } else if (pid in begun) open[pid] = Picture(at, 0, 0)
            }
            open[pid]?.let { it.held += at + PACKET - from }
        }
        if (goesOn == null) return open.values.minOfOrNull { it.first } ?: (size / PACKET * PACKET)
        for ((pid, picture) in open) {
            // One that says how long it is has all of it or is left alone.
            if (picture.length == 0 && goesOn(pid)) begun += pid
            else {
                end(b, picture)
                begun -= pid
            }
        }
        return size
    }

    private fun end(b: ByteArray, picture: Picture) {
        val length = picture.length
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

    /** Where what belongs to the picture itself starts in the packet at [at]. */
    private fun dataOf(b: ByteArray, picture: Picture, at: Int) = payloadOf(b, at) + if (at == picture.first) picture.header else 0

    companion object {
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

        /** Whether a new picture of the stream [pid] is the first of it in [part], which are whole packets. If not, the one before may go on there. */
        fun startsWithPicture(part: ByteArray, pid: Int): Boolean {
            val at = (0..part.size - PACKET step PACKET).firstOrNull {
                part[it] == SYNC && TransportTail.pidOf(part, it) == pid && part.at(it + 3) and HAS_PAYLOAD != 0 && payloadOf(part, it) < it + PACKET
            } ?: return false
            val header = headerAt(part, at) ?: return false
            return startsUnit(part, payloadOf(part, at) + header, at + PACKET)
        }

        /** Whether a stream's last packet in [end], which are whole packets, ends with a zero: it may be empty, or in the middle of a picture. */
        fun mayEndEmpty(end: ByteArray): Boolean {
            val seen = HashSet<Int>()
            return (end.size - PACKET downTo 0 step PACKET).any {
                end[it] == SYNC && end.at(it + 3) and HAS_PAYLOAD != 0 && payloadOf(end, it) < it + PACKET &&
                    seen.add(TransportTail.pidOf(end, it)) && end[it + PACKET - 1].toInt() == 0
            }
        }

        private fun emptyAtEnd(b: ByteArray, from: Int, end: Int): Int {
            var at = end
            while (at > from && b[at - 1].toInt() == 0) at--
            return end - maxOf(at, from)
        }

        /** Where the payload of the packet at [at] starts. */
        private fun payloadOf(b: ByteArray, at: Int) = at + 4 + if (b.at(at + 3) and HAS_EXTRA != 0) 1 + b.at(at + 4) else 0

        /** How long the header is behind which a picture starts in the packet at [at]; null when none does, or not all of the header is there. */
        private fun headerAt(b: ByteArray, at: Int): Int? {
            val from = payloadOf(b, at)
            val end = at + PACKET
            if (b.at(at + 1) and STARTS == 0 || b.at(at + 3) and SCRAMBLED != 0 || from + HEADER > end) return null
            if (b[from].toInt() != 0 || b[from + 1].toInt() != 0 || b[from + 2].toInt() != 1 || b.at(from + 3) !in PICTURES) return null
            return (HEADER + b.at(from + HEADER - 1)).takeIf { from + it <= end }
        }

        /** One of the units a picture is made of starts at [from]: two or three zeros and a one. */
        private fun startsUnit(b: ByteArray, from: Int, end: Int): Boolean {
            var one = from
            while (one < end && b[one].toInt() == 0) one++
            return one < end && b[one].toInt() == 1 && one - from >= 2
        }

        private fun ByteArray.at(i: Int) = this[i].toInt() and 0xff
    }
}
