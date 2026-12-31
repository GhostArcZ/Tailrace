package com.tailrace.app.engine.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransportHeadTest {
    private val seg = HlsFixtures.bytes("ts/seg0.ts")

    @Test
    fun aStreamBeginsWithItsTablesAndTheEarliestTimeOfAll() {
        val head = TransportHead.of(seg)!!
        assertEquals("two tables, a piece of sound and its end", 4 * 188, head.size)
        val packets = List(4) { head.copyOfRange(it * 188, it * 188 + 188) }
        val own = seg.indices.step(188).map { seg.copyOfRange(it, it + 188) }
        assertArrayEquals("programs", own.first { TransportTail.pidOf(it, 0) == 0 }, packets[0])
        assertArrayEquals("streams", own.first { TransportTail.pidOf(it, 0) == 0x1000 }, packets[1])
        // Its sound starts at 1.510 s, its picture at 1.533 s.
        assertEquals(135_910L, PackedAudio.firstSound(seg))
        assertEquals(138_000L, PackedAudio.firstPicture(seg))
        assertEquals("a tenth of a second before the sound", 135_910L - 9_000, PackedAudio.timeIn(packets[2], 0))
        assertNull(PackedAudio.timeIn(packets[3], 0))
        for (p in packets.drop(2)) assertEquals("the sound's", 0x101, TransportTail.pidOf(p, 0))
        // The numbers lead up to the sound's own first.
        val numbers = (packets.drop(2) + own.first { TransportTail.pidOf(it, 0) == 0x101 }).map { it[3].toInt() and 0xf }
        assertEquals(numbers[0] + 1 and 0xf, numbers[1])
        assertEquals(numbers[1] + 1 and 0xf, numbers[2])
    }

    /** Big pictures can fill all that is looked at, and the first part. */
    @Test
    fun soundThatComesLaterHasAHeadToo() {
        val own = seg.indices.step(188).map { seg.copyOfRange(it, it + 188) }
        val sound = own.first { TransportTail.pidOf(it, 0) == 0x101 }
        val silent = own.filter { TransportTail.pidOf(it, 0) != 0x101 }.reduce(ByteArray::plus)
        val head = TransportHead.of(silent)!!
        assertEquals(4 * 188, head.size)
        assertEquals("a tenth of a second before the picture", 138_000L - 9_000, PackedAudio.timeIn(head, 2 * 188))
        // Whatever the sound is numbered from, it goes on from the head, and also in the part after.
        for (parts in listOf(listOf(silent + sound), listOf(silent, sound))) for (number in 0..15) {
            val joined = HlsFixtures.numbered(listOf(head) + parts.dropLast(1) + parts.last().copyOf().also { it[it.size - 185] = (it[it.size - 185].toInt() and 0xf0 or number).toByte() })
            val numbers = joined.indices.step(188).filter { TransportTail.pidOf(joined, it) == 0x101 }.map { joined[it + 3].toInt() and 0xf }
            assertEquals(listOf(0, 1, 2), numbers)
        }
    }

    @Test
    fun whereTheSoundStartsIsReadFromTheSoundItself() {
        assertEquals("not the empty piece a file begins with", 135_910L, PackedAudio.firstSound(TransportHead.of(seg)!! + seg))
        // A tag with a time comes in a stream of its own, by a name sound can have too.
        val tag = TransportTail.packet(0x102, 0, byteArrayOf(0, 0, 1, 0xbd.toByte(), 0, 18, 0x80.toByte(), 0x80.toByte(), 5, 0x21, 0, 1, 0, 1) + "ID3tag....".encodeToByteArray())
        val tables = TransportHead.of(seg)!!.copyOf(2 * 188)
        assertEquals(135_910L, PackedAudio.firstSound(tables + tag + seg))
        assertNull("nothing says that it is sound", PackedAudio.firstSound(tag))
    }

    @Test
    fun everyTimeIsWrittenAsItIsRead() {
        for (first in listOf(9_000L, 9_001L, 123_456_789L, (1L shl 32) + 77_777, (1L shl 33) - 1)) {
            val moved = seg.copyOf().also { b -> b.indices.step(188).forEach { at -> if (PackedAudio.timeIn(b, at) != null) setTime(b, at, first) } }
            assertEquals(first - 9_000, PackedAudio.timeIn(TransportHead.of(moved)!!, 2 * 188))
        }
        val zero = seg.copyOf().also { b -> b.indices.step(188).forEach { at -> if (PackedAudio.timeIn(b, at) != null) setTime(b, at, 5) } }
        assertEquals("never before zero", 0L, PackedAudio.timeIn(TransportHead.of(zero)!!, 2 * 188))
    }

    private fun setTime(b: ByteArray, packet: Int, t: Long) {
        val at = packet + 4 + (if (b[packet + 3].toInt() and 0x20 != 0) 1 + (b[packet + 4].toInt() and 0xff) else 0) + 9
        b[at] = (0x21 or ((t shr 30).toInt() shl 1)).toByte()
        b[at + 1] = (t shr 22).toByte()
        b[at + 2] = ((t shr 15 shl 1).toInt() or 1).toByte()
        b[at + 3] = (t shr 7).toByte()
        b[at + 4] = ((t shl 1).toInt() or 1).toByte()
    }

    @Test
    fun oneStreamAloneNeedsNone() {
        for (path in listOf("split/audio_seg0.ts", "split/video_seg0.ts", "fmp4/seg0.m4s")) assertNull(path, TransportHead.of(HlsFixtures.bytes(path)))
        assertNull("nothing", TransportHead.of(ByteArray(0)))
    }

    @Test
    fun brokenPacketsAreNotReadPastTheirEnd() {
        for (at in 0 until 188 * 4) TransportHead.of(seg.copyOf().also { it[at] = -1 })
    }
}
