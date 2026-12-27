package com.tailrace.app.engine.stream

/**
 * What is put behind a joined transport stream so that its last picture is read. A transport
 * stream doesn't say where a picture ends: a reader knows by the start of the next one. Android's
 * lets go of the picture it was still waiting on when the file ends, so every combined video was a
 * frame short. Two packets of the picture's own that hold nothing but "a new picture starts here"
 * ("access unit delimiters") end it; there is no picture in them, and no time.
 */
internal object TransportTail {
    const val PACKET = 188

    /** The start of a file holds its tables: this much is enough of it. */
    const val HEAD_BYTES = PACKET * 1024

    /** The last picture packet is looked for in this much of the end: other tracks' packets lie between. */
    const val END_BYTES = PACKET * 8 * 1024

    private const val SYNC = 0x47
    private const val PACKETS = 2
    private const val DELIMITERS = 3
    private const val AVC = 0x1b
    private const val HEVC = 0x24
    private val AVC_DELIMITER = byteArrayOf(0, 0, 0, 1, 0x09, 0xf0.toByte())
    private val HEVC_DELIMITER = byteArrayOf(0, 0, 0, 1, 0x46, 0x01, 0x50)

    /** A picture stream's packet header, of unknown length and without a time. */
    private val PICTURE_START = byteArrayOf(0, 0, 1, 0xe0.toByte(), 0, 0, 0x80.toByte(), 0, 0)

    /**
     * The bytes to add to a file that begins with [head] and ends with [end] (whole packets; both can
     * be all of it). Null when it isn't a transport stream with H.264 or HEVC pictures.
     */
    fun of(head: ByteArray, end: ByteArray): ByteArray? {
        if (end.size < PACKET || end.size % PACKET != 0) return null
        val (pid, type) = picture(head) ?: return null
        val last = (end.size - PACKET downTo 0 step PACKET).firstOrNull { at ->
            if (end[at].toInt() != SYNC) return null
            // Only packets with a payload count.
            pidOf(end, at) == pid && end[at + 3].toInt() and 0x10 != 0
        } ?: return null
        // Its packets are numbered, 0 to 15 over and over: one out of turn would be taken for a gap, and the picture dropped.
        val number = end[last + 3].toInt() and 0xf
        val delimiter = if (type == HEVC) HEVC_DELIMITER else AVC_DELIMITER
        // The first ends the last picture's packets, the second its own: a reader looks at what is in one only once it is over.
        return (1..PACKETS).map { packet(pid, number + it and 0xf, delimiter) }.reduce(ByteArray::plus)
    }

    private fun packet(pid: Int, number: Int, delimiter: ByteArray): ByteArray {
        val out = ByteArray(PACKET) { -1 }
        val payload = (0 until DELIMITERS).fold(PICTURE_START) { all, _ -> all + delimiter }
        out[0] = SYNC.toByte()
        // 0x40: something starts in it.
        out[1] = (0x40 or (pid shr 8)).toByte()
        out[2] = pid.toByte()
        // 0x30: filling, then the payload.
        out[3] = (0x30 or number).toByte()
        out[4] = (PACKET - 5 - payload.size).toByte()
        out[5] = 0
        payload.copyInto(out, PACKET - payload.size)
        return out
    }

    private fun pidOf(b: ByteArray, at: Int) = (b[at + 1].toInt() and 0x1f shl 8) or (b[at + 2].toInt() and 0xff)

    /** The number and kind of the first picture stream in the tables of [head]. */
    private fun picture(head: ByteArray): Pair<Int, Int>? {
        var map = -1
        for (at in 0..head.size - PACKET step PACKET) {
            if (head[at].toInt() != SYNC) return null
            val pid = pidOf(head, at)
            if (pid != 0 && pid != map) continue
            val table = table(head, at) ?: continue
            if (pid == 0) {
                // Programs: the first that isn't the network's own (0).
                map = (8..table.size - 8 step 4).firstOrNull { table.u16(it) != 0 }?.let { table.u16(it + 2) and 0x1fff } ?: continue
            } else {
                if (table.size < 12) continue
                var i = 12 + (table.u16(10) and 0xfff)
                while (i + 5 <= table.size - 4) {
                    val type = table[i].toInt() and 0xff
                    if (type == AVC || type == HEVC) return (table.u16(i + 1) and 0x1fff) to type
                    i += 5 + (table.u16(i + 3) and 0xfff)
                }
                return null
            }
        }
        return null
    }

    /** The table that starts in the packet at [at], when all of it is in there. */
    private fun table(b: ByteArray, at: Int): ByteArray? {
        val flags = b[at + 3].toInt()
        if (b[at + 1].toInt() and 0x40 == 0 || flags and 0x10 == 0) return null
        var i = at + 4
        if (flags and 0x20 != 0) i += 1 + (b[i].toInt() and 0xff)
        if (i >= at + PACKET) return null
        i += 1 + (b[i].toInt() and 0xff)
        if (i + 3 > at + PACKET) return null
        val size = 3 + (b.u16(i + 1) and 0xfff)
        return if (i + size > at + PACKET) null else b.copyOfRange(i, i + size)
    }

    private fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xff shl 8) or (this[at + 1].toInt() and 0xff)
}
