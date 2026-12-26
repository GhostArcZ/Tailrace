package com.tailrace.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EtaSmootherTest {
    @Test
    fun aSteadyDownloadCountsDownASecondEachSecond() {
        val eta = EtaSmoother()
        var remaining = 100_000_000L
        val shown = (0 until 30).map { s ->
            eta.update(s * 1_000L, 1_000_000, remaining).also { remaining -= 1_000_000 }
        }
        assertNull("nothing in the first seconds", shown[0])
        val steady = shown.drop(5).filterNotNull()
        steady.zipWithNext().forEach { (a, b) -> assertEquals(1L, a - b) }
        assertEquals(95L, steady.first())
    }

    @Test
    fun aBurstOrALullMovesItALittleNotALot() {
        val eta = EtaSmoother()
        var remaining = 120_000_000L
        var before = 0L
        for (s in 0 until 20) {
            before = eta.update(s * 1_000L, 1_000_000, remaining) ?: before
            remaining -= 1_000_000
        }
        // One second at four times the speed: the plain estimate would fall to a quarter.
        val afterBurst = eta.update(20_000, 4_000_000, remaining - 4_000_000)!!
        assertTrue("$before -> $afterBurst", before - afterBurst in 1..12)
        // One second at a tenth of it: the plain estimate would be ten times longer.
        val afterLull = eta.update(21_000, 100_000, remaining - 4_100_000)!!
        assertTrue("$afterBurst -> $afterLull", afterLull - afterBurst in -4..6)
    }

    @Test
    fun nothingIsShownWhileNothingArrives() {
        val eta = EtaSmoother()
        repeat(5) { eta.update(it * 1_000L, 1_000_000, 50_000_000) }
        assertNull(eta.update(5_000, 0, 50_000_000))
        // When data comes again it goes on from where it counted down to, not from scratch.
        val back = eta.update(6_000, 1_000_000, 49_000_000)!!
        assertTrue("$back", back in 40..52)
    }

    @Test
    fun finishedIsZero() {
        val eta = EtaSmoother()
        repeat(4) { eta.update(it * 1_000L, 1_000_000, 3_000_000) }
        assertEquals(0L, eta.update(4_000, 1_000_000, 0))
    }
}
