package com.tailrace.app.engine.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PackedAudioTest {
    @Test
    fun aTagIsMeasuredAndTellsWhenTheSoundStarts() {
        val tag = tagged(900_000)
        assertEquals(73, tag.size)
        assertEquals(tag.size.toLong(), PackedAudio.tagLength(tag + ByteArray(20)))
        assertEquals(900_000L, PackedAudio.startOf(tag + ByteArray(20)))
    }

    @Test
    fun aTagWithASecondHeaderIsReadAsWell() {
        val plain = tagged(900_000)
        val extra = byteArrayOf(0, 0, 0, 6, 1, 0)
        val tag = plain.copyOf(10) + extra + plain.copyOfRange(10, plain.size)
        tag[5] = 0x40
        tag[9] = (tag[9] + extra.size).toByte()
        assertEquals(900_000L, PackedAudio.startOf(tag))
    }

    @Test
    fun soundWithoutATagHasNone() {
        val adts = byteArrayOf(-1, -15, 0x50, -128, 2, 31, -4, 0, 0, 0, 0)
        assertEquals(0L, PackedAudio.tagLength(adts))
        assertNull(PackedAudio.startOf(adts))
        assertNull("cut off", PackedAudio.startOf(tagged(1).copyOf(30)))
    }

    @Test
    fun theFirstPictureOfATransportStreamIsFound() {
        // Checked against what ffprobe says of the fixture.
        assertEquals(FIRST_PICTURE, PackedAudio.firstPicture(HlsFixtures.bytes("ts/seg0.ts")))
        assertNull(PackedAudio.firstPicture(ByteArray(1_000)))
    }

    @Test
    fun soundAndPictureAreComparedAcrossTheClockStartingOver() {
        assertEquals(1_000_000L, PackedAudio.apart(sound = 990_000, picture = 900_000))
        assertEquals(-1_000_000L, PackedAudio.apart(sound = 810_000, picture = 900_000))
        assertEquals(2_000_000L, PackedAudio.apart(sound = 90_000, picture = (1L shl 33) - 90_000))
        assertNull("another clock", PackedAudio.apart(sound = 0, picture = 9_000_000))
    }

    companion object {
        const val FIRST_PICTURE = 138000L

        /** The ID3 tag a part of bare sound starts with, saying it starts at [time]. */
        fun tagged(time: Long): ByteArray {
            val content = "com.apple.streaming.transportStreamTimestamp\u0000".toByteArray() + ByteArray(8) { (time shr (56 - 8 * it)).toByte() }
            fun size(n: Int) = byteArrayOf(0, 0, (n shr 7).toByte(), (n and 0x7f).toByte())
            val frame = "PRIV".toByteArray() + size(content.size) + byteArrayOf(0, 0) + content
            return "ID3".toByteArray() + byteArrayOf(4, 0, 0) + size(frame.size) + frame
        }
    }
}
