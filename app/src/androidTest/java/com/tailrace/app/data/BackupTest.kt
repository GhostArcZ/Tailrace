package com.tailrace.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.data.backup.BackupKey
import com.tailrace.app.data.backup.BackupLockedException
import com.tailrace.app.data.backup.BackupManager
import com.tailrace.app.data.backup.WrongPasswordException
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.BookmarkEntity
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.RoomDownloadStore
import com.tailrace.app.data.db.SiteSettingsEntity
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.Organize
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.domain.model.TimeWindow
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** Export, then import into an empty app: the list, bookmarks and settings come back. */
@RunWith(AndroidJUnit4::class)
class BackupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opened = mutableListOf<AppDatabase>()

    private fun app(name: String): BackupManager {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also { opened += it }
        val file = File(context.cacheDir, "$name.preferences_pb").apply { delete() }
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { file })
        return BackupManager(context, db, RoomDownloadStore(db), settings, TimeSource { 1_000 }).also { apps[it] = Triple(db, settings, RoomDownloadStore(db)) }
    }

    private val apps = HashMap<BackupManager, Triple<AppDatabase, SettingsRepository, RoomDownloadStore>>()

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        scope.cancel()
    }

    @Test
    fun aTorrentWhoseNameIsNoFileNameIsNotAddedAgain() = runBlocking {
        val app = app("same")
        val store = apps.getValue(app).third
        store.insert(DownloadEntity(url = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567", fileName = "Show: Part 1?", category = FileCategory.VIDEO, status = DownloadStatus.COMPLETED, connections = 1, createdAt = 1, folder = "Download"))
        val bytes = ByteArrayOutputStream().also { app.export(it, null) }.toByteArray()

        val result = app.import(ByteArrayInputStream(bytes))
        assertEquals(0, result.downloads)
        assertEquals(1, store.observeAll().first().size)
    }

    @Test
    fun whatWasExportedComesBack() = runBlocking {
        val from = app("from")
        val (db, settings, store) = apps.getValue(from)
        store.insert(DownloadEntity(url = "https://e.example/a.zip", fileName = "a.zip", category = FileCategory.ARCHIVE, status = DownloadStatus.COMPLETED, totalBytes = 10, downloadedBytes = 10, connections = 4, createdAt = 1, completedAt = 2, folder = "Download", finalPath = "/sdcard/Download/a.zip"))
        store.insert(DownloadEntity(url = "https://e.example/b.iso", fileName = "b.iso", category = FileCategory.ARCHIVE, status = DownloadStatus.DOWNLOADING, totalBytes = 100, downloadedBytes = 40, connections = 8, createdAt = 3, folder = "Download", partLocation = "/x/b.iso.part"))
        store.insert(DownloadEntity(url = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567", fileName = "c.iso", category = FileCategory.ARCHIVE, status = DownloadStatus.SEEDING, totalBytes = 50, downloadedBytes = 50, connections = 1, createdAt = 4, completedAt = 5, folder = "Download", finalPath = "/sdcard/Download/c.iso"))
        db.bookmarkDao().upsert(BookmarkEntity("https://e.example/", "E", "e.example", 5, folder = "Work"))
        db.bookmarkDao().upsertSite(SiteSettingsEntity("e.example", blockPopups = true, allowAds = true))
        settings.setOrganize(Organize.BY_SITE)
        settings.setMaxSimultaneous(2)
        settings.setDownloadHours(TimeWindow.Night)
        settings.setStatsEnabled(true)
        settings.setSearchEngine(SearchEngine.BRAVE)
        settings.setVideoQuality(VideoQuality.P720)

        val bytes = ByteArrayOutputStream().also { from.export(it, null) }.toByteArray()
        val to = app("to")
        val result = to.import(ByteArrayInputStream(bytes))
        assertEquals(3, result.downloads)
        assertEquals(1, result.bookmarks)
        val (db2, settings2, store2) = apps.getValue(to)
        val rows = store2.observeAll().first().associateBy { it.fileName }
        assertEquals(DownloadStatus.COMPLETED, rows.getValue("a.zip").status)
        assertEquals("/sdcard/Download/a.zip", rows.getValue("a.zip").finalPath)
        assertEquals(DownloadStatus.COMPLETED, rows.getValue("c.iso").status)
        // Unfinished: paused, from the start, with no part of its own here.
        assertEquals(DownloadStatus.PAUSED, rows.getValue("b.iso").status)
        assertEquals(0L, rows.getValue("b.iso").downloadedBytes)
        assertEquals(null, rows.getValue("b.iso").partLocation)
        assertEquals(Organize.BY_SITE, settings2.settings.first().organize)
        assertEquals(2, settings2.settings.first().maxSimultaneous)
        assertEquals(TimeWindow.Night, settings2.settings.first().downloadHours)
        assertEquals(null, settings2.settings.first().speedLimitHours)
        assertTrue("Statistics stay on", settings2.settings.first().statsEnabled)
        assertEquals(SearchEngine.BRAVE, settings2.settings.first().searchEngine)
        assertEquals(VideoQuality.P720, settings2.settings.first().videoQuality)
        assertEquals("E", db2.bookmarkDao().observe().first().single().title)
        assertEquals("Work", db2.bookmarkDao().observe().first().single().folder)
        val site = db2.bookmarkDao().getSite("e.example")!!
        assertTrue(site.blockPopups)
        assertTrue(site.allowAds)

        // A second import adds nothing twice.
        assertEquals(3, to.import(ByteArrayInputStream(bytes)).skipped)
    }

    @Test
    fun aLockedOneComesBackWithItsPassword() = runBlocking {
        val from = app("lockedFrom")
        apps.getValue(from).second.setMaxSimultaneous(2)
        val bytes = ByteArrayOutputStream().also { from.export(it, BackupKey.of("correct horse", ByteArray(16), 1_000)) }.toByteArray()
        val to = app("lockedTo")
        val settings = apps.getValue(to).second
        assertTrue(runCatching { to.import(ByteArrayInputStream(bytes)) }.exceptionOrNull() is BackupLockedException)
        assertTrue(runCatching { to.import(ByteArrayInputStream(bytes), "wrong horse") }.exceptionOrNull() is WrongPasswordException)
        assertEquals("nothing of it was taken in", AppSettings().maxSimultaneous, settings.settings.first().maxSimultaneous)
        to.import(ByteArrayInputStream(bytes), "correct horse")
        assertEquals(2, settings.settings.first().maxSimultaneous)
    }

    @Test(expected = java.io.IOException::class)
    fun aFileThatIsNoBackupIsRefused() = runBlocking<Unit> {
        app("x").import(ByteArrayInputStream("{\"hello\": 1}".toByteArray()))
        assertTrue(false)
    }
}
