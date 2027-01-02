package com.tailrace.app.background

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.tailrace.app.MainActivity
import com.tailrace.app.ui.navigation.StartAction

/**
 * A Quick Settings tile: "New download" opens the app on the New download sheet, where a link
 * copied a moment ago is one tap away (its paste chip). The tile itself never reads the clipboard.
 */
class NewDownloadTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        // On the lock screen the app would open behind it, unseen: the phone is unlocked first.
        if (isLocked) unlockAndRun(::openSheet) else openSheet()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // The Intent overload is the only one below Android 14.
    private fun openSheet() {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(StartAction.NEW_DOWNLOAD.action)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
