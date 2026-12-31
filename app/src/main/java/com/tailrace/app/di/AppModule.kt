package com.tailrace.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.background.WorkAutoBackupSchedule
import com.tailrace.app.data.backup.AutoBackupSchedule
import com.tailrace.app.data.backup.BackupFolder
import com.tailrace.app.data.backup.BackupManager
import com.tailrace.app.data.backup.BackupSource
import com.tailrace.app.data.backup.DocumentBackupFolder
import com.tailrace.app.engine.torrent.FetchedTorrentLinks
import com.tailrace.app.engine.torrent.TorrentLinks
import com.tailrace.app.background.AndroidStartScheduler
import com.tailrace.app.background.AndroidTransferHost
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.RoomDownloadStore
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.FilesRepository
import com.tailrace.app.data.repository.BrowserHistoryRepository
import com.tailrace.app.data.repository.BookmarksRepository
import com.tailrace.app.data.repository.RoomBookmarksRepository
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.RoomBrowserHistoryRepository
import com.tailrace.app.data.repository.RoomDownloadRepository
import com.tailrace.app.data.repository.RoomFilesRepository
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.EngineConfig
import com.tailrace.app.engine.android.AndroidRemuxer
import com.tailrace.app.engine.stream.StreamLoader
import com.tailrace.app.engine.stream.Remuxer
import com.tailrace.app.engine.NetworkMonitor
import com.tailrace.app.engine.PartFiles
import com.tailrace.app.engine.StartScheduler
import com.tailrace.app.engine.TimeSource
import com.tailrace.app.engine.TransferHost
import com.tailrace.app.engine.android.AndroidNetworkMonitor
import com.tailrace.app.engine.android.AndroidPowerMonitor
import com.tailrace.app.engine.android.AndroidCompletionActions
import com.tailrace.app.engine.CompletionActions
import com.tailrace.app.engine.FolderRules
import com.tailrace.app.data.settings.SettingsFolderRules
import com.tailrace.app.engine.PowerMonitor
import com.tailrace.app.engine.android.AndroidPartFiles
import com.tailrace.app.engine.android.SettingsEngineConfig
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.http.SessionCookieInterceptor
import com.tailrace.app.engine.http.SessionCookies
import com.tailrace.app.engine.android.WebViewCookies
import com.tailrace.app.data.db.MIGRATION_1_2
import com.tailrace.app.data.db.MIGRATION_2_3
import com.tailrace.app.data.db.MIGRATION_3_4
import com.tailrace.app.data.db.MIGRATION_4_5
import com.tailrace.app.data.db.MIGRATION_5_6
import com.tailrace.app.data.db.MIGRATION_6_7
import com.tailrace.app.data.db.MIGRATION_7_8
import com.tailrace.app.data.db.MIGRATION_8_9
import com.tailrace.app.data.db.MIGRATION_9_10
import com.tailrace.app.data.db.MIGRATION_10_11
import com.tailrace.app.data.db.MIGRATION_11_12
import com.tailrace.app.data.db.MIGRATION_12_13
import com.tailrace.app.data.db.RetryingRowsCallback
import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.engine.VpnMonitor
import com.tailrace.app.engine.android.AndroidVpnMonitor
import com.tailrace.app.engine.http.TimeoutDns
import com.tailrace.app.engine.torrent.TorrentInspector
import com.tailrace.app.engine.torrent.TorrentSession
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "tailrace.db")
            .addMigrations(
                MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
                MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
            )
            .addCallback(RetryingRowsCallback)
            .build()

    @Provides
    @Singleton
    @BrowserProxy
    fun provideBrowserOkHttp(client: OkHttpClient, proxy: ProxyRouting): OkHttpClient =
        proxy.route(client.newBuilder(), asBrowser = true).build()

    @Provides
    @Singleton
    fun provideStreamLoader(client: OkHttpClient): StreamLoader = StreamLoader(client)

    @Provides
    @Singleton
    @BrowserProxy
    fun provideBrowserStreamLoader(@BrowserProxy client: OkHttpClient): StreamLoader = StreamLoader(client)

    @Provides
    @Singleton
    fun provideSessionCookies(privateBrowsing: com.tailrace.app.engine.android.PrivateBrowsing): SessionCookies = WebViewCookies(privateBrowsing)

    @Provides
    @Singleton
    fun provideOkHttp(cookies: SessionCookies, proxy: ProxyRouting, kept: com.tailrace.app.engine.http.KeptPageData): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(kept.interceptor)
        // Before the proxy's: that one decides which names may be looked up at all.
        .dns(TimeoutDns())
        // Settings → Network → Proxy: asked for each new connection, so a change applies at once.
        .let { proxy.route(it) }
        .addNetworkInterceptor(SessionCookieInterceptor(cookies))
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    fun provideTimeSource(): TimeSource = object : TimeSource {
        override fun nowMs() = System.currentTimeMillis()

        override fun elapsedMs() = android.os.SystemClock.elapsedRealtime()
    }

    private const val CONNECT_TIMEOUT_S = 15L
    private const val READ_TIMEOUT_S = 30L
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds abstract fun downloadStore(impl: RoomDownloadStore): DownloadStore

    @Binds abstract fun partFiles(impl: AndroidPartFiles): PartFiles

    @Binds abstract fun networkMonitor(impl: AndroidNetworkMonitor): NetworkMonitor

    @Binds abstract fun powerMonitor(impl: AndroidPowerMonitor): PowerMonitor

    @Binds abstract fun vpnMonitor(impl: AndroidVpnMonitor): VpnMonitor

    @Binds abstract fun completionActions(impl: AndroidCompletionActions): CompletionActions

    @Binds abstract fun folderRules(impl: SettingsFolderRules): FolderRules

    @Binds abstract fun engineConfig(impl: SettingsEngineConfig): EngineConfig

    @Binds abstract fun transferHost(impl: AndroidTransferHost): TransferHost

    @Binds abstract fun startScheduler(impl: AndroidStartScheduler): StartScheduler

    @Binds abstract fun remuxer(impl: AndroidRemuxer): Remuxer
}

