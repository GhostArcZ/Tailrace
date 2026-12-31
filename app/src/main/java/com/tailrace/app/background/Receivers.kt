package com.tailrace.app.background

import android.os.Build
import kotlinx.coroutines.CancellationException
import android.util.Log
import com.tailrace.app.TailraceApp
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.engine.DownloadEngine
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.StartScheduler
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReceiverEntryPoint {
    fun engine(): DownloadEngine

    fun store(): DownloadStore

    fun scheduler(): StartScheduler

    @ApplicationScope
    fun scope(): CoroutineScope
}

private fun Context.entryPoint() = EntryPointAccessors.fromApplication(applicationContext, ReceiverEntryPoint::class.java)

/** Runs [block] off the main thread while keeping the broadcast alive. */
private fun BroadcastReceiver.runAsync(context: Context, block: suspend ReceiverEntryPoint.() -> Unit) {
    // Instrumented tests run under HiltTestApplication, which has no app component until a test
    // creates one; the "package replaced" broadcast from installing the test build lands before
    // that. In the real app this is always TailraceApp.
    if (context.applicationContext !is TailraceApp) return
    // First, as it can fail: a broadcast taken over and never finished stops the app.
    val entry = context.entryPoint()
    val pending = goAsync()
    val work = entry.scope().launch {
        try {
            entry.block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // E.g. cancelling from a notification a file that needs the user's consent to delete:
            // there's no screen to ask on here, and a crash would stop every other download.
            Log.w(TAG, "Broadcast action failed", e)
        }
    }
    entry.scope().launch {
        try {
            // The system stops an app that holds a broadcast for long. The work goes on without it.
            withTimeoutOrNull(BROADCAST_MS) { work.join() }
        } finally {
            pending.finish()
        }
    }
}

private const val TAG = "Tailrace"

/** Android allows ten seconds (less on some phones). */
private const val BROADCAST_MS = 8_000L

/** Pause / Resume / Retry from a notification. Cancel opens the app to confirm instead. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, -1)
        if (id < 0) return
        runAsync(context) {
            when (intent.action) {
                ACTION_PAUSE -> {
                    engine().pause(id)
                    // Gone at once: the download stops a moment later, and its notification with it.
                    androidx.core.app.NotificationManagerCompat.from(context).cancel(DownloadNotifications.TAG_PROGRESS, id.toInt())
                }
                ACTION_RESUME -> engine().resume(id)
                ACTION_RETRY -> {
                    engine().retry(id)
                    androidx.core.app.NotificationManagerCompat.from(context).cancel(DownloadNotifications.TAG_RESULT, id.toInt())
                }
            }
        }
    }

    companion object {
        const val ACTION_PAUSE = "com.tailrace.app.action.PAUSE"
        const val ACTION_RESUME = "com.tailrace.app.action.RESUME"
        const val ACTION_RETRY = "com.tailrace.app.action.RETRY"
        const val EXTRA_ID = "id"
    }
}

/** Exact alarm for a "Later" download. The alarm lets us start a foreground transfer. */
class ScheduledStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_START) return
        runAsync(context) {
            engine().onWake()
            // Waits for the pass: it starts what is due, and asks for the host that keeps the app running
            // (the service, or a job or worker where that may not start).
            engine().reconcileNow()
        }
    }

    companion object {
        const val ACTION_START = "com.tailrace.app.action.SCHEDULED_START"
    }
}

/**
 * Re-arms "Later" downloads when alarms were lost (reboot, app update) or became exact (the user
 * allowed "Alarms & reminders"), or the clock was set or the time zone changed, and picks up interrupted downloads.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in handled) return
        // Only the system sends this one, but before Android 12 it doesn't know it, and lets any app.
        if (intent.action == EXACT_ALARMS_CHANGED && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runAsync(context) {
            val now = System.currentTimeMillis()
            store().all().forEach { d ->
                val at = d.scheduledAt ?: return@forEach
                // One whose time has come is started by the pass below.
                if (d.status != DownloadStatus.SCHEDULED || at <= now) return@forEach
                scheduler().schedule(d.id, at)
            }
            engine().onWake()
            // Waits for the pass, which arms the alarm for the download hours.
            engine().reconcileNow()
        }
    }

    private companion object {
        const val EXACT_ALARMS_CHANGED = "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        val handled = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            EXACT_ALARMS_CHANGED,
        )
    }
}
