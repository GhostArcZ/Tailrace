package com.tailrace.app.engine.stream

/**
 * What is put behind a joined transport stream so that its last picture and its last piece of sound
 * are read. A transport stream needn't say where one ends: a reader knows by the start of the next.
 * Android's lets go of what it was still waiting on when the file ends, so every combined video was
 * a frame short, and its sound up to half a second. Two packets of the picture's own that hold
 * nothing but "a new picture starts here" ("access unit delimiters") end it, and one that starts
 * an empty piece of sound ends that; there is no picture or sound in them, and no time.
 */
internal object TransportTail {
    const val PACKET = 188

    /** The start of a file holds its tables: this much is enough of it. */
    const val HEAD_BYTES = PACKET * 1024

    /** The last picture packet is looked for in this much of the end: other tracks' packets lie between. */
    const val END_BYTES = PACKET * 8 * 1024

    const val SYNC = 0x47
    private const val PACKETS = 2
    private const val DELIMITERS = 3
    private const val AVC = 0x1b
    private const val HEVC = 0x24

    /** MPEG sound, AAC in both wrappers, AC-3 and E-AC-3. */
    private val SOUND = setOf(0x03, 0x04, 0x0f, 0x11, 0x81, 0x87)
    private val AVC_DELIMITER = byteArrayOf(0, 0, 0, 1, 0x09, 0xf0.toByte())
    private val HEVC_DELIMITER = byteArrayOf(0, 0, 0, 1, 0x46, 0x01, 0x50)

    /** A picture stream's packet header, of unknown length and without a time. */
    private val PICTURE_START = byteArrayOf(0, 0, 1, 0xe0.toByte(), 0, 0, 0x80.toByte(), 0, 0)

    /** A sound stream's, which holds nothing. */
    val SOUND_START = byteArrayOf(0, 0, 1, 0xc0.toByte(), 0, 3, 0x80.toByte(), 0, 0)

    /**
     * The bytes to add to a file that begins with [head] and ends with [end] (whole packets; both can
     * be all of it). Null when it isn't a transport stream with pictures or sound of a known kind.
     */
    fun of(head: ByteArray, end: ByteArray): ByteArray? {
        if (end.size < PACKET || end.size % PACKET != 0) return null
        return tables(head)?.streams?.mapNotNull { endOf(it, end) }?.reduceOrNull(ByteArray::plus)
    }

    /** Ends the last unit of [stream]; null when [end] has none of it. */
    private fun endOf(stream: Stream, end: ByteArray): ByteArray? {
        val pid = stream.pid
        val last = (end.size - PACKET downTo 0 step PACKET).firstOrNull { at ->
            if (end[at].toInt() != SYNC) return null
            // Only packets with a payload count.
            pidOf(end, at) == pid && end[at + 3].toInt() and 0x10 != 0
        } ?: return null
        // Its packets are numbered, 0 to 15 over and over: one out of turn would be taken for a gap, and the unit dropped.
        val number = end[last + 3].toInt() and 0xf
        if (stream.isSound) return packet(pid, number + 1 and 0xf, SOUND_START)
        val delimiter = if (stream.type == HEVC) HEVC_DELIMITER else AVC_DELIMITER
        val start = (0 until DELIMITERS).fold(PICTURE_START) { all, _ -> all + delimiter }
        // The first ends the last picture's packets, the second its own: a reader looks at what is in one only once it is over.
        return (1..PACKETS).map { packet(pid, number + it and 0xf, start) }.reduce(ByteArray::plus)
    }

    /** A packet of the stream [pid] in which [payload] starts. */
    fun packet(pid: Int, number: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(PACKET) { -1 }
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

    fun pidOf(b: ByteArray, at: Int) = (b[at + 1].toInt() and 0x1f shl 8) or (b[at + 2].toInt() and 0xff)

    class Stream(val pid: Int, val type: Int) {
        val isSound = type in SOUND
    }

    /** The first picture stream and every sound stream a transport stream says it has, and the two [packets] that say so. */
    class Tables(val packets: ByteArray, val streams: List<Stream>)

    /** Of the transport stream that begins with [head]; null when it isn't one. */
    fun tables(head: ByteArray): Tables? {
        var map = -1
        var first = ByteArray(0)
        for (at in 0..head.size - PACKET step PACKET) {
            if (head[at].toInt() != SYNC) return null
            val pid = pidOf(head, at)
            if (pid != 0 && pid != map) continue
            val table = table(head, at) ?: continue
            if (pid == 0) {
                // Programs: the first that isn't the network's own (0).
                map = (8..table.size - 8 step 4).firstOrNull { table.u16(it) != 0 }?.let { table.u16(it + 2) and 0x1fff } ?: continue
                first = head.copyOfRange(at, at + PACKET)
            } else {
                if (table.size < 12) continue
                val found = ArrayList<Stream>()
                var i = 12 + (table.u16(10) and 0xfff)
                while (i + 5 <= table.size - 4) {
                    val type = table[i].toInt() and 0xff
                    val stream = Stream(table.u16(i + 1) and 0x1fff, type)
                    val isPicture = type == AVC || type == HEVC
                    if (stream.isSound || isPicture && found.all { it.isSound }) found += stream
                    i += 5 + (table.u16(i + 3) and 0xfff)
                }
                return Tables(first + head.copyOfRange(at, at + PACKET), found)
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
