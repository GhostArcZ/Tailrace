package com.tailrace.app.engine.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class ParameterSetsTest {
    private fun units(vararg types: Int) = types.flatMap { listOf(0, 0, 0, 1, it, 9, 9) }.map { it.toByte() }.toByteArray()

    private fun place(sample: ByteArray, hevc: Boolean = false) = ParameterSets.placeIn(sample, sample.size, hevc)

    @Test
    fun aKeyFrameWithoutItsSettingsGetsThemInFront() {
        assertEquals(0, place(units(0x65)))
        assertEquals("before the extra information", 0, place(units(0x06, 0x65)))
        assertEquals("after the mark a picture starts with", 7, place(units(0x09, 0x65)))
        assertEquals(0, place(units(19 shl 1), hevc = true))
        assertEquals(7, place(units(35 shl 1, 19 shl 1), hevc = true))
    }

    @Test
    fun oneThatHasThemIsLeftAlone() {
        assertEquals(-1, place(units(0x67, 0x68, 0x65)))
        assertEquals(-1, place(units(0x09, 0x67, 0x65)))
        assertEquals(-1, place(units(32 shl 1, 33 shl 1, 19 shl 1), hevc = true))
        assertEquals("not made of units behind start codes", -1, place(byteArrayOf(0, 0, 5, 1, 2, 3)))
    }

    @Test
    fun theSoundWaitsForThePictureToGetToTheSameRun() {
        val clock = RunClock()
        assertFalse(clock.knows(1))
        var got: RunClock.Move? = null
        val sound = thread { got = clock.moveOf(1) }
        clock.set(1, RunClock.Move(500, 600))
        sound.join(5_000)
        assertEquals(RunClock.Move(500, 600), got)
        assertTrue(clock.knows(1))
        assertFalse(clock.knows(2))
        clock.end()
        assertEquals("the picture ended before it", null, clock.moveOf(2))
    }
}
