package com.tailrace.app.background

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.tailrace.app.engine.NetworkKind
import com.tailrace.app.engine.TransferHost
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A foreground service when Android allows one to start ([TransferService]); otherwise, on
 * Android 14+, a user-initiated data transfer (UIDT) job per network kind, and below 14 or when
 * the system refuses the job (e.g. the app isn't visible), a WorkManager foreground worker.
 */
@Singleton
class AndroidTransferHost @Inject constructor(@param:ApplicationContext private val context: Context) : TransferHost {

    /**
     * Android let the service be started but then refused to make it a foreground one: after a
     * reboot, or with the day's six hours of data sync used up (Android 15+). Both last until the
     * user opens the app, so until then the service isn't tried again.
     */
    @Volatile
    private var serviceRefused = false

    override fun ensureRunning(kind: NetworkKind, estimatedBytes: Long?) {
        if (!serviceRefused && startService(kind)) return
        runWithoutService(kind, estimatedBytes)
    }

    /** The hosts that need no foreground service: the job on Android 14+, else (or if it is refused) the worker. */
    fun runWithoutService(kind: NetworkKind, estimatedBytes: Long? = null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && scheduleUserInitiated(kind, estimatedBytes)) return
        enqueueWorker(kind)
    }

    /** Called by [TransferService] when it wasn't allowed to go to the foreground: [kind] goes to a job or worker. */
    fun onServiceRefused(kind: NetworkKind) {
        serviceRefused = true
        runWithoutService(kind)
    }

    /** The day's time for the service is used up: none is started again until the app is opened. */
    fun onServiceOver() {
        serviceRefused = true
    }

    /** The app is on screen: a foreground service may start again. */
    fun onAppVisible() {
        serviceRefused = false
    }

    /**
     * The foreground service, the host that a bad connection can't stop. Only possible while the
     * app is visible or the user just acted; otherwise false and the caller uses a job.
     */
    private fun startService(kind: NetworkKind): Boolean = try {
        ContextCompat.startForegroundService(context, TransferService.intent(context, kind))
        true
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException: not allowed from the background.
        false
    } catch (e: SecurityException) {
        false
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun scheduleUserInitiated(kind: NetworkKind, estimatedBytes: Long?): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        val jobId = jobId(kind)
        // Scheduling an existing job ID replaces (and stops) a running job, so leave it alone.
        if (scheduler.getPendingJob(jobId) != null) return true
        val network = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .apply { if (kind == NetworkKind.UNMETERED) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
            .build()
        val download = estimatedBytes ?: JobInfo.NETWORK_BYTES_UNKNOWN.toLong()
        val job = JobInfo.Builder(jobId, ComponentName(context, TransferJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetwork(network)
            .setEstimatedNetworkBytes(download, 0L)
            .setPersisted(true)
            .build()
        return try {
            scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
        } catch (e: IllegalArgumentException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    /**
     * Downloads wait for a charger (a battery rule). No host is kept running meanwhile, which could
     * be hours: WorkManager starts the transfer worker once the phone charges (the battery only
     * rises while it does, so this also ends a "battery low" wait), and the engine looks again and
     * asks for a host for each kind of network by itself.
     */
    override fun resumeWhenCharging() {
        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiresCharging(true)
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(CHARGING_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    fun enqueueWorker(kind: NetworkKind) {
        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setConstraints(constraintsFor(kind))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(workDataOf(TransferWorker.KEY_KIND to kind.name))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(kind), ExistingWorkPolicy.KEEP, request)
    }

    companion object {
        const val JOB_ID_ANY = 1001
        const val JOB_ID_UNMETERED = 1002
        private const val CHARGING_WORK = "transfer-when-charging"

        fun jobId(kind: NetworkKind): Int = if (kind == NetworkKind.UNMETERED) JOB_ID_UNMETERED else JOB_ID_ANY

        fun kindForJob(jobId: Int): NetworkKind = if (jobId == JOB_ID_UNMETERED) NetworkKind.UNMETERED else NetworkKind.ANY

        fun workName(kind: NetworkKind) = "transfer-${kind.name.lowercase()}"

        fun constraintsFor(kind: NetworkKind): Constraints = Constraints.Builder()
            .setRequiredNetworkType(if (kind == NetworkKind.UNMETERED) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
    }
}
