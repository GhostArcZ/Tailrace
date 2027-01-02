package com.tailrace.app.engine.stream

import java.io.File
import java.io.FileInputStream

/**
 * Numbers the packets of a transport stream on from part to part. Each of its streams numbers its
 * packets, 0 to 15 over and over, and many servers start again at 0 in every part. Joined as they
 * are, Android's reader takes that for packets that got lost and drops what it hasn't finished
 * reading: the last picture and the last piece of sound of the part before. Nothing is missing
 * there, so the joined file is numbered as if it had been made in one go.
 *
 * Packets that really are missing stay so: inside a part, where a piece of sound was cut short, or
 * where a part starts in the middle of something, the numbers keep their jump, and the reader drops
 * what is broken instead of taking the pieces of two for one. A packet may also be sent twice, with the same number: Android's
 * reader takes the second for a jump as well, so it is made one that only fills the stream.
 */
internal class PacketNumbers private constructor(private val streams: MutableMap<Int, Counter>) {
    constructor() : this(HashMap())

    /** [source]: the last number as it came. [out]: as it was joined. [left]: how much of the unit begun is still to come, or [OPEN]. */
    private class Counter(var source: Int, var out: Int, var left: Int = OPEN) {
        /** The last packet of picture or sound; empty when that isn't known. */
        var last = NONE

        /** Nothing of it has come in the part being read: only there the numbers may have started again. */
        var isNewPart = false
    }

    /** Changes the numbers of the packets of [bytes] between [from] and [size], where one begins. [startsPart]: a new part begins with them. */
    fun carryOn(bytes: ByteArray, size: Int, startsPart: Boolean = true, from: Int = 0) {
        if (startsPart) streams.values.forEach { it.isNewPart = true }
        for (at in from..size - PACKET step PACKET) {
            if (bytes[at] == SYNC) carryOn(bytes, at, (bytes.at(at + 1) and 0x1f shl 8) or bytes.at(at + 2))
        }
    }

    private fun carryOn(b: ByteArray, at: Int, pid: Int) {
        if (pid == FILLING) return
        val flags = b.at(at + 3)
        val number = flags and 0xf
        val known = streams[pid]
        if (flags and HAS_PAYLOAD == 0) {
            // It has no number of its own, but repeats the last one.
            if (known != null) b[at + 3] = (flags and 0xf0 or known.out).toByte()
            return
        }
        val starts = b.at(at + 1) and STARTS != 0
        val payload = at + 4 + if (flags and HAS_EXTRA != 0) 1 + b.at(at + 4) else 0
        val counter = known ?: Counter(number, number).also { streams[pid] = it }
        if (known != null) {
            val step = number - counter.source and 0xf
            if (step == 0 && isTwice(counter.last, b, at, payload)) {
                b[at + 1] = (FILLING shr 8).toByte()
                b[at + 2] = FILLING.toByte()
                return
            }
            val whole = counter.isNewPart && starts && (counter.left == OPEN || counter.left == 0)
            counter.isNewPart = false
            counter.source = number
            counter.out = counter.out + (if (whole) 1 else step) and 0xf
            b[at + 3] = (flags and 0xf0 or counter.out).toByte()
        }
        if (starts && !startsUnit(b, payload, at + PACKET)) counter.last = NONE
        else if (starts || counter.last.isNotEmpty()) {
            if (counter.last.isEmpty()) counter.last = ByteArray(PACKET)
            b.copyInto(counter.last, 0, at, at + PACKET)
        }
        val held = maxOf(0, at + PACKET - payload)
        if (starts) counter.left = unitLength(b, payload, at + PACKET)?.let { maxOf(0, it - held) } ?: OPEN
        else if (counter.left != OPEN) counter.left = maxOf(0, counter.left - held)
    }

    /** The packet at [at] holds what [last] did, from [payload] on: only a clock in front of that may be another. */
    private fun isTwice(last: ByteArray, b: ByteArray, at: Int, payload: Int): Boolean {
        if (last.isEmpty() || payload >= at + PACKET || last[1] != b[at + 1]) return false
        for (i in payload until at + PACKET) if (last[i - at] != b[i]) return false
        return true
    }

    /** Picture or sound starts at [from], and not a table. */
    private fun startsUnit(b: ByteArray, from: Int, end: Int) = from + UNIT_HEADER <= end && b.at(from) == 0 && b.at(from + 1) == 0 && b.at(from + 2) == 1

    /** What the unit that starts at [from] says it weighs; null when it doesn't (pictures needn't), or isn't one of picture or sound. */
    private fun unitLength(b: ByteArray, from: Int, end: Int): Int? {
        if (!startsUnit(b, from, end)) return null
        val length = b.at(from + 4) shl 8 or b.at(from + 5)
        return if (length == 0) null else UNIT_HEADER + length
    }

    /** Takes up the numbers of [file], joined before they were kept, where it ends. */
    fun follow(file: File) {
        FileInputStream(file).use { source ->
            val bytes = ByteArray(BUFFER_BYTES)
            var n = 0
            while (n >= 0) {
                var size = 0
                while (size < bytes.size) {
                    n = source.read(bytes, size, bytes.size - size)
                    if (n < 0) break
                    size += n
                }
                carryOn(bytes, size, startsPart = false)
            }
        }
        // The file has them as they came.
        streams.values.forEach { it.out = it.source }
    }

    /** For the record of how far the joining got; read by [of]. */
    override fun toString() = streams.entries.joinToString(" ") { (pid, c) -> "$pid:${c.source}:${c.out}:${c.left}" }

    companion object {
        private const val PACKET = TransportTail.PACKET
        private const val SYNC = 0x47.toByte()
        private const val FILLING = 0x1fff
        private const val STARTS = 0x40
        private const val HAS_EXTRA = 0x20
        private const val HAS_PAYLOAD = 0x10
        private const val UNIT_HEADER = 6

        /** It doesn't say where it ends: the next one's start does. */
        private const val OPEN = -1
        private val NONE = ByteArray(0)

        /** Whole packets. */
        const val BUFFER_BYTES = PACKET * 1024

        /** What [toString] wrote; throws when it is something else. */
        fun of(words: List<String>) = PacketNumbers(
            words.associateTo(HashMap()) { word ->
                val (pid, source, out, left) = word.split(':').map { it.toInt() }
                pid to Counter(source, out, left)
            },
        )

        private fun ByteArray.at(i: Int) = this[i].toInt() and 0xff
    }
}
