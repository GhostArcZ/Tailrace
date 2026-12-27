package com.tailrace.app.engine.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransportTailTest {
    private val seg = HlsFixtures.bytes("ts/seg2.ts")

    private fun pid(b: ByteArray, at: Int) = (b[at + 1].toInt() and 0x1f shl 8) or (b[at + 2].toInt() and 0xff)

    @Test
    fun theLastPictureIsEndedByPacketsThatGoOnCountingWhereItsOwnStop() {
        val tail = TransportTail.of(seg, seg)!!
        assertEquals(2 * 188, tail.size)
        // ffmpeg gives the first stream, the picture, this number.
        val last = (seg.size - 188 downTo 0 step 188).first { pid(seg, it) == 0x100 }
        val number = seg[last + 3].toInt() and 0xf
        for (i in 0..1) {
            val at = i * 188
            assertEquals(0x47, tail[at].toInt())
            assertEquals(0x100, pid(tail, at))
            assertEquals("turn", number + 1 + i and 0xf, tail[at + 3].toInt() and 0xf)
            val payload = at + 5 + (tail[at + 4].toInt() and 0xff)
            assertArrayEquals("a picture's packet", byteArrayOf(0, 0, 1, 0xe0.toByte()), tail.copyOfRange(payload, payload + 4))
            assertArrayEquals("a new picture starts", byteArrayOf(0, 0, 0, 1, 9), tail.copyOfRange(payload + 9, payload + 14))
        }
    }

    @Test
    fun whatHoldsNoPictureOfAKnownKindIsLeftAlone() {
        val sound = HlsFixtures.bytes("split/audio_seg0.ts")
        assertNull("sound only", TransportTail.of(sound, sound))
        val mp4 = HlsFixtures.bytes("fmp4/seg0.m4s")
        assertNull("not a transport stream", TransportTail.of(mp4, mp4.copyOf(mp4.size / 188 * 188)))
        assertNull("cut off in the middle of a packet", TransportTail.of(seg, seg.copyOf(seg.size - 10)))
        assertNull("nothing", TransportTail.of(ByteArray(0), ByteArray(0)))
        assertNull("no tables", TransportTail.of(seg.copyOfRange(188 * 5, 188 * 6), seg))
    }

    @Test
    fun aTableThatClaimsMoreThanItHoldsIsNotReadPastItsEnd() {
        for (at in 0 until 188 * 4) {
            val broken = seg.copyOf().also { it[at] = -1 }
            // Whatever it says: no failure.
            TransportTail.of(broken, broken)
        }
    }
}
