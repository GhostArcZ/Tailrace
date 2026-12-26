package com.tailrace.app.engine

import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.TimeWindow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class HoursTest {
    /** The virtual clock, starting at 0:30:20 in the morning. */
    private val TestScope.clock get() =
        LocalDateTime.of(2026, 6, 10, 0, 30, 20).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli().let { start -> TimeSource { start + currentTime } }

    private val night = TimeWindow(60, 6 * 60)

    @Test
    fun aWindowOpensAndClosesOnTheMinute() = runTest {
        val seen = mutableListOf<Pair<Long, TimeWindow?>>()
        backgroundScope.launch { MutableStateFlow(night).whileClosed(clock).collect { seen += currentTime / 1000 to it } }
        advanceTimeBy(7 * 3_600_000L)
        assertEquals(listOf(0L to night, 1_780L to null, 1_780L + 5 * 3_600 to night), seen)
    }

    @Test
    fun withoutAWindowItIsNeverClosed() = runTest {
        val window = MutableStateFlow<TimeWindow?>(null)
        val seen = mutableListOf<TimeWindow?>()
        backgroundScope.launch { window.whileClosed(clock).collect { seen += it } }
        runCurrent()
        window.value = night
        runCurrent()
        window.value = TimeWindow(300, 300)
        runCurrent()
        assertEquals(listOf(null, night, null), seen)
    }

    @Test
    fun theSpeedLimitIsOffOutsideItsHours() = runTest {
        val settings = MutableStateFlow(AppSettings(speedLimitOn = true, speedLimitValue = 2.0, speedLimitHours = night))
        val limit = settings.value.speedLimit
        val seen = mutableListOf<Long>()
        backgroundScope.launch { settings.withLimitOfTheHour(clock).collect { seen += it.speedLimit } }
        advanceTimeBy(7 * 3_600_000L)
        assertEquals(listOf(0L, limit, 0L), seen)
        // No hours: the limit is always on.
        settings.value = settings.value.copy(speedLimitHours = null)
        runCurrent()
        assertEquals(limit, seen.last())
    }
}
