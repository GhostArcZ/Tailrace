package com.tailrace.app.engine

import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.TimeWindow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** The time on the phone's clock, where it is now. */
fun TimeSource.localNow(): ZonedDateTime = Instant.ofEpochMilli(nowMs()).atZone(ZoneId.systemDefault())

/**
 * The window while it is closed, and null while it is open or there is none; again each time that changes.
 *
 * The clock is looked at every minute while there is a window, rather than waiting for the hour
 * itself: a wait stands still while the phone sleeps, and knows nothing of a clock or a time zone
 * that was changed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<TimeWindow?>.whileClosed(time: TimeSource): Flow<TimeWindow?> = distinctUntilChanged()
    .transformLatest { window ->
        while (window != null && !window.allDay) {
            emit(window.takeUnless { time.localNow() in it })
            // To the next minute of the clock, which is when a window opens or closes.
            delay(MINUTE_MS - time.nowMs().mod(MINUTE_MS))
        }
        emit(null)
    }
    .distinctUntilChanged()

/** The settings, with the speed limit off outside its hours. */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<AppSettings>.withLimitOfTheHour(time: TimeSource): Flow<AppSettings> = flatMapLatest { s ->
    flowOf(s.speedLimitHours.takeIf { s.speedLimitOn }).whileClosed(time)
        .map { closed -> if (closed == null) s else s.copy(speedLimitOn = false) }
}.distinctUntilChanged()

private const val MINUTE_MS = 60_000L
