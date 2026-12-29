package com.tailrace.app.ui.browser

import com.tailrace.app.domain.model.HistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class HistoryByDayTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private val today = LocalDate.of(2026, 3, 10)

    private fun visit(name: String, at: LocalDateTime) = HistoryEntry("https://$name.example/", name, "$name.example", at.atZone(zone).toInstant())

    @Test
    fun `pages stand under the day they were visited on where the phone is`() {
        val entries = listOf(
            visit("late", today.atTime(0, 5)),
            visit("before", today.minusDays(1).atTime(23, 55)),
            visit("older", today.minusDays(9).atTime(12, 0)),
        )
        val days = historyByDay(entries, today, zone)
        assertEquals(listOf(today, today.minusDays(1), today.minusDays(9)), days.map { it.date })
        assertEquals(listOf("late", "before", "older"), days.flatMap { it.entries }.map { it.title })
    }

    @Test
    fun `a visit from the future is one of today's`() {
        val days = historyByDay(listOf(visit("ahead", today.plusDays(3).atTime(8, 0)), visit("now", today.atTime(8, 0))), today, zone)
        assertEquals(listOf(today), days.map { it.date })
        assertEquals(2, days.single().entries.size)
    }
}
