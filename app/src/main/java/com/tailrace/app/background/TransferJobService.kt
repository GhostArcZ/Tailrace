package com.tailrace.app.background

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import android.util.Log
import com.tailrace.app.engine.DownloadEngine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * Android 14+ host: a user-initiated data transfer job. It shows the summary notification and
 * stays alive until no download of its network kind is pending. The engine does the work.
 */
@AndroidEntryPoint
class TransferJobService : JobService() {
    @Inject lateinit var engine: DownloadEngine

    @Inject lateinit var notifications: DownloadNotifications

    @Inject lateinit var controller: NotificationController

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<Int, Job>()

    // Only scheduled as a user-initiated job on Android 14+ (AndroidTransferHost).
    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setNotification(
                params,
                DownloadNotifications.HOST_NOTIFICATION_ID,
                notifications.hostNotification(),
                JOB_END_NOTIFICATION_POLICY_DETACH,
            )
        }
        val kind = AndroidTransferHost.kindForJob(params.jobId)
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            var again = false
            try {
                engine.onWake()
                engine.runHost(kind)
            } catch (e: CancellationException) {
                // The system stopped the job, or another of its kind took over.
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "The transfer job failed", e)
                again = true
            }
            ended(params.jobId, job)
            jobFinished(params, again)
        }
        jobs.put(params.jobId, job)?.cancel()
        job.start()
        return true
    }

    /** The system stopped us (constraint lost, quota, thermal). Ask to be rescheduled. */
    override fun onStopJob(params: JobParameters): Boolean {
        jobs[params.jobId]?.let { job ->
            ended(params.jobId, job)
            job.cancel()
        }
        return true
    }

    /** The job's own notification stays behind (it is detached): with nothing else under way, it goes. */
    private fun ended(jobId: Int, job: Job) {
        jobs.remove(jobId, job)
        if (jobs.isEmpty()) controller.onHostEnded()
    }

    /** The engine watches connectivity itself (NetworkMonitor); nothing to do per job. */
    override fun onNetworkChanged(params: JobParameters) = Unit

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "Tailrace"
    }
}
