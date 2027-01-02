package com.tailrace.app.engine.stream

/**
 * Sound an HLS stream sends as bare AAC or MP3 frames, without a container ("packed audio", RFC 8216
 * §3.4). Each part then starts with an ID3 tag that says when it plays, on the clock of the
 * transport stream the picture is in. Joined as they come, those tags lie in the middle of the
 * sound, where a reader takes the first one for the end of it.
 */
internal object PackedAudio {
    private const val HEADER = 10
    private const val FOOTER_FLAG = 0x10
    private const val EXTENDED_FLAG = 0x40
    private const val OWNER = "com.apple.streaming.transportStreamTimestamp"
    private const val PACKET = 188
    private const val SYNC = 0x47
    private const val CLOCK_BITS = 33
    private const val CLOCK_HZ = 90_000L

    /** What a transport stream calls its pieces of sound, and of picture. AC-3 is the first of these, but so are tags with a time. */
    private val SOUNDS = 0xbd..0xdf
    private val PICTURES = 0xe0..0xef

    /** Sound and picture that start further apart than this don't go by the same clock. */
    private const val MAX_APART_US = 10_000_000L

    /** How long the ID3 tag that [head] (the first bytes of a file) starts with is, all of it; 0 without one. */
    fun tagLength(head: ByteArray): Long {
        if (head.size < HEADER || head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) return 0
        if ((6..9).any { head[it] < 0 }) return 0
        val footer = if (head[5].toInt() and FOOTER_FLAG != 0) HEADER else 0
        return HEADER + syncSafe(head, 6) + footer
    }

    /** When the sound of a file that begins with [head] starts, in ticks of the transport stream's clock; null when it doesn't say. */
    fun startOf(head: ByteArray): Long? {
        val end = minOf(tagLength(head), head.size.toLong()).toInt()
        var at = HEADER
        if (end >= HEADER + 4 && head[5].toInt() and EXTENDED_FLAG != 0) {
            // A second header before what the tag says: its length counts itself from version 4 on.
            val extended = if (head[3] >= 4) syncSafe(head, HEADER) else plain(head, HEADER) + 4
            if (extended !in 4..end) return null
            at += extended.toInt()
        }
        while (at + HEADER <= end) {
            val size = (if (head[3] >= 4) syncSafe(head, at + 4) else plain(head, at + 4)).takeIf { it in 1..end } ?: return null
            val body = at + HEADER
            if (body + size > end) return null
            if (String(head, at, 4, Charsets.ISO_8859_1) == "PRIV") {
                val content = String(head, body, size.toInt(), Charsets.ISO_8859_1)
                if (content.substringBefore('\u0000') == OWNER && content.length >= OWNER.length + 1 + 8) {
                    var time = 0L
                    for (i in 0 until 8) time = time shl 8 or (head[body + OWNER.length + 1 + i].toLong() and 0xff)
                    return time and ((1L shl CLOCK_BITS) - 1)
                }
            }
            at = body + size.toInt()
        }
        return null
    }

    /** When the first picture of the transport stream that begins with [head] shows, in ticks of its clock; null when none is found. */
    fun firstPicture(head: ByteArray): Long? = firstTime(head, PICTURES) { true }

    /** ...and when the first sound of its first sound stream starts, which isn't in the empty piece it may begin with (see [TransportHead]). */
    fun firstSound(head: ByteArray): Long? {
        val pid = TransportTail.tables(head)?.streams?.firstOrNull { it.isSound }?.pid ?: return null
        return firstTime(head, SOUNDS) { packet -> TransportTail.pidOf(head, packet) == pid && !isEmpty(head, packet) }
    }

    private fun firstTime(head: ByteArray, kinds: IntRange, isWanted: (Int) -> Boolean): Long? {
        for (packet in 0..head.size - PACKET step PACKET) {
            if (head[packet].toInt() != SYNC) return null
            timeIn(head, packet, kinds)?.takeIf { isWanted(packet) }?.let { return it }
        }
        return null
    }

    /** Where the payload of the packet at [packet] of [b] starts: an adaptation field comes before it. */
    private fun payloadOf(b: ByteArray, packet: Int) = packet + 4 + if (b[packet + 3].toInt() and 0x20 != 0) 1 + (b[packet + 4].toInt() and 0xff) else 0

    /** The piece that starts in the packet at [packet], which has a time, has nothing else. */
    private fun isEmpty(b: ByteArray, packet: Int): Boolean {
        val at = payloadOf(b, packet)
        fun u(i: Int) = b[at + i].toInt() and 0xff
        // Its length counts what follows it: three bytes, and as many more as the last of them says.
        return u(4) shl 8 or u(5) == 3 + u(8)
    }

    /** The time of the piece of picture or sound that starts in the packet at [packet] of [b]; null when none does, or it has none. */
    fun timeIn(b: ByteArray, packet: Int, kinds: IntRange = SOUNDS.first..PICTURES.last): Long? {
        val starts = b[packet + 1].toInt() and 0x40 != 0
        val at = payloadOf(b, packet)
        if (!starts || b[packet + 3].toInt() and 0x10 == 0 || at + 14 > packet + PACKET) return null
        fun u(i: Int) = b[at + i].toLong() and 0xff
        val wanted = u(0) == 0L && u(1) == 0L && u(2) == 1L && u(3).toInt() in kinds
        if (!wanted || u(7) and 0x80 == 0L) return null
        return (u(9) shr 1 and 7 shl 30) or (u(10) shl 22) or (u(11) shr 1 shl 15) or (u(12) shl 7) or (u(13) shr 1)
    }

    /**
     * How long after the picture ([picture]) the sound ([sound]) starts, in microseconds; the clock
     * they are read from starts over every 26 hours. Null when they are too far apart to belong together.
     */
    fun apart(sound: Long, picture: Long): Long? {
        val round = 1L shl CLOCK_BITS
        val ticks = Math.floorMod(sound - picture + round / 2, round) - round / 2
        return (ticks * 1_000_000 / CLOCK_HZ).takeIf { it in -MAX_APART_US..MAX_APART_US }
    }

    private fun syncSafe(b: ByteArray, at: Int): Long = (0 until 4).fold(0L) { n, i -> n shl 7 or (b[at + i].toLong() and 0x7f) }

    private fun plain(b: ByteArray, at: Int): Long = (0 until 4).fold(0L) { n, i -> n shl 8 or (b[at + i].toLong() and 0xff) }
}
