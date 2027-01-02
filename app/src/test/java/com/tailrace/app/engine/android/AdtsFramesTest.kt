package com.tailrace.app.engine.android

import java.nio.ByteBuffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdtsFramesTest {
    /** A frame of [payload] bytes behind a header. */
    private fun frame(payload: Int): ByteArray {
        val length = payload + 7
        val header = byteArrayOf(-1, 0xF1.toByte(), 0x50, (0x80 or (length shr 11)).toByte(), (length shr 3).toByte(), (length and 7 shl 5 or 0x1f).toByte(), 0xFC.toByte())
        return header + ByteArray(payload) { 7 }
    }

    private fun surely(bytes: ByteArray) = isSurelyAdts(ByteBuffer.wrap(bytes), bytes.size)

    @Test
    fun `frames in wrappers are known by where their lengths lead`() {
        assertTrue(surely(frame(200)))
        assertTrue(surely(frame(200) + frame(180) + frame(220)))
        assertTrue("the last one cut short", surely(frame(200) + frame(180) + frame(220).copyOf(100)))
    }

    @Test
    fun `bare sound that begins like a wrapper is left alone`() {
        val bare = frame(200).copyOf(300)
        assertTrue(isAdts(ByteBuffer.wrap(bare), bare.size))
        assertFalse(surely(bare))
        assertFalse(surely(frame(200).copyOf(150)))
        assertFalse(surely(ByteArray(3) { -1 }))
    }
}
