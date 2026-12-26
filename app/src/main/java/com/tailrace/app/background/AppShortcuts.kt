package com.tailrace.app.background

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.tailrace.app.MainActivity
import com.tailrace.app.R
import com.tailrace.app.ui.navigation.StartAction

/**
 * The app's shortcuts (long-press its icon): New download and Browser. Set from code, not from a
 * shortcuts file, because that file has to name the package, which the debug build changes.
 */
object AppShortcuts {
    private const val ID_NEW_DOWNLOAD = "new_download"
    private const val ID_BROWSER = "browser"

    fun publish(context: Context) {
        val shortcuts = listOf(
            shortcut(context, ID_NEW_DOWNLOAD, R.string.shortcut_new_download, R.drawable.ic_shortcut_download, StartAction.NEW_DOWNLOAD),
            shortcut(context, ID_BROWSER, R.string.shortcut_browser, R.drawable.ic_shortcut_browser, StartAction.BROWSER),
        )
        runCatching { ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts) }
    }

    /** Tells the launcher which dynamic shortcut was opened so ranking stays accurate. */
    fun reportUsed(context: Context, action: StartAction) {
        val id = when (action) {
            StartAction.NEW_DOWNLOAD -> ID_NEW_DOWNLOAD
            StartAction.BROWSER -> ID_BROWSER
            StartAction.DOWNLOADS -> return
        }
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, id) }
    }

    private fun shortcut(context: Context, id: String, label: Int, icon: Int, action: StartAction): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(context.getString(label))
            .setIcon(IconCompat.createWithResource(context, icon))
            .setIntent(Intent(context, MainActivity::class.java).setAction(action.action))
            .build()
}
