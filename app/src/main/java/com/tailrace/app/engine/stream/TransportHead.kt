package com.tailrace.app.engine.stream

/**
 * What is put before a joined transport stream so that all of it keeps its time. Android's reader
 * takes the first time it comes across for zero, and whatever is earlier for zero too. That is
 * often the first picture's, with the sound starting a little before it: the first piece of sound
 * then came late, reached over the start of the next, and a frame of it was left out. So the
 * stream begins with its tables and an empty piece of sound that has the earliest time of all, and
 * another that ends it.
 */
internal object TransportHead {
    /** The first picture and the first sound are looked for in this much. */
    const val SEARCH_BYTES = TransportTail.END_BYTES

    private const val PACKET = TransportTail.PACKET
    private const val CLOCK_MASK = (1L shl 33) - 1

    /** A server that starts its clock again in every part needn't start it at the very same time: a tenth of a second earlier is enough. */
    private const val MARGIN = 9_000L

    /** Of sound that isn't in what is looked at, behind big pictures or in a later part: [PacketNumbers] has it go on from the head, whatever it is. */
    private const val ANY_NUMBER = 2

    /** The bytes to put before a stream that begins with [start] (whole packets); null when it doesn't have both picture and sound, which alone needs none. Its sound may come later than that. */
    fun of(start: ByteArray): ByteArray? {
        val tables = TransportTail.tables(start) ?: return null
        val sound = tables.streams.firstOrNull { it.isSound } ?: return null
        if (tables.streams.all { it.isSound }) return null
        val times = tables.streams.mapNotNull { firstTime(start, it.pid) }
        // The clock starts over every 26 hours: earlier is what is a little behind, however the numbers read.
        val first = times.reduceOrNull { a, b -> if (PackedAudio.apart(b, a).let { it != null && it < 0 }) b else a } ?: return null
        val number = (0..start.size - PACKET step PACKET).firstOrNull { TransportTail.pidOf(start, it) == sound.pid && start[it + 3].toInt() and 0x10 != 0 }
            ?.let { start[it + 3].toInt() and 0xf } ?: ANY_NUMBER
        val time = maxOf(0, first - MARGIN)
        return tables.packets + TransportTail.packet(sound.pid, number - 2 and 0xf, soundAt(time)) + TransportTail.packet(sound.pid, number - 1 and 0xf, TransportTail.SOUND_START)
    }

    /** The first time given in the stream [pid]. */
    private fun firstTime(b: ByteArray, pid: Int): Long? =
        (0..b.size - PACKET step PACKET).firstNotNullOfOrNull { at -> if (TransportTail.pidOf(b, at) == pid) PackedAudio.timeIn(b, at) else null }

    /** The start of a piece of sound that has a time, and nothing else. */
    private fun soundAt(time: Long): ByteArray {
        val t = time and CLOCK_MASK
        return byteArrayOf(
            0, 0, 1, 0xc0.toByte(), 0, 8, 0x80.toByte(), 0x80.toByte(), 5,
            (0x21 or (t shr 29).toInt() and 0x2f).toByte(), (t shr 22).toByte(), ((t shr 14).toInt() or 1).toByte(), (t shr 7).toByte(), ((t shl 1).toInt() or 1).toByte(),
        )
    }
}
