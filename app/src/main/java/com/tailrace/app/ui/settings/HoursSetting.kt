package com.tailrace.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import com.tailrace.app.domain.model.TimeWindow
import com.tailrace.app.ui.components.timeText
import com.tailrace.app.ui.newdownload.ExactAlarmDialog
import com.tailrace.app.ui.newdownload.canScheduleExactAlarms
import com.tailrace.app.ui.newdownload.openExactAlarmSettings
import com.tailrace.app.ui.theme.Spacing
import java.time.LocalTime

/** "Only at certain hours" for downloads. Turning it on asks once for alarms, so they start on the minute. */
@Composable
internal fun DownloadHoursSetting(hours: TimeWindow?, last: TimeWindow, onHours: (TimeWindow?) -> Unit) {
    val context = LocalContext.current
    var askForAlarms by rememberSaveable { mutableStateOf(false) }
    HoursSetting(
        title = stringResource(R.string.settings_download_hours),
        body = when {
            hours == null -> stringResource(R.string.settings_download_hours_off_body)
            hours.allDay -> stringResource(R.string.settings_hours_all_day)
            else -> stringResource(R.string.settings_download_hours_on_body, timeText(hours.startTime), timeText(hours.endTime))
        },
        hours = hours,
        last = last,
        onHours = {
            if (hours == null && it != null && !canScheduleExactAlarms(context)) askForAlarms = true
            onHours(it)
        },
    )
    if (askForAlarms) {
        ExactAlarmDialog(
            onAllow = {
                askForAlarms = false
                openExactAlarmSettings(context)
            },
            onNotNow = { askForAlarms = false },
            onDismiss = { askForAlarms = false },
        )
    }
}

/** The hours the speed limit is for. */
@Composable
internal fun SpeedLimitHoursSetting(hours: TimeWindow?, last: TimeWindow, onHours: (TimeWindow?) -> Unit) = HoursSetting(
    title = stringResource(R.string.settings_limit_hours),
    body = when {
        hours == null -> stringResource(R.string.settings_limit_hours_off_body)
        hours.allDay -> stringResource(R.string.settings_hours_all_day)
        else -> stringResource(R.string.settings_limit_hours_on_body, timeText(hours.startTime), timeText(hours.endTime))
    },
    hours = hours,
    last = last,
    onHours = onHours,
)

/** A switch and, while it is on, the two ends of the window, each opening the clock. */
@Composable
private fun HoursSetting(title: String, body: String, hours: TimeWindow?, last: TimeWindow, onHours: (TimeWindow?) -> Unit) {
    val shown = hours ?: last
    var picking by rememberSaveable { mutableStateOf<HoursEnd?>(null) }
    Column {
        SwitchSetting(
            icon = R.drawable.ic_schedule,
            title = title,
            body = body,
            checked = hours != null,
            onCheckedChange = { onHours(if (it) last else null) },
        )
        AnimatedVisibility(visible = hours != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                for (end in HoursEnd.entries) {
                    OutlinedButton(onClick = { picking = end }, modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(end.label, timeText(end.of(shown))),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
    picking?.let { end ->
        TimeDialog(
            title = stringResource(end.title),
            initial = end.of(shown),
            onDismiss = { picking = null },
            onConfirm = {
                picking = null
                val minute = it.hour * 60 + it.minute
                onHours(if (end == HoursEnd.START) shown.copy(start = minute) else shown.copy(end = minute))
            },
        )
    }
}

private enum class HoursEnd(val label: Int, val title: Int) {
    START(R.string.settings_hours_from, R.string.settings_hours_pick_start),
    END(R.string.settings_hours_to, R.string.settings_hours_pick_end),
    ;

    fun of(window: TimeWindow): LocalTime = if (this == START) window.startTime else window.endTime
}

@Composable
private fun TimeDialog(title: String, initial: LocalTime, onDismiss: () -> Unit, onConfirm: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute)
    TimePickerDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        confirmButton = {
            TextButton(onClick = { onConfirm(LocalTime.of(state.hour, state.minute)) }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) {
        TimePicker(state = state)
    }
}
