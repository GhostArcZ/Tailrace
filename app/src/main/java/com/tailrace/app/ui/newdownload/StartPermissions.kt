package com.tailrace.app.ui.newdownload

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tailrace.app.R
import java.time.Instant
import java.util.UUID

/** The start that waits for an answer. Kept while the screen is made again (rotated, folded): the answer would find nothing to start. */
class WaitingStart : ViewModel() {
    var action by mutableStateOf<(() -> Unit)?>(null)
}

/**
 * Shared pre-start permission gate for New download, Add torrent, and Batch download sheets:
 * asks for legacy `WRITE_EXTERNAL_STORAGE` on Android 8–10 (when saving to a public path) and
 * shows the one-time `POST_NOTIFICATIONS` explanation dialog on Android 13+. The action handed to it
 * may run after the screen was made again, so it should only call what outlives it (a ViewModel).
 */
@Composable
fun rememberStartPermissionGate(
    folder: String,
    notificationPromptShown: Boolean,
    onNotificationPromptShown: () -> Unit,
): (action: () -> Unit) -> Unit {
    val context = LocalContext.current
    val currentFolder by rememberUpdatedState(folder)
    val currentPromptShown by rememberUpdatedState(notificationPromptShown)
    val currentOnShown by rememberUpdatedState(onNotificationPromptShown)
    // Its own for each place that asks: the Browser's stays apart from a sheet's.
    val waiting = viewModel<WaitingStart>(key = rememberSaveable { UUID.randomUUID().toString() })
    var showNotificationPrompt by rememberSaveable { mutableStateOf(false) }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val next = waiting.action
        waiting.action = null
        next?.invoke()
    }

    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val next = waiting.action
        waiting.action = null
        if (next != null) {
            val needsNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !currentPromptShown &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needsNotif) {
                waiting.action = next
                showNotificationPrompt = true
            } else {
                next()
            }
        }
    }

    // With the app stopped meanwhile there is nothing left to start: the sheet is simply there again.
    if (showNotificationPrompt && waiting.action != null) {
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(painterResource(R.drawable.ic_download), contentDescription = null) },
            title = { Text(stringResource(R.string.notif_permission_title)) },
            text = { Text(stringResource(R.string.notif_permission_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showNotificationPrompt = false
                    currentOnShown()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        val next = waiting.action
                        waiting.action = null
                        next?.invoke()
                    }
                }) { Text(stringResource(R.string.notif_permission_allow)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showNotificationPrompt = false
                    currentOnShown()
                    val next = waiting.action
                    waiting.action = null
                    next?.invoke()
                }) { Text(stringResource(R.string.not_now)) }
            },
        )
    }

    return remember(context, waiting) {
        { action ->
            val needsStorage = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q && !currentFolder.startsWith("content://") &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            if (needsStorage) {
                waiting.action = action
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                val needsPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !currentPromptShown &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (needsPrompt) {
                    waiting.action = action
                    showNotificationPrompt = true
                } else {
                    action()
                }
            }
        }
    }
}

fun canScheduleExactAlarms(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

fun openExactAlarmSettings(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri())
    runCatching { context.startActivity(intent) }
}

@Composable
fun ExactAlarmDialog(
    onAllow: () -> Unit,
    onNotNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_schedule), contentDescription = null) },
        title = { Text(stringResource(R.string.exact_alarm_title)) },
        text = { Text(stringResource(R.string.exact_alarm_body)) },
        confirmButton = {
            TextButton(onClick = onAllow) { Text(stringResource(R.string.exact_alarm_allow)) }
        },
        dismissButton = {
            TextButton(onClick = onNotNow) { Text(stringResource(R.string.not_now)) }
        },
    )
}
