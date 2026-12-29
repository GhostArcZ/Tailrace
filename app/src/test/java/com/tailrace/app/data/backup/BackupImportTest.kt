package com.tailrace.app.data.backup

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.RoomDownloadStore
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/** Importing a backup that wasn't written by this app, or not with this phone in mind. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class BackupImportTest {
    @get:Rule val temp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var backup: BackupManager

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).allowMainThreadQueries().build()
        settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") })
        backup = BackupManager(RuntimeEnvironment.getApplication(), db, RoomDownloadStore(db), settings, TimeSource { 1_000 })
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun import(
        downloads: List<BackupDownload> = emptyList(),
        bookmarks: List<BackupBookmark> = emptyList(),
        torrentVpnOnly: Boolean? = null,
    ): ImportResult = runBlocking {
        val chosen = BackupSettings(
            defaultFolder = "Download", maxSimultaneous = 3, defaultConnections = 8, wifiOnlyByDefault = false, autoVerifyByDefault = true,
            useWallpaperColors = true, themeMode = "SYSTEM", speedLimitOn = false, speedLimitValue = 0.0, speedLimitUnit = "MBYTES", speedFormat = "BYTES",
            torrentVpnOnly = torrentVpnOnly,
        )
        val file = BackupFile(exportedAt = 0, settings = chosen, downloads = downloads, bookmarks = bookmarks)
        backup.import(ByteArrayInputStream(Json { encodeDefaults = true }.encodeToString(BackupFile.serializer(), file).toByteArray()))
    }

    private fun download(url: String) = BackupDownload(url = url, fileName = "a.zip", category = "ARCHIVE", status = "PAUSED", connections = 4, createdAt = 1, folder = "Download")

    @Test
    fun `only over a VPN is turned on by an import, never off`() = runBlocking {
        settings.setTorrentVpnOnly(true)
        import(torrentVpnOnly = false)
        assertTrue(settings.settings.first().torrentVpnOnly)
        settings.setTorrentVpnOnly(false)
        import(torrentVpnOnly = null)
        assertFalse(settings.settings.first().torrentVpnOnly)
        import(torrentVpnOnly = true)
        assertTrue(settings.settings.first().torrentVpnOnly)
    }

    @Test
    fun `a download too big for a row is left out and the list still loads`() = runBlocking {
        val result = import(listOf(download("https://e.example/" + "a".repeat(3_000_000)), download("https://e.example/a.zip")))
        assertEquals(1, result.downloads)
        assertEquals(1, result.skipped)
        assertEquals(listOf("https://e.example/a.zip"), db.downloadDao().observeAll().first().map { it.url })
    }

    @Test
    fun `headers a request can't carry are dropped`() = runBlocking {
        import(listOf(download("https://e.example/a.zip").copy(browserSession = true, userAgent = "a\nb", referer = "https://e.example/page#here")))
        val row = db.downloadDao().all().single()
        assertNull(row.userAgent)
        assertEquals("https://e.example/page", row.referer)
    }

    @Test
    fun `web sources of no file are left out`() = runBlocking {
        import(listOf(download("magnet:?xt=urn:btih:x").copy(kind = "TORRENT", webSeeds = listOf(BackupWebSeed(-7, "https://e.example/", 1), BackupWebSeed(-1, "https://e.example/", 1), BackupWebSeed(0, "file:///x", 1)))))
        assertEquals(listOf(-1), db.downloadDao().observeWebSeeds().first().map { it.fileIndex })
    }

    @Test
    fun `only web pages come back as bookmarks`() = runBlocking {
        val result = import(
            bookmarks = listOf(
                BackupBookmark("javascript:alert(1)", "Script", "e.example", 1),
                BackupBookmark("file:///sdcard/x.html", "File", "e.example", 2),
                BackupBookmark("https://e.example/page", "Page", "other.example", 3),
            ),
        )
        assertEquals(1, result.bookmarks)
        val mark = db.bookmarkDao().observe().first().single()
        assertEquals("https://e.example/page", mark.url)
        assertEquals("e.example", mark.host)
    }
}
