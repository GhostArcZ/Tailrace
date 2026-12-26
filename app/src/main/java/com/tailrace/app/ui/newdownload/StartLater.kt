package com.tailrace.app.ui.newdownload

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.time.Instant

/** "Later": the time to start at, then, where the system asks for it, the permission for an exact alarm. */
@Composable
internal fun StartLaterDialogs(open: Boolean, onDismiss: () -> Unit, onConfirm: (Instant) -> Unit) {
    val context = LocalContext.current
    var exactAlarmFor by rememberSaveable { mutableStateOf<Long?>(null) }
    if (open && exactAlarmFor == null) {
        StartTimeDialog(
            onDismiss = onDismiss,
            onConfirm = { startAt ->
                if (canScheduleExactAlarms(context)) {
                    onDismiss()
                    onConfirm(startAt)
                } else {
                    exactAlarmFor = startAt.toEpochMilli()
                }
            },
        )
    }
    exactAlarmFor?.let { at ->
        val start = {
            exactAlarmFor = null
            onDismiss()
            onConfirm(Instant.ofEpochMilli(at))
        }
        ExactAlarmDialog(
            onAllow = {
                start()
                // Once allowed, the system tells BootReceiver, which moves it to an exact alarm.
                openExactAlarmSettings(context)
            },
            onNotNow = start,
            onDismiss = {
                exactAlarmFor = null
                onDismiss()
            },
        )
    }
}
