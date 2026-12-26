package com.tailrace.app.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedHistoryTest {
    private val history = SpeedHistory(size = 5)

    @Test
    fun keepsTheLastOnesOldestFirst() {
        (1L..7L).forEach { history.record(it * 1_000, it) }
        assertEquals(listOf(4L, 5L, 6L, 7L, 8L), history.record(8_000, 8))
    }

    @Test
    fun aBeatALittleOffIsStillOneSecond() {
        history.record(1_000, 1)
        history.record(2_300, 2)
        assertEquals(listOf(1L, 2L, 3L), history.record(2_900, 3))
    }

    @Test
    fun aMissedBeatIsNoDip() {
        history.record(1_000, 10)
        assertEquals(listOf(10L, 20L, 20L), history.record(3_000, 20))
    }

    @Test
    fun aLongerSilenceIsNothingMoving() {
        history.record(1_000, 10)
        assertEquals(listOf(10L, 0L, 0L, 0L, 20L), history.record(5_000, 20))
        assertEquals("longer than it keeps: starts anew", listOf(30L), history.record(60_000, 30))
    }

    @Test
    fun aClockSetBackGoesOn() {
        history.record(100_000, 1)
        assertEquals(listOf(1L, 2L), history.record(5_000, 2))
        assertEquals(listOf(1L, 2L, 3L), history.record(6_000, 3))
    }
}
