package com.tailrace.app.engine.torrent

import org.junit.Assert.assertEquals
import org.junit.Test

class WebScheduleTest {
    @Test
    fun `waits double after each error, up to a cap`() {
        assertEquals(0L, WebSchedule.backoffMs(0, 60_000))
        assertEquals(2_000L, WebSchedule.backoffMs(1, 60_000))
        assertEquals(4_000L, WebSchedule.backoffMs(2, 60_000))
        assertEquals(32_000L, WebSchedule.backoffMs(5, 60_000))
        assertEquals(60_000L, WebSchedule.backoffMs(6, 60_000))
        assertEquals(6_000L, WebSchedule.backoffMs(40, 6_000))
    }

    @Test
    fun `a server that turns connections away gets fewer, and more back as requests go through`() {
        val limit = ConnectionLimit(8)
        // One refusal alone is just that connection waiting.
        limit.busy(1)
        assertEquals(8, limit.allowed)
        limit.busy(2)
        assertEquals(7, limit.allowed)
        limit.busy(3)
        assertEquals(6, limit.allowed)
        repeat(ConnectionLimit.RAMP_SUCCESSES) { limit.succeeded() }
        assertEquals(7, limit.allowed)
        repeat(ConnectionLimit.RAMP_SUCCESSES * 5) { limit.succeeded() }
        assertEquals(8, limit.allowed)
    }

    @Test
    fun `at least one connection is always allowed`() {
        val limit = ConnectionLimit(2)
        repeat(10) { limit.busy(5) }
        assertEquals(1, limit.allowed)
    }
}
