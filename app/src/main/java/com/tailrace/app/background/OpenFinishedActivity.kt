package com.tailrace.app.background

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationManagerCompat
import com.tailrace.app.MainActivity
import com.tailrace.app.util.FileActions

/**
 * "Open" on a finished download's notification. Nothing is seen of it: it takes the notification away
 * (Android does that only for a tap on the notification itself), and opens the file, or the
 * download's details when the file is gone or no app opens its kind.
 */
class OpenFinishedActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getLongExtra(EXTRA_ID, -1)
        val location = intent.getStringExtra(EXTRA_LOCATION)
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
        NotificationManagerCompat.from(this).cancel(DownloadNotifications.TAG_RESULT, id.toInt())
        if (location == null || FileActions.openNow(this, location, name, intent.getStringExtra(EXTRA_MIME)) != FileActions.Result.DONE) {
            startActivity(MainActivity.detailsIntent(this, id))
        }
        finish()
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_LOCATION = "location"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_MIME = "mime"

        fun pendingIntent(context: Context, id: Long, location: String, name: String, mimeType: String?): PendingIntent {
            val intent = Intent(context, OpenFinishedActivity::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_LOCATION, location)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_MIME, mimeType)
            return PendingIntent.getActivity(context, id.toInt(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
