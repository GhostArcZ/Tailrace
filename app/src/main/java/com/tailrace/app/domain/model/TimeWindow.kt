package com.tailrace.app.domain.model

import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Hours of the day, from [start] up to (not including) [end], in minutes after midnight. One that
 * ends before it starts goes past midnight (22:00 to 6:00); one that starts when it ends is the
 * whole day.
 */
data class TimeWindow(val start: Int, val end: Int) {
    val allDay: Boolean get() = start == end

    val startTime: LocalTime get() = LocalTime.of(start / MINUTES_PER_HOUR, start % MINUTES_PER_HOUR)
    val endTime: LocalTime get() = LocalTime.of(end / MINUTES_PER_HOUR, end % MINUTES_PER_HOUR)

    operator fun contains(at: ZonedDateTime): Boolean {
        val minute = at.hour * MINUTES_PER_HOUR + at.minute
        return when {
            allDay -> true
            start < end -> minute in start until end
            else -> minute >= start || minute < end
        }
    }

    /** When the window opens next, after [now]; null for the whole day, which is always open. */
    fun nextOpening(now: ZonedDateTime): ZonedDateTime? {
        if (allDay) return null
        // Two days on at most: an hour the clocks skip in spring moves the opening past the gap, never a day.
        // In autumn the clock can show the same time twice, and the window opens at either.
        return (0L..2L).map { now.toLocalDate().plusDays(it).atTime(startTime).atZone(now.zone) }
            .flatMap { listOf(it.withEarlierOffsetAtOverlap(), it.withLaterOffsetAtOverlap()) }
            .first { it.isAfter(now) }
    }

    companion object {
        private const val MINUTES_PER_HOUR = 60
        const val MINUTES_PER_DAY = 24 * MINUTES_PER_HOUR

        /** What the settings start at: the night for downloading, the day for the speed limit. */
        val Night = TimeWindow(1 * MINUTES_PER_HOUR, 6 * MINUTES_PER_HOUR)
        val Day = TimeWindow(8 * MINUTES_PER_HOUR, 23 * MINUTES_PER_HOUR)

        /** A stored window; [fallback] for a time that isn't one. */
        fun of(start: Int?, end: Int?, fallback: TimeWindow): TimeWindow =
            if (start in 0 until MINUTES_PER_DAY && end in 0 until MINUTES_PER_DAY) TimeWindow(start!!, end!!) else fallback

        private operator fun IntRange.contains(value: Int?): Boolean = value != null && value in first..last
    }
}
