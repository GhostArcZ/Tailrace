package com.tailrace.app.background

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.tailrace.app.engine.DownloadEngine
import com.tailrace.app.engine.NetworkKind
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The preferred background host: a foreground service (data sync) that lives until nothing is
 * pending. Unlike a job, it isn't stopped when the network drops, so the app keeps running through
 * a bad connection and its silent retries work; a job whose network requirement is lost is
 * stopped, then restarted only after a backoff that doubles each time, while the stopped process
 * is frozen and the notification keeps saying "Connecting".
 *
 * Android only lets an app start one while it is visible (adding or retrying a download, tapping
 * a notification). From the background, [AndroidTransferHost] falls back to a job or worker.
 */
@AndroidEntryPoint
class TransferService : Service() {
    @Inject lateinit var engine: DownloadEngine

    @Inject lateinit var notifications: DownloadNotifications

    @Inject lateinit var host: AndroidTransferHost

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val hosting = HashMap<NetworkKind, Job>()
    private val wakeGuard = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var destroyed = false
    private var inForeground = false
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(hosting) { lastStartId = startId }
        val kind = intent?.getStringExtra(EXTRA_KIND)?.let { name -> NetworkKind.entries.firstOrNull { it.name == name } }
            ?: NetworkKind.ANY
        // Within seconds of every start, or the system stops the app: Android 8 wants it also from a
        // service that is in the foreground already (for another network kind). The summary stays as it is.
        if (!enterForeground() && !inForeground) {
            // The downloads of this kind go to a job or worker instead; the service stays only
            // for a kind it already hosts.
            host.onServiceRefused(kind)
            synchronized(hosting) { if (hosting.isEmpty()) stopSelf(lastStartId) }
            return START_NOT_STICKY
        }
        holdWakeLock()
        synchronized(hosting) {
            if (hosting[kind]?.isActive != true) {
                // Lazy, so the job is stored before it can possibly finish and look itself up.
                lateinit var job: Job
                job = scope.launch(start = CoroutineStart.LAZY) {
                    engine.onWake()
                    engine.runHost(kind)
                    synchronized(hosting) {
                        if (hosting[kind] === job) hosting.remove(kind)
                        if (hosting.isEmpty()) stopSelf(lastStartId)
                    }
                }
                hosting[kind] = job
                job.start()
            }
        }
        // Stopped by the system with downloads under way (short of memory), it is started again with
        // the same intent and goes on; not after the user stops the app. One allowed no foreground
        // then hands over to a job or worker, above.
        return START_REDELIVER_INTENT
    }

    /**
     * False when Android refuses: started by the reboot broadcast, or with the day's six hours of
     * data sync used up (Android 15+), `startForeground` throws although the service itself was
     * allowed to start. Uncaught, that stops the app and every download with it.
     */
    private fun enterForeground(): Boolean = try {
        val notification = notifications.hostNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(DownloadNotifications.HOST_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(DownloadNotifications.HOST_NOTIFICATION_ID, notification)
        }
        inForeground = true
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException.
        Log.w(TAG, "The transfer service may not run in the foreground now", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "The transfer service may not run in the foreground now", e)
        false
    }

    /**
     * Keeps the CPU awake while something runs (a transfer and its waits between retries, a
     * combine, a check). Retry waits are timers, which stand still while a sleeping device's CPU
     * does; the wait before a retry would stretch to whenever something else wakes it. Let go
     * while nothing runs: a download waiting for a network, maybe for hours, is woken by the
     * network coming back, not by a timer. Re-armed every few minutes, so it can't outlive the service.
     */
    private fun holdWakeLock() {
        val lock = synchronized(wakeGuard) {
            if (destroyed || wakeLock != null) return
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tailrace:transfer").also {
                it.setReferenceCounted(false)
                wakeLock = it
            }
        }
        scope.launch {
            try {
                engine.busy.collectLatest { busy ->
                    if (!busy) {
                        synchronized(wakeGuard) { if (lock.isHeld) lock.release() }
                        return@collectLatest
                    }
                    while (true) {
                        synchronized(wakeGuard) {
                            if (destroyed) return@collectLatest
                            lock.acquire(WAKE_LOCK_MS)
                        }
                        delay(WAKE_LOCK_RENEW_MS)
                    }
                }
            } finally {
                synchronized(wakeGuard) { if (lock.isHeld) lock.release() }
            }
        }
    }

    /** Android 15 caps a data sync service at six hours a day: stop, and hand over to a job. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        // No new one may start until the user opens the app: what was hosted here goes to a job or worker.
        host.onServiceOver()
        synchronized(hosting) { hosting.keys.toList() }.forEach { host.onServiceRefused(it) }
        stopSelf()
        engine.onWake()
    }

    override fun onDestroy() {
        synchronized(wakeGuard) {
            destroyed = true
            wakeLock?.takeIf { it.isHeld }?.release()
            wakeLock = null
        }
        inForeground = false
        scope.cancel()
        engine.onWake()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Tailrace"
        private const val EXTRA_KIND = "kind"
        private const val WAKE_LOCK_MS = 15 * 60_000L
        private const val WAKE_LOCK_RENEW_MS = 10 * 60_000L

        fun intent(context: Context, kind: NetworkKind): Intent =
            Intent(context, TransferService::class.java).putExtra(EXTRA_KIND, kind.name)
    }
}
