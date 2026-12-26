package com.tailrace.app.background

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
import com.tailrace.app.engine.NetworkKind
import com.tailrace.app.engine.StartScheduler
import com.tailrace.app.engine.networkKind
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReceiverEntryPoint {
    fun engine(): DownloadEngine

    fun store(): DownloadStore

    fun host(): AndroidTransferHost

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
    val pending = goAsync()
    val entry = context.entryPoint()
    entry.scope().launch {
        try {
            entry.block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // E.g. cancelling from a notification a file that needs the user's consent to delete:
            // there's no screen to ask on here, and a crash would stop every other download.
            Log.w(TAG, "Broadcast action failed", e)
        } finally {
            pending.finish()
        }
    }
}

private const val TAG = "Tailrace"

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
        val kind = intent.getStringExtra(EXTRA_KIND)?.let { n -> NetworkKind.entries.firstOrNull { it.name == n } } ?: NetworkKind.ANY
        runAsync(context) {
            engine().onWake()
            host().enqueueWorker(kind)
        }
    }

    companion object {
        const val ACTION_START = "com.tailrace.app.action.SCHEDULED_START"
        const val EXTRA_KIND = "kind"
    }
}

/**
 * Re-arms "Later" downloads when alarms were lost (reboot, app update) or became exact (the user
 * allowed "Alarms & reminders"), or the clock was set or the time zone changed, and picks up interrupted downloads.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in handled) return
        runAsync(context) {
            store().observeAll().first()
                .filter { it.status == DownloadStatus.SCHEDULED && it.scheduledAt != null }
                .forEach {
                    scheduler().cancel(it.id)
                    scheduler().schedule(it.id, it.scheduledAt ?: 0, it.networkKind)
                }
            engine().onWake()
            // Waits for the pass, which arms the alarm for the download hours.
            engine().reconcileNow()
        }
    }

    private companion object {
        val handled = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
        )
    }
}
