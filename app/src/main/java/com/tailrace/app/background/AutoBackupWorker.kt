package com.tailrace.app.background

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.tailrace.app.data.backup.AutoBackup
import com.tailrace.app.data.backup.AutoBackupSchedule
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** The week's automatic backup. One that can't be saved is tried again a few times, then the user is told. */
@HiltWorker
class AutoBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val autoBackup: AutoBackup,
    private val notifications: DownloadNotifications,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when {
        autoBackup.run() -> {
            notifications.cancelBackupFailed()
            Result.success()
        }
        runAttemptCount < RETRIES -> Result.retry()
        else -> {
            notifications.showBackupFailed()
            Result.failure() // This week's: the next one comes all the same.
        }
    }

    private companion object {
        const val RETRIES = 3
    }
}

class WorkAutoBackupSchedule @Inject constructor(@param:ApplicationContext private val context: Context) : AutoBackupSchedule {
    override fun start() = enqueue(ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE)

    override fun keep() = enqueue(ExistingPeriodicWorkPolicy.KEEP)

    override fun stop() {
        WorkManager.getInstance(context).cancelUniqueWork(NAME)
    }

    private fun enqueue(policy: ExistingPeriodicWorkPolicy) {
        val weekly = PeriodicWorkRequestBuilder<AutoBackupWorker>(7, TimeUnit.DAYS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, policy, weekly)
    }

    private companion object {
        const val NAME = "auto-backup"
    }
}
