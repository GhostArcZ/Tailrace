package com.tailrace.app.background

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.WorkManager
import com.tailrace.app.engine.StartScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Later" downloads. With "Alarms & reminders" allowed, an exact alarm wakes the app right on
 * time (and lets it start a foreground transfer). Otherwise an inexact one does, a little later:
 * it needs no permission and, unlike delayed work, also comes while the phone sleeps (Doze can hold
 * work back for hours, past the end of the download hours).
 */
@Singleton
class AndroidStartScheduler @Inject constructor(@param:ApplicationContext private val context: Context) : StartScheduler {
    private val alarms get() = context.getSystemService(AlarmManager::class.java)

    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    override fun schedule(id: Long, atMs: Long) {
        val alarm = alarmIntent(id, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        try {
            if (canScheduleExact()) {
                try {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, alarm)
                    return
                } catch (e: SecurityException) {
                    // Permission revoked between the check and the call: the inexact one below.
                }
            }
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, alarm)
        } catch (e: IllegalStateException) {
            // Android keeps 500 alarms for one app. The engine's own timer starts it while the app runs,
            // and the next alarm that goes off starts all that are due.
            Log.w(TAG, "No alarm left for a later start", e)
        }
    }

    override fun cancel(id: Long) {
        // Only one that is there: asking for it any other way would make it.
        alarmIntent(id, PendingIntent.FLAG_NO_CREATE)?.let {
            alarms.cancel(it)
            it.cancel()
        }
        // In early versions a start without exact alarms was delayed work.
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
    }

    private fun alarmIntent(id: Long, flag: Int): PendingIntent? {
        val intent = Intent(context, ScheduledStartReceiver::class.java).setAction(ScheduledStartReceiver.ACTION_START)
        return PendingIntent.getBroadcast(context, id.toInt(), intent, PendingIntent.FLAG_IMMUTABLE or flag)
    }

    private fun workName(id: Long) = "scheduled-$id"

    private companion object {
        const val TAG = "Tailrace"
    }
}
