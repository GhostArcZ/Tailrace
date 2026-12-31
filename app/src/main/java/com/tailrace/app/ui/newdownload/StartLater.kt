package com.tailrace.app.ui.newdownload

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * "Later": the time to start at, then, where the system asks for it, the permission for an exact alarm.
 * [onConfirm] gets the time, and what to run once the start is in the app's hands: Android's page for
 * that permission, which mustn't cover a question of the app's own (see [rememberStartPermissionGate]).
 */
@Composable
internal fun StartLaterDialogs(open: Boolean, onDismiss: () -> Unit, onConfirm: (startAt: Instant, then: () -> Unit) -> Unit) {
    // Not the screen's: it may be made again before the page is opened.
    val context = LocalContext.current.applicationContext
    var exactAlarmFor by rememberSaveable { mutableStateOf<Long?>(null) }
    if (open && exactAlarmFor == null) {
        StartTimeDialog(
            onDismiss = onDismiss,
            onConfirm = { startAt ->
                if (canScheduleExactAlarms(context)) {
                    onDismiss()
                    onConfirm(startAt) {}
                } else {
                    exactAlarmFor = startAt.toEpochMilli()
                }
            },
        )
    }
    exactAlarmFor?.let { at ->
        fun start(then: () -> Unit) {
            exactAlarmFor = null
            onDismiss()
            onConfirm(Instant.ofEpochMilli(at), then)
        }
        ExactAlarmDialog(
            // Once allowed, the system tells BootReceiver, which moves it to an exact alarm.
            onAllow = { start { openExactAlarmSettings(context) } },
            onNotNow = { start {} },
            onDismiss = {
                exactAlarmFor = null
                onDismiss()
            },
        )
    }
}

@Composable
internal fun StartTimeDialog(onDismiss: () -> Unit, onConfirm: (Instant) -> Unit) {
    val now = remember { ZonedDateTime.now() }
    val pickerState = rememberTimePickerState(initialHour = (now.hour + 1) % HOURS_PER_DAY, initialMinute = 0)
    TimePickerDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pick_start_time)) },
        confirmButton = {
            TextButton(onClick = { onConfirm(nextOccurrence(pickerState.hour, pickerState.minute)) }) {
                Text(stringResource(R.string.schedule))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) {
        TimePicker(state = pickerState)
    }
}

/** The next time the clock shows hour:minute: today if still ahead, otherwise tomorrow. */
internal fun nextOccurrence(hour: Int, minute: Int, now: ZonedDateTime = ZonedDateTime.now()): Instant {
    val today = now.with(LocalTime.of(hour, minute))
    return (if (today.isAfter(now)) today else today.plusDays(1)).toInstant()
}

private const val HOURS_PER_DAY = 24
