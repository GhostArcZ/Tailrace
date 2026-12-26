package com.tailrace.app.domain

import com.tailrace.app.domain.model.TimeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class TimeWindowTest {
    private fun at(time: String, day: String = "2026-12-22", zone: String = "+01:00[Europe/Paris]") = ZonedDateTime.parse("${day}T$time$zone")

    @Test
    fun aWindowIsOpenFromItsStartUpToItsEnd() {
        val night = TimeWindow(60, 6 * 60)
        assertFalse(at("00:59:59") in night)
        assertTrue(at("01:00") in night)
        assertTrue(at("05:59:59") in night)
        assertFalse(at("06:00") in night)
    }

    @Test
    fun aWindowCanGoPastMidnight() {
        val night = TimeWindow(22 * 60, 6 * 60)
        assertTrue(at("23:30") in night)
        assertTrue(at("00:10") in night)
        assertFalse(at("06:00") in night)
        assertFalse(at("21:59") in night)
    }

    @Test
    fun startingWhenItEndsIsTheWholeDay() {
        val all = TimeWindow(300, 300)
        assertTrue(at("04:59") in all)
        assertTrue(at("05:00") in all)
        assertNull(all.nextOpening(at("12:00")))
    }

    @Test
    fun itOpensNextTodayOrTomorrow() {
        val night = TimeWindow(60, 6 * 60)
        assertEquals(at("01:00"), night.nextOpening(at("00:30")))
        assertEquals(at("01:00", day = "2026-12-23"), night.nextOpening(at("12:00")))
        assertEquals(at("01:00", day = "2026-12-23"), night.nextOpening(at("01:00")))
    }

    /** 2:30 doesn't exist on the night the clocks go forward: it opens at the time the clock then shows. */
    @Test
    fun anHourTheClocksSkipOpensAfterIt() {
        val opening = TimeWindow(150, 360).nextOpening(at("23:00", day = "2026-03-28"))!!
        assertEquals("2026-03-29T03:30+02:00[Europe/Paris]", opening.toString())
        assertTrue(opening in TimeWindow(150, 360))
    }

    /** 1:30 comes twice in New York on the night the clocks go back, half an hour of closed window before each. */
    @Test
    fun aTimeTheClockShowsTwiceOpensBothTimes() {
        val window = TimeWindow(90, 360)
        val repeated = ZonedDateTime.parse("2026-11-01T01:10-05:00[America/New_York]")
        assertFalse(repeated in window)
        assertEquals("2026-11-01T01:30-05:00[America/New_York]", window.nextOpening(repeated).toString())
        val before = ZonedDateTime.parse("2026-11-01T01:10-04:00[America/New_York]")
        assertEquals("2026-11-01T01:30-04:00[America/New_York]", window.nextOpening(before).toString())
    }

    @Test
    fun aStoredTimeThatIsNoneFallsBack() {
        assertEquals(TimeWindow(0, 1439), TimeWindow.of(0, 1439, TimeWindow.Night))
        assertEquals(TimeWindow.Night, TimeWindow.of(0, 1440, TimeWindow.Night))
        assertEquals(TimeWindow.Night, TimeWindow.of(null, 60, TimeWindow.Night))
    }
}