/** What the screens use to read and change downloads. Separate so UI tests can swap in fakes. */
@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {
    @Binds abstract fun downloadRepository(impl: RoomDownloadRepository): DownloadRepository

    @Binds abstract fun linkProber(impl: HttpProber): LinkProber

    @Binds abstract fun browserHistory(impl: RoomBrowserHistoryRepository): BrowserHistoryRepository

    @Binds abstract fun bookmarks(impl: RoomBookmarksRepository): BookmarksRepository

    @Binds abstract fun filesRepository(impl: RoomFilesRepository): FilesRepository

    @Binds abstract fun torrentInspector(impl: TorrentSession): TorrentInspector

    companion object {
        @Provides
        @Singleton
        @BrowserProxy
        fun provideBrowserLinkProber(
            @BrowserProxy client: OkHttpClient,
            @BrowserProxy loader: StreamLoader,
        ): LinkProber = HttpProber(client, loader)
    }
}

/** Backups, and the torrents behind links: the same in instrumented tests, whose fakes replace the module above. */
@Module
@InstallIn(SingletonComponent::class)
abstract class BackupModule {
    @Binds abstract fun backupSource(impl: BackupManager): BackupSource

    @Binds abstract fun backupFolder(impl: DocumentBackupFolder): BackupFolder

    @Binds abstract fun autoBackupSchedule(impl: WorkAutoBackupSchedule): AutoBackupSchedule

    @Binds abstract fun torrentLinks(impl: FetchedTorrentLinks): TorrentLinks
}

/** Settings storage. Separate so instrumented tests can give each test its own file. */
@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {
    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            // A damaged file starts over with the defaults instead of failing every read.
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        ) { context.preferencesDataStoreFile("settings") }

    @Provides
    @Singleton
    @ProxyDataStore
    fun provideProxyDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            // Not the defaults: they mean no proxy, and everything would connect directly.
            corruptionHandler = ReplaceFileCorruptionHandler { SettingsRepository.unreadableProxy() },
        ) { context.preferencesDataStoreFile("proxy") }

    @Provides
    @Singleton
    @AutoBackupDataStore
    fun provideAutoBackupDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        ) { context.preferencesDataStoreFile("auto_backup") }
}
