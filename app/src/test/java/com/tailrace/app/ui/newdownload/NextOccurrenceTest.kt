package com.tailrace.app.ui.newdownload

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime

class NextOccurrenceTest {
    private val now = ZonedDateTime.of(2026, 11, 9, 18, 0, 0, 0, ZoneOffset.UTC)

    @Test
    fun laterTodayStaysToday() {
        assertEquals(Instant.parse("2026-11-09T19:30:00Z"), nextOccurrence(19, 30, now))
    }

    @Test
    fun earlierOrSameTimeMovesToTomorrow() {
        assertEquals(Instant.parse("2026-11-10T09:00:00Z"), nextOccurrence(9, 0, now))
        assertEquals(Instant.parse("2026-11-10T18:00:00Z"), nextOccurrence(18, 0, now))
    }
}
