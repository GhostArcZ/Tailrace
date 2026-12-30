package com.tailrace.app.engine.stream

/** The test streams under `androidTest/assets/hls`, read as classpath resources. */
object HlsFixtures {
    fun bytes(path: String): ByteArray =
        (HlsFixtures::class.java.classLoader!!.getResourceAsStream("hls/$path") ?: error("missing fixture hls/$path")).use { it.readBytes() }

    /** [part] as many servers make them: its packets numbered from 0, whatever the part before ended with. */
    fun restarted(part: ByteArray): ByteArray = part.copyOf().also { b ->
        val next = HashMap<Int, Int>()
        for (at in b.indices step TransportTail.PACKET) {
            val pid = (b[at + 1].toInt() and 0x1f shl 8) or (b[at + 2].toInt() and 0xff)
            val flags = b[at + 3].toInt()
            val number = next[pid] ?: 0
            if (flags and 0x10 != 0) next[pid] = number + 1 and 0xf
            b[at + 3] = (flags and 0xf0 or if (flags and 0x10 != 0) number else number - 1 and 0xf).toByte()
        }
    }

    /** [joined] as it is saved: with the end of its last picture and sound, when it is a transport stream (see [TransportTail]). */
    fun ended(joined: ByteArray): ByteArray = joined + (TransportTail.of(joined, joined.copyOfRange(joined.size - joined.size / 188 * 188, joined.size)) ?: ByteArray(0))

    /** [parts] with their packets numbered on from one to the next (see [PacketNumbers]). */
    fun numbered(parts: List<ByteArray>): ByteArray =
        PacketNumbers().let { n -> parts.map { part -> part.copyOf().also { n.carryOn(it, it.size) } }.fold(ByteArray(0), ByteArray::plus) }

    /** [part], whose packets are numbered from 0, as it follows [before] whatever numbers that ends with. Worked out without [PacketNumbers]. */
    fun numberedAfter(before: ByteArray, part: ByteArray): ByteArray = part.copyOf().also { b ->
        val last = HashMap<Int, Int>()
        for (at in before.indices step TransportTail.PACKET) if (before[at + 3].toInt() and 0x10 != 0) last[TransportTail.pidOf(before, at)] = before[at + 3].toInt() and 0xf
        for (at in b.indices step TransportTail.PACKET) {
            val flags = b[at + 3].toInt()
            b[at + 3] = (flags and 0xf0 or (last.getValue(TransportTail.pidOf(b, at)) + 1 + (flags and 0xf) and 0xf)).toByte()
        }
    }

    /** A run made of [parts], as it is saved: a transport stream has a beginning and an end of its own, and is numbered as one. */
    fun saved(parts: List<ByteArray>): ByteArray {
        val head = TransportHead.of(parts.first())
        return ended(if (head != null) numbered(listOf(head) + parts) else parts.fold(ByteArray(0), ByteArray::plus))
    }

    fun text(path: String): String = bytes(path).decodeToString()
}
