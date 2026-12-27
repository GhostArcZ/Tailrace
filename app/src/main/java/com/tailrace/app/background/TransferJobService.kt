package com.tailrace.app.background

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import com.tailrace.app.engine.DownloadEngine
import dagger.hilt.android.AndroidEntryPoint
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
            engine.onWake()
            engine.runHost(kind)
            jobs.remove(params.jobId, job)
            // The job's own notification stays behind (it is detached): with nothing else under way, it goes.
            if (jobs.isEmpty()) controller.onHostEnded()
            jobFinished(params, false)
        }
        jobs.put(params.jobId, job)?.cancel()
        job.start()
        return true
    }

    /** The system stopped us (constraint lost, quota, thermal). Ask to be rescheduled. */
    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel()
        return true
    }

    /** The engine watches connectivity itself (NetworkMonitor); nothing to do per job. */
    override fun onNetworkChanged(params: JobParameters) = Unit

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
