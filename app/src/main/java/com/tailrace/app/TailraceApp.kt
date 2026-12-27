package com.tailrace.app

import com.tailrace.app.background.AppShortcuts
import android.app.Application
import android.content.Context
import android.os.LocaleList
import androidx.glance.appwidget.updateAll
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.tailrace.app.background.DownloadNotifications
import com.tailrace.app.background.NotificationController
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.settings.FolderGrants
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.engine.DownloadEngine
import com.tailrace.app.ui.components.KeptThumbnails
import com.tailrace.app.util.AppLanguage
import com.tailrace.app.util.launchAction
import com.tailrace.app.widget.TailraceWidget
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@HiltAndroidApp
class TailraceApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory

    @Inject lateinit var engine: DownloadEngine

    @Inject lateinit var notifications: DownloadNotifications

    @Inject lateinit var notificationController: NotificationController

    @Inject lateinit var folderGrants: FolderGrants

    @Inject lateinit var proxySync: com.tailrace.app.data.network.ProxySync

    @Inject lateinit var autoBackup: com.tailrace.app.data.backup.AutoBackup

    @Inject lateinit var database: AppDatabase

    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            // Keep WorkManager's JobScheduler IDs clear of our UIDT job IDs (1001, 1002).
            .setJobSchedulerJobIdRange(WORK_JOB_ID_MIN, WORK_JOB_ID_MAX)
            .build()

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguage.wrap(base))
        shownIn = resources.configuration.locales
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        showIn(newConfig.locales)
    }

    /** [phone]: the phone's languages. When the app's changed, what the system keeps of its texts is written again. */
    fun showIn(phone: LocaleList) {
        val locales = AppLanguage.apply(this, phone)
        if (locales == shownIn) return
        shownIn = locales
        notifications.createChannels()
        AppShortcuts.publish(this)
        appScope.launchAction("Show the widget in the new language") {
            TailraceWidget().updateAll(this@TailraceApp)
            TailraceWidget.publishPreviews(this@TailraceApp)
        }
    }

    private lateinit var shownIn: LocaleList

    override fun onCreate() {
        super.onCreate()
        AppLanguage.handOver(this)
        // Before anything connects: the proxy in Settings applies from the first request.
        proxySync.start()
        notifications.createChannels()
        folderGrants.replaceLostDefault()
        // Picks up downloads interrupted by process death or a reboot.
        engine.start()
        notificationController.start()
        appScope.launch {
            // What can wait leaves the phone to the first screen. Started without one (a job, the
            // widget), there is nothing to wait for but a moment.
            withTimeoutOrNull(FIRST_SCREEN_MS) { firstScreen.await() }
            folderGrants.prune()
            appScope.launchAction("Keep automatic backups going") { autoBackup.resume() }
            AppShortcuts.publish(this@TailraceApp)
            TailraceWidget.publishPreviews(this@TailraceApp)
            // A download's small picture goes when it does, however it was removed.
            val thumbnails = KeptThumbnails(this@TailraceApp)
            database.downloadDao().observeIds().map { it.toSet() }.distinctUntilChanged().flowOn(Dispatchers.IO).collect { ids ->
                withContext(Dispatchers.IO) { thumbnails.keepOnly(ids) }
            }
        }
    }

    private val firstScreen = CompletableDeferred<Unit>()

    /** The app's first screen shows what it is for. */
    fun onFirstScreen() {
        firstScreen.complete(Unit)
    }

    private companion object {
        const val FIRST_SCREEN_MS = 5_000L
        const val WORK_JOB_ID_MIN = 10_000
        const val WORK_JOB_ID_MAX = 20_000
    }
}
