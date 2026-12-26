package com.tailrace.app.engine.android

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.net.toUri

/**
 * Android's "All files access" (Android 11+), asked for torrents only, and only if the user wants
 * it: with it, libtorrent writes a torrent straight into whatever folder was picked, on the phone
 * or an SD card, by its path (it can't write through Android's folder picker). Without it, a
 * picked folder outside Download and Documents gets its torrents through app storage and a copy.
 */
object AllFilesAccess {
    /** Whether Android asks for it at all (11 and later; older versions write by path anyway). */
    val applies: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun granted(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

    /** The system page where the user turns it on for this app (the list of apps, if that page is missing). */
    fun settingsIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${context.packageName}".toUri())
        return if (own.resolveActivity(context.packageManager) != null) own else Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
    }
}
