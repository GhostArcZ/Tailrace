package com.tailrace.app.background

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.WorkManager
import com.tailrace.app.engine.NetworkKind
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

    override fun schedule(id: Long, atMs: Long, kind: NetworkKind) {
        if (canScheduleExact()) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, alarmIntent(id, kind))
                return
            } catch (e: SecurityException) {
                // Permission revoked between the check and the call: the inexact one below.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, alarmIntent(id, kind))
    }

    override fun cancel(id: Long) {
        alarms.cancel(alarmIntent(id, NetworkKind.ANY))
        // In early versions a start without exact alarms was delayed work.
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
    }

    private fun alarmIntent(id: Long, kind: NetworkKind): PendingIntent {
        val intent = Intent(context, ScheduledStartReceiver::class.java)
            .setAction(ScheduledStartReceiver.ACTION_START)
            .putExtra(ScheduledStartReceiver.EXTRA_KIND, kind.name)
        return PendingIntent.getBroadcast(
            context,
            id.toInt(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun workName(id: Long) = "scheduled-$id"
}
