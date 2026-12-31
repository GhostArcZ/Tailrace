package com.tailrace.app.background

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.tailrace.app.MainActivity
import com.tailrace.app.R
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.engine.LiveStats
import com.tailrace.app.util.FileActions
import com.tailrace.app.util.Formatters
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** What the summary notification says. */
data class HostSummary(val title: String, val text: String?)

/** What a running download's notification shows: its [permille] (null: not known) and a line of [text]. */
data class DownloadProgress(val status: DownloadStatus, val name: String, val text: String, val permille: Int?)

/** Builds and posts download notifications. Posting is skipped when the user hasn't allowed it. */
@Singleton
class DownloadNotifications @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val torrents: dagger.Lazy<com.tailrace.app.engine.torrent.TorrentSession>,
) {
    private val manager = NotificationManagerCompat.from(context)

    /** How speeds read in the notifications (MB/s or Mbps); kept up to date from the settings by [NotificationController]. */
    @Volatile
    var speedFormat: SpeedFormat = SpeedFormat.BYTES

    fun createChannels() {
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_PROGRESS, context.getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW)
                    .apply { description = context.getString(R.string.channel_progress_body) },
                NotificationChannel(CHANNEL_FINISHED, context.getString(R.string.channel_finished), NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CHANNEL_PROBLEMS, context.getString(R.string.channel_problems), NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    /** Whether the user lets the app post any. */
    fun allowed(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** What the summary says; null while it isn't shown. A host that starts later shows the same. */
    @Volatile
    private var hostSummary: HostSummary? = null

    /** The background host's notification, which is also the group summary for per-download ones: as it is shown now. */
    fun hostNotification(): Notification = hostNotification(hostSummary ?: HostSummary(context.getString(R.string.notif_preparing), null))

    private fun hostNotification(summary: HostSummary): Notification =
        NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(summary.title)
            .setContentText(summary.text)
            .setContentIntent(openApp(null))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()

    /** What [showProgress] would show of [d] now. Two that are equal look the same. */
    fun progressOf(d: DownloadEntity, live: LiveStats?): DownloadProgress {
        val total = live?.totalBytes ?: d.totalBytes
        val done = maxOf(d.downloadedBytes, live?.downloadedBytes ?: 0)
        val text = when (d.status) {
            DownloadStatus.WAITING_FOR_NETWORK -> context.getString(if (d.wifiOnly) R.string.status_waiting_wifi else R.string.status_waiting_network)
            DownloadStatus.WAITING_FOR_CHARGER -> context.getString(R.string.status_waiting_charger)
            DownloadStatus.WAITING_FOR_BATTERY -> context.getString(R.string.status_waiting_battery)
            DownloadStatus.WAITING_FOR_HOURS -> context.getString(R.string.status_waiting_hours)
            DownloadStatus.WAITING_FOR_VPN -> context.getString(R.string.status_waiting_vpn)
            DownloadStatus.SEEDING -> buildList {
                add(context.getString(R.string.status_seeding))
                live?.uploadBytesPerSecond?.takeIf { it > 0 }?.let { add(context.getString(R.string.upload_speed, Formatters.speed(it, format = speedFormat))) }
            }.joinToString(" · ")
            DownloadStatus.CONNECTING -> context.getString(R.string.status_connecting)
            DownloadStatus.PROCESSING -> context.getString(R.string.status_processing)
            DownloadStatus.VERIFYING -> context.getString(R.string.notif_verifying)
            DownloadStatus.PUBLISHING -> context.getString(R.string.status_publishing)
            else -> buildList {
                add(amount(done, total))
                live?.bytesPerSecond?.takeIf { it > 0 }?.let { add(Formatters.speed(it, format = speedFormat)) }
                live?.etaSeconds?.let { add(context.getString(R.string.about_time_left, duration(it))) }
            }.joinToString(" · ")
        }
        val permille = total?.takeIf { it > 0 && !d.status.isFinishing }?.let { (done.toDouble() / it * PROGRESS_MAX).toInt().coerceIn(0, PROGRESS_MAX) }
        return DownloadProgress(d.status, d.fileName, text, permille)
    }

    fun showProgress(d: DownloadEntity, shown: DownloadProgress) {
        val waiting = d.status.isWaitingForCondition
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(shown.name)
            .setContentText(shown.text)
            .setContentIntent(openApp(d.id))
            .setOngoing(!waiting)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setGroup(GROUP)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        // An ordinary progress notification on every version. Android 16's Live
        // Updates were tried and dropped: they didn't look like this app.
        if (shown.permille != null) {
            builder.setProgress(PROGRESS_MAX, shown.permille, false)
        } else if (!waiting) {
            builder.setProgress(0, 0, true)
        }
        // The transfer is over while the file is checked and saved: no byte progress, no Pause.
        if (!d.status.isFinishing) {
            builder.addAction(0, context.getString(R.string.pause), action(NotificationActionReceiver.ACTION_PAUSE, d.id))
        }
        // Cancel throws data away, so it opens the app to ask first. Not offered once the
        // transfer is over and the file is being checked or saved.
        if (d.status.canCancel) builder.addAction(0, context.getString(R.string.action_cancel), confirmCancel(d.id))
        post(TAG_PROGRESS, d.id, builder.build())
    }

    /** A finished archive was unpacked (Settings → Extract ZIP archives). */
    fun showExtracted(d: DownloadEntity, files: Int, folder: String) {
        val notification = NotificationCompat.Builder(context, CHANNEL_FINISHED)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(context.resources.getQuantityString(R.plurals.notif_extracted, files, files))
            .setContentText(context.getString(R.string.notif_extracted_body, d.fileName, folder))
            .setContentIntent(openApp(d.id))
            .setAutoCancel(true)
            .build()
        post(TAG_EXTRACT, d.id, notification)
    }

    fun showExtractFailed(d: DownloadEntity, reason: String?) {
        val notification = NotificationCompat.Builder(context, CHANNEL_PROBLEMS)
            .setSmallIcon(R.drawable.ic_error)
            .setContentTitle(context.getString(R.string.notif_extract_failed, d.fileName))
            .setContentText(reason ?: context.getString(R.string.error_unknown))
            .setContentIntent(openApp(d.id))
            .setAutoCancel(true)
            .build()
        post(TAG_EXTRACT, d.id, notification)
    }

    fun showFinished(d: DownloadEntity) {
        cancelProgress(d.id)
        val details = openApp(d.id)
        // "Open" opens the file itself; tapping the notification shows the download. An app
        // isn't opened: Tailrace says where it came from and shows it in Files.
        // A torrent of several files: its main file (a folder can't be opened).
        val (path, name, mime) = (if (d.kind == com.tailrace.app.domain.model.DownloadKind.TORRENT) torrents.get().records.openable(d) else null)
            ?: Triple(d.finalPath, d.fileName, d.mimeType)
        val openFile = path?.takeUnless { FileActions.isApk(name, mime) }?.let { OpenFinishedActivity.pendingIntent(context, d.id, it, name, mime) }
        val notification = NotificationCompat.Builder(context, CHANNEL_FINISHED)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(context.getString(R.string.notif_finished))
            .setContentText(d.fileName)
            .setContentIntent(details)
            .setAutoCancel(true)
            .addAction(0, context.getString(R.string.action_open), openFile ?: details)
            .build()
        post(TAG_RESULT, d.id, notification)
    }

    fun showFailed(d: DownloadEntity) {
        cancelProgress(d.id)
        val notification = NotificationCompat.Builder(context, CHANNEL_PROBLEMS)
            .setSmallIcon(R.drawable.ic_error)
            .setContentTitle(context.getString(R.string.notif_failed, d.fileName))
            .setContentText(
                context.getString(errorText(d.error)).let { if (d.error in tapToRetry) context.getString(R.string.notif_tap_to_retry, it) else it },
            )
            // Collapsed, a notification shows no buttons: for a connection or server problem a tap
            // does what the text says ("tap to retry") without opening the app. Other failures
            // (an expired link, a full disk) need a look first. The details are a button away.
            .setContentIntent(
                if (d.error in tapToRetry) {
                    action(NotificationActionReceiver.ACTION_RETRY, d.id)
                } else {
                    openApp(d.id)
                },
            )
            .setAutoCancel(true)
            .addAction(0, context.getString(R.string.action_retry), action(NotificationActionReceiver.ACTION_RETRY, d.id))
            .addAction(0, context.getString(R.string.action_details), openApp(d.id))
            .build()
        post(TAG_RESULT, d.id, notification)
    }

    /** The check failed and the file is held back: say so, and offer to download it again. */
    fun showMismatch(d: DownloadEntity) {
        cancelProgress(d.id)
        val notification = NotificationCompat.Builder(context, CHANNEL_PROBLEMS)
            .setSmallIcon(R.drawable.ic_error)
            .setContentTitle(context.getString(R.string.notif_mismatch, d.fileName))
            .setContentText(context.getString(R.string.notif_mismatch_body))
            .setContentIntent(openApp(d.id))
            .setAutoCancel(true)
            .addAction(0, context.getString(R.string.redownload), action(NotificationActionReceiver.ACTION_RETRY, d.id))
            .build()
        post(TAG_RESULT, d.id, notification)
    }

    /** The summary while something downloads. */
    fun activeSummary(active: Int, bytesPerSecond: Long, etaSeconds: Long?): HostSummary {
        val text = buildList {
            if (bytesPerSecond > 0) add(Formatters.speed(bytesPerSecond, format = speedFormat))
            etaSeconds?.let { add(context.getString(R.string.about_time_left, duration(it))) }
        }.joinToString(" · ")
        return HostSummary(context.resources.getQuantityString(R.plurals.notif_downloading, active, active), text.ifEmpty { null })
    }

    /** The summary when nothing is actively downloading, only seeding or waiting on conditions. */
    fun idleSummary(seeding: Int, uploadBytesPerSecond: Long, waiting: Int): HostSummary {
        val title = when {
            seeding > 0 -> context.resources.getQuantityString(R.plurals.notif_seeding, seeding, seeding)
            waiting > 0 -> context.resources.getQuantityString(R.plurals.notif_waiting, waiting, waiting)
            else -> context.getString(R.string.notif_preparing)
        }
        val text = if (seeding > 0 && uploadBytesPerSecond > 0) {
            context.getString(R.string.upload_speed, Formatters.speed(uploadBytesPerSecond, format = speedFormat))
        } else {
            null
        }
        return HostSummary(title, text)
    }

    fun updateHost(summary: HostSummary) {
        hostSummary = summary
        post(null, HOST_NOTIFICATION_ID.toLong(), hostNotification(summary))
    }

    fun cancelHost() {
        hostSummary = null
        manager.cancel(HOST_NOTIFICATION_ID)
    }

    fun cancelProgress(id: Long) = manager.cancel(TAG_PROGRESS, id.toInt())

    /** Takes away what was said about how a download ended (failed, mismatch, finished). */
    fun cancelResult(id: Long) = manager.cancel(TAG_RESULT, id.toInt())

    /** An automatic backup couldn't be saved, also not when tried again. */
    fun showBackupFailed() {
        val notification = NotificationCompat.Builder(context, CHANNEL_PROBLEMS)
            .setSmallIcon(R.drawable.ic_error)
            .setContentTitle(context.getString(R.string.notif_backup_failed))
            .setContentText(context.getString(R.string.notif_backup_failed_body))
            .setContentIntent(openApp(null))
            .setAutoCancel(true)
            .build()
        post(TAG_BACKUP, 0, notification)
    }

    fun cancelBackupFailed() = manager.cancel(TAG_BACKUP, 0)

    /** The downloads that have a notification in the shade now, also ones an earlier run of the app put there. */
    fun shownDownloads(): Set<Long> = runCatching {
        manager.activeNotifications.filter { it.tag in downloadTags }.mapTo(HashSet()) { it.id.toLong() }
    }.getOrDefault(emptySet())

    fun cancelAll(id: Long) {
        manager.cancel(TAG_PROGRESS, id.toInt())
        manager.cancel(TAG_RESULT, id.toInt())
        manager.cancel(TAG_EXTRACT, id.toInt())
    }

    private fun post(tag: String?, id: Long, notification: Notification) {
        if (!allowed()) return
        try {
            manager.notify(tag, id.toInt(), notification)
        } catch (e: SecurityException) {
            // Taken away between the question and the call.
        }
    }

    private val DownloadStatus.isFinishing: Boolean
        get() = this == DownloadStatus.PROCESSING || this == DownloadStatus.VERIFYING || this == DownloadStatus.PUBLISHING

    private fun openApp(downloadId: Long?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        downloadId?.let { intent.putExtra(MainActivity.EXTRA_DOWNLOAD_ID, it) }
        return PendingIntent.getActivity(
            context,
            downloadId?.toInt() ?: 0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * Opens the app on "Cancel this download?". An activity intent, started straight from the
     * notification (Android 12+ blocks a receiver from doing it), with its own action so it
     * doesn't replace the "open details" intent, which differs only in extras.
     */
    private fun confirmCancel(id: Long): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_CONFIRM_CANCEL)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_DOWNLOAD_ID, id)
        return PendingIntent.getActivity(context, id.toInt(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(action: String, id: Long): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(action)
            .putExtra(NotificationActionReceiver.EXTRA_ID, id)
        return PendingIntent.getBroadcast(context, id.toInt(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun amount(done: Long, total: Long?): String =
        if (total == null) Formatters.bytes(done) else context.getString(R.string.bytes_of_total, Formatters.bytes(done), Formatters.bytes(total))

    private fun duration(seconds: Long): String = when (val d = com.tailrace.app.util.Duration.of(seconds)) {
        is com.tailrace.app.util.Duration.Seconds -> context.resources.getQuantityString(R.plurals.duration_seconds, d.value.toInt(), d.value.toInt())
        is com.tailrace.app.util.Duration.Minutes -> context.resources.getQuantityString(R.plurals.duration_minutes, d.value.toInt(), d.value.toInt())
        is com.tailrace.app.util.Duration.HoursMinutes -> context.getString(R.string.duration_hours_minutes, d.hours.toInt(), d.minutes.toInt())
    }

    private fun errorText(error: DownloadError?): Int = when (error) {
        DownloadError.CONNECTION_LOST -> R.string.error_connection_lost
        DownloadError.LINK_EXPIRED -> R.string.error_link_expired
        DownloadError.NOT_FOUND -> R.string.error_not_found
        DownloadError.SERVER_ERROR -> R.string.error_server
        DownloadError.FILE_CHANGED -> R.string.error_file_changed
        DownloadError.STORAGE_FULL -> R.string.error_storage_full
        DownloadError.SAVE_FAILED -> R.string.error_save_failed
        DownloadError.FOLDER_NOT_ALLOWED -> R.string.error_folder_not_allowed
        DownloadError.HASH_MISMATCH -> R.string.error_hash_mismatch
        DownloadError.STREAM_LIVE -> R.string.error_stream_live
        DownloadError.STREAM_PROTECTED -> R.string.error_stream_protected
        DownloadError.STREAM_UNSUPPORTED -> R.string.error_stream_unsupported
        DownloadError.TORRENT_INVALID -> R.string.error_torrent_invalid
        DownloadError.TORRENT_NO_METADATA -> R.string.error_torrent_no_metadata
        DownloadError.UNKNOWN, null -> R.string.error_unknown
    }

    companion object {
        const val HOST_NOTIFICATION_ID = 1

        /** The failures whose notification says "tap to retry": a tap on it does so. */
        private val tapToRetry = setOf(DownloadError.CONNECTION_LOST, DownloadError.SERVER_ERROR, DownloadError.UNKNOWN, null)
        private const val CHANNEL_PROGRESS = "downloads"
        private const val CHANNEL_FINISHED = "finished"
        private const val CHANNEL_PROBLEMS = "problems"
        private const val GROUP = "downloads"
        internal const val TAG_PROGRESS = "progress"
        const val TAG_RESULT = "result"
        private const val TAG_EXTRACT = "extract"
        private const val TAG_BACKUP = "backup"
        private val downloadTags = setOf(TAG_PROGRESS, TAG_RESULT, TAG_EXTRACT)
        private const val PROGRESS_MAX = 1000
    }
}
