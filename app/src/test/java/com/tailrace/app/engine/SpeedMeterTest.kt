package com.tailrace.app.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedMeterTest {
    @Test
    fun theSpeedIsTheWindowsAverage() {
        val meter = SpeedMeter()
        meter.record(0, 0)
        meter.record(500, 500_000)
        meter.record(1_000, 1_000_000)
        assertEquals(1_000_000L, meter.bytesPerSecond())
    }

    @Test
    fun whenDataStopsTheSpeedIsZeroAtOnceNotWindingDown() {
        val meter = SpeedMeter()
        meter.record(0, 0)
        meter.record(1_000, 2_000_000)
        meter.record(2_000, 4_000_000)
        // Stopped (paused, finished, stalled): a moment later, no speed, not the window's fading average.
        meter.record(2_500, 4_000_000)
        assertEquals("still within a short pause", true, meter.bytesPerSecond() > 0)
        meter.record(3_600, 4_000_000)
        assertEquals(0L, meter.bytesPerSecond())
        // Data again: a speed again.
        meter.record(4_000, 4_400_000)
        assertEquals(true, meter.bytesPerSecond() > 0)
    }

    @Test
    fun aDownloadThatGrowsInStepsSecondsApartKeepsItsSpeedBetweenThem() {
        // A 2 KB/s limit reads 4 KB every 2 s; the engine samples every 500 ms.
        val meter = SpeedMeter()
        var total = 0L
        for (t in 0..8_000L step 500) {
            if (t > 0 && t % 2_000 == 0L) total += 4_096
            meter.record(t, total)
            if (t >= 4_000) assertEquals("at $t ms", true, meter.bytesPerSecond() > 0)
        }
        // Then nothing for a good while: stopped.
        meter.record(12_000, total)
        assertEquals(0L, meter.bytesPerSecond())
    }
}
