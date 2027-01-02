package com.tailrace.app.ui.newdownload

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import java.util.UUID

/**
 * The starts that wait for an answer, by the place that asked: the Browser's stays apart from a sheet's.
 * Kept while the screen is made again (rotated, folded), or the answer would find nothing to start; one
 * for all places, since a ViewModel each would stay for as long as the app is open.
 */
class WaitingStarts : ViewModel() {
    private val actions = mutableStateMapOf<String, () -> Unit>()

    fun isWaiting(place: String): Boolean = place in actions

    fun wait(place: String, action: () -> Unit) {
        actions[place] = action
    }

    /** The start of [place], which no longer waits. */
    fun take(place: String): (() -> Unit)? = actions.remove(place)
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
    val waiting = viewModel<WaitingStarts>()
    val place = rememberSaveable { UUID.randomUUID().toString() }
    val activity = LocalActivity.current
    DisposableEffect(waiting, place) {
        // The sheet was closed with its question open: nobody will answer it.
        onDispose { if (activity?.isChangingConfigurations != true) waiting.take(place) }
    }
    var showNotificationPrompt by rememberSaveable { mutableStateOf(false) }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { waiting.take(place)?.invoke() }

    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val next = waiting.take(place)
        if (next != null) {
            val needsNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !currentPromptShown &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needsNotif) {
                waiting.wait(place, next)
                showNotificationPrompt = true
            } else {
                next()
            }
        }
    }

    // With the app stopped meanwhile there is nothing left to start: the sheet is simply there again.
    if (showNotificationPrompt && waiting.isWaiting(place)) {
        val notNow = {
            showNotificationPrompt = false
            currentOnShown()
            waiting.take(place)?.invoke()
            Unit
        }
        AlertDialog(
            // The download was asked for: Back only leaves the notifications off.
            onDismissRequest = notNow,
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
                        waiting.take(place)?.invoke()
                    }
                }) { Text(stringResource(R.string.notif_permission_allow)) }
            },
            dismissButton = {
                TextButton(onClick = notNow) { Text(stringResource(R.string.not_now)) }
            },
        )
    }

    return remember(context, waiting, place) {
        { action ->
            val needsStorage = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q && !currentFolder.startsWith("content://") &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            if (needsStorage) {
                waiting.wait(place, action)
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                val needsPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !currentPromptShown &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (needsPrompt) {
                    waiting.wait(place, action)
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
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
