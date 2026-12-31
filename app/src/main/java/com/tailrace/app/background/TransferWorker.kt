package com.tailrace.app.background

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.tailrace.app.engine.DownloadEngine
import com.tailrace.app.engine.NetworkKind
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Host below Android 14, and the fallback when a UIDT job can't be scheduled (app not visible,
 * scheduled start). Runs as a dataSync foreground worker when allowed, plain work otherwise;
 * either way progress is saved, so a stopped worker loses nothing.
 */
@HiltWorker
class TransferWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val engine: DownloadEngine,
    private val notifications: DownloadNotifications,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val kind = inputData.getString(KEY_KIND)?.let { name -> NetworkKind.entries.firstOrNull { it.name == name } }
        if (kind == null) {
            // The phone charges again: one look at what may go on now, which asks for a host for each
            // kind of network. Staying here for both, it would hold back the one that waits for Wi-Fi.
            engine.onWake()
            engine.reconcileNow()
            return Result.success()
        }
        try {
            setForeground(getForegroundInfo())
        } catch (e: IllegalStateException) {
            // Starting a foreground service from the background isn't allowed right now
            // (ForegroundServiceStartNotAllowedException). Continue as regular work.
        } catch (e: SecurityException) {
            // Fallback to regular work if the OS rejects FGS start.
        }
        engine.onWake()
        engine.runHost(kind)
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = notifications.hostNotification()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(DownloadNotifications.HOST_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(DownloadNotifications.HOST_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_KIND = "kind"
    }
}
