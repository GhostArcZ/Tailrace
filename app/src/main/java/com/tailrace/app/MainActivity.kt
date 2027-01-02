package com.tailrace.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tailrace.app.background.DownloadNotifications
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.tailrace.app.background.AndroidTransferHost
import com.tailrace.app.background.AppShortcuts
import com.tailrace.app.data.settings.SettingsRepository
import androidx.compose.runtime.CompositionLocalProvider
import com.tailrace.app.ui.components.LocalSpeedFormat
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.ThemeMode
import com.tailrace.app.ui.navigation.TailraceApp
import com.tailrace.app.ui.navigation.StartAction
import com.tailrace.app.ui.theme.TailraceTheme
import com.tailrace.app.util.AppLanguage
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settingsRepository: SettingsRepository

    @Inject lateinit var transferHost: AndroidTransferHost

    private var sharedLink by mutableStateOf<String?>(null)

    /** [sharedLink] came by sharing; a link that was opened with the app always asks first. */
    private var sharedLinkMayStart by mutableStateOf(false)
    private var openDownloadId by mutableStateOf<Long?>(null)

    /** From a notification's Cancel button: ask before cancelling this download. */
    private var confirmCancelId by mutableStateOf<Long?>(null)

    /** From the Quick Settings tile, an app shortcut or the widget: what to open (see [StartAction]). */
    private var startAction by mutableStateOf<StartAction?>(null)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        // Until the settings are read: drawn before that, the screen would show the wrong theme for a moment.
        var shown = false
        splash.setKeepOnScreenCondition { !shown }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        fullyDrawnReporter.addOnReportDrawnListener { (application as? com.tailrace.app.TailraceApp)?.onFirstScreen() }
        // Not on a restore, and not when opened again from Recents: that hands back the intent that
        // first started the app, and the link it shared (or the cancel it asked about) is old news.
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents && firstTimeInThisTask(intent)) {
            sharedLink = intent.sharedText()
            sharedLinkMayStart = intent.action == Intent.ACTION_SEND
            handleDownloadIntent(intent)
            startAction = StartAction.of(intent.action)?.also { AppShortcuts.reportUsed(this, it) }
        }
        val known = settingsRepository.lastRead
        if (known != null) {
            show(known)
            shown = true
        } else {
            lifecycleScope.launch {
                show(settingsRepository.settings.first())
                shown = true
            }
        }
    }

    /** The app's screens, which begin with the settings as they were [read]. */
    private fun show(read: AppSettings) {
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(read)
            val dark = when (settings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // Keep status and navigation bar icon contrast matched to in-app Light/Dark overrides.
            DisposableEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose { }
            }
            TailraceTheme(darkTheme = dark, dynamicColor = settings.useWallpaperColors) {
              CompositionLocalProvider(LocalSpeedFormat provides settings.speedFormat) {
                TailraceApp(
                    sharedLink = sharedLink,
                    onSharedLinkConsumed = { sharedLink = null },
                    sharedLinkMayStart = sharedLinkMayStart,
                    openDownloadId = openDownloadId,
                    onOpenDownloadConsumed = { openDownloadId = null },
                    confirmCancelId = confirmCancelId,
                    onConfirmCancelConsumed = { confirmCancelId = null },
                    startAction = startAction,
                    onStartActionConsumed = { startAction = null },
                )
              }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // On screen, Android lets a foreground service start again (after a reboot, or a used-up day's allowance).
        transferHost.onAppVisible()
    }

    /**
     * Whether this task's starting intent is new to the app. A task keeps the intent it was started
     * with: after an update or a force stop (no saved state, and not from Recents), opening the app
     * from its icon brings the task back and hands that old intent over again, and a magnet link
     * or a shared link added days ago would open its sheet once more. So the last one handled is
     * kept, with its task: the same link opened again later comes in a new task, or as a new intent.
     * An app that opens this screen in its own task has it on top of its own ones, in the same task
     * each time: there it is always a new request.
     */
    private fun firstTimeInThisTask(intent: Intent): Boolean {
        if (intent.action == Intent.ACTION_MAIN && intent.data == null && intent.text() == null && intent.downloadId() == null) return true
        if (!isTaskRoot) return true
        // What it carries, not its flags: the system adds some when it brings the task back.
        // Only the extras used here are read: another app's may be of a class this one doesn't have.
        val extras = listOf(intent.text(), intent.downloadId())
        val key = listOf(taskId, intent.action, intent.dataString, intent.type, extras).joinToString("|").hashCode().toString()
        val prefs = getSharedPreferences(LAUNCH_PREFS, MODE_PRIVATE)
        if (prefs.getString(LAST_HANDLED, null) == key) return false
        prefs.edit { putString(LAST_HANDLED, key) }
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.sharedText()?.let {
            sharedLink = it
            sharedLinkMayStart = intent.action == Intent.ACTION_SEND
        }
        handleDownloadIntent(intent)
        StartAction.of(intent.action)?.let {
            AppShortcuts.reportUsed(this, it)
            startAction = it
        }
    }

    private fun handleDownloadIntent(intent: Intent) {
        val id = intent.downloadId() ?: return
        if (intent.action == ACTION_CONFIRM_CANCEL) {
            confirmCancelId = id
        } else {
            openDownloadId = id
            // How it ended is on screen now; its "Details" button doesn't take the notification away.
            NotificationManagerCompat.from(this).cancel(DownloadNotifications.TAG_RESULT, id.toInt())
        }
    }

    // Before Android 13 reading one extra reads them all, and one of a class this app doesn't have throws.
    private fun Intent.downloadId(): Long? = runCatching { getLongExtra(EXTRA_DOWNLOAD_ID, -1) }.getOrNull()?.takeIf { it >= 0 }

    private fun Intent.text(): String? = runCatching { getStringExtra(Intent.EXTRA_TEXT) }.getOrNull()

    /** The link inside shared text; the whole text if it has no link (the sheet then explains) or several. */
    private fun Intent.sharedText(): String? {
        // A magnet link tapped in another app, or a .torrent file opened with Tailrace.
        if (action == Intent.ACTION_VIEW) {
            val uri = data ?: return null
            return when (uri.scheme?.lowercase()) {
                "magnet", "content", "file", "http", "https" -> uri.toString()
                else -> null
            }
        }
        if (action != Intent.ACTION_SEND || type?.startsWith("text/plain", ignoreCase = true) != true) return null
        val text = text()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // Several links stay together, for the sheet that downloads them all.
        return Links.allLinksIn(text).singleOrNull() ?: text
    }

    companion object {
        /** Set by notifications: open this download's details. */
        const val EXTRA_DOWNLOAD_ID = "com.tailrace.app.extra.DOWNLOAD_ID"

        /** With [EXTRA_DOWNLOAD_ID]: show "Cancel this download?" for it. */
        const val ACTION_CONFIRM_CANCEL = "com.tailrace.app.action.CONFIRM_CANCEL"

        /** Opens the app on the details of download [id]. */
        fun detailsIntent(context: Context, id: Long): Intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_DOWNLOAD_ID, id)

        private const val LAUNCH_PREFS = "launch"
        private const val LAST_HANDLED = "last_handled_intent"
    }
}
