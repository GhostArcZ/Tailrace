package com.tailrace.app.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.data.db.AppDatabase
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
import com.tailrace.app.domain.model.DownloadKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Builds a database as an older version of the app left it (from the exported Room schema) and
 * opens it with the current one: nothing is lost, and the new columns have their defaults.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val name = "migration-test.db"

    @Before
    fun setUp() {
        context.deleteDatabase(name)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(name)
    }

    /** Creates the database at [version] from its schema file, and lets [fill] put rows in it. */
    private fun createOld(version: Int, fill: (SupportSQLiteDatabase) -> Unit) {
        val schema = JSONObject(assets.open("com.tailrace.app.data.db.AppDatabase/$version.json").bufferedReader().readText()).getJSONObject("database")
        val callback = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices")
                    for (j in 0 until (indices?.length() ?: 0)) {
                        db.execSQL(indices!!.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(callback).build(),
        )
        helper.writableDatabase.use(fill)
        helper.close()
    }

    private fun openMigrated(): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
            MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
        )
        .build()

    @Test
    fun version2BecomesVersion3WithPlainFileDownloads() = runBlocking {
        createOld(2) { db ->
            db.execSQL(
                "INSERT INTO downloads (url, fileName, category, status, connections, createdAt, folder, downloadedBytes, resumable, wifiOnly, " +
                    "queueOrder, autoVerify, verifyState, browserSession) " +
                    "VALUES ('https://example.com/a.zip', 'a.zip', 'ARCHIVE', 'COMPLETED', 4, 1, 'Download/Tailrace', 10, 1, 0, 1, 1, 'NONE', 0)",
            )
        }

        val db = openMigrated()
        try {
            val row = db.downloadDao().all().single()
            assertEquals("a.zip", row.fileName)
            assertEquals(DownloadKind.FILE, row.kind)
            assertNull(row.streamVideoUrl)
            assertNull(row.streamAudioUrl)
        } finally {
            db.close()
        }
    }

    @Test
    fun version1AlsoReachesVersion3() = runBlocking {
        createOld(1) { db ->
            db.execSQL(
                "INSERT INTO downloads (url, fileName, category, status, connections, createdAt, folder, downloadedBytes, resumable, wifiOnly, " +
                    "queueOrder, autoVerify, verifyState) " +
                    "VALUES ('https://example.com/b.zip', 'b.zip', 'ARCHIVE', 'PAUSED', 4, 1, 'Download/Tailrace', 10, 1, 0, 1, 1, 'NONE')",
            )
        }

        val db = openMigrated()
        try {
            val row = db.downloadDao().all().single()
            assertEquals(DownloadKind.FILE, row.kind)
            assertEquals(false, row.browserSession)
        } finally {
            db.close()
        }
    }

    @Test
    fun version3BecomesVersion4WithNoPartPlacedYet() = runBlocking {
        createOld(3) { db ->
            db.execSQL(
                "INSERT INTO downloads (url, fileName, category, status, connections, createdAt, folder, downloadedBytes, resumable, wifiOnly, " +
                    "queueOrder, autoVerify, verifyState, browserSession, kind) " +
                    "VALUES ('https://example.com/c.zip', 'c.zip', 'ARCHIVE', 'PAUSED', 4, 1, 'Download', 10, 1, 0, 1, 1, 'NONE', 0, 'FILE')",
            )
        }

        val db = openMigrated()
        try {
            val row = db.downloadDao().all().single()
            assertEquals("c.zip", row.fileName)
            assertNull(row.partLocation)
        } finally {
            db.close()
        }
    }

    @Test
    fun version4BecomesVersion5WithNoSpeedLimitOfItsOwn() = runBlocking {
        createOld(4) { db ->
            db.execSQL(
                "INSERT INTO downloads (url, fileName, category, status, connections, createdAt, folder, downloadedBytes, resumable, wifiOnly, " +
                    "queueOrder, autoVerify, verifyState, browserSession, kind, partLocation) " +
                    "VALUES ('https://example.com/d.zip', 'd.zip', 'ARCHIVE', 'PAUSED', 4, 1, 'Download', 10, 1, 0, 1, 1, 'NONE', 0, 'FILE', '/x/d.zip.part')",
            )
        }

        val db = openMigrated()
        try {
            val row = db.downloadDao().all().single()
            assertEquals("/x/d.zip.part", row.partLocation)
            assertEquals(0L, row.speedLimit)
        } finally {
            db.close()
        }
    }

    @Test
    fun version5BecomesVersion6WithNoBookmarksYet() = runBlocking {
        createOld(5) { db ->
            db.execSQL(
                "INSERT INTO history (url, title, host, lastVisitedAt) VALUES ('https://example.com/', 'Example', 'example.com', 1)",
            )
        }
        val db = openMigrated()
        try {
            assertEquals(emptyList<Any>(), db.bookmarkDao().observe().first())
            db.bookmarkDao().upsert(com.tailrace.app.data.db.BookmarkEntity("https://example.com/", "Example", "example.com", 2))
            assertEquals("Example", db.bookmarkDao().observe().first().single().title)
        } finally {
            db.close()
        }
    }

    @Test
    fun version6BecomesVersion7WithNoSubtitlesChosen() = runBlocking {
        createOld(6) { db ->
            db.execSQL(
                "INSERT INTO downloads (url, fileName, category, status, connections, createdAt, folder, downloadedBytes, resumable, wifiOnly, " +
                    "queueOrder, autoVerify, verifyState, browserSession, kind, speedLimit) " +
                    "VALUES ('https://example.com/e.zip', 'e.zip', 'ARCHIVE', 'PAUSED', 4, 1, 'Download', 10, 1, 0, 1, 1, 'NONE', 0, 'FILE', 500)",
            )
        }
        val db = openMigrated()
        try {
            val row = db.downloadDao().all().single()
            assertEquals(500L, row.speedLimit)
            assertNull(row.subtitleUrl)
            assertNull(row.subtitlePath)
        } finally {
            db.close()
        }
    }

    @Test
    fun version9BecomesVersion10WithTorrentsGoingBySettings() = runBlocking {
        createOld(9) { db ->
            db.execSQL(
                "INSERT INTO downloads (url, fileName, category, status, connections, createdAt, folder, downloadedBytes, resumable, wifiOnly, " +
                    "queueOrder, autoVerify, verifyState, browserSession, kind, speedLimit, torrentSequential, torrentFirstLast, uploadedBytes) " +
                    "VALUES ('magnet:?xt=urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10', 's', 'VIDEO', 'COMPLETED', 1, 1, 'Download', 10, 1, 0, 1, 1, 'NONE', 0, 'TORRENT', 0, 0, 0, 7)",
            )
        }
        val db = openMigrated()
        try {
            val row = db.downloadDao().all().single()
            assertEquals(7L, row.uploadedBytes)
            assertNull(row.torrentSeedGoal)
            assertEquals(0L, row.torrentUploadLimit)
        } finally {
            db.close()
        }
    }

    @Test
    fun version10BecomesVersion11WithAdsNotAllowedByDefault() = runBlocking {
        createOld(10) { db ->
            db.execSQL("INSERT INTO site_settings (host, blockPopups) VALUES ('example.com', 1)")
        }
        val db = openMigrated()
        try {
            val site = db.bookmarkDao().getSite("example.com")
            assertEquals(true, site?.blockPopups)
            assertEquals(false, site?.allowAds)
        } finally {
            db.close()
        }
    }

    @Test
    fun version11BecomesVersion12WithBookmarksInNoFolder() = runBlocking {
        createOld(11) { db ->
            db.execSQL("INSERT INTO bookmarks (url, title, host, addedAt) VALUES ('https://example.com/', 'Example', 'example.com', 2)")
        }
        val db = openMigrated()
        try {
            val dao = db.bookmarkDao()
            assertNull(dao.get("https://example.com/")?.folder)
            dao.setFolder("https://example.com/", "News")
            assertEquals("News", dao.get("https://example.com/")?.folder)
        } finally {
            db.close()
        }
    }

    @Test
    fun version12BecomesVersion13WithoutKnowingHowLongOldDownloadsRan() = runBlocking {
        createOld(12) { db ->
            db.execSQL(
                "INSERT INTO downloads (url, fileName, category, status, connections, createdAt, folder, downloadedBytes, resumable, wifiOnly, " +
                    "queueOrder, autoVerify, verifyState, browserSession, kind, speedLimit, torrentSequential, torrentFirstLast, uploadedBytes, torrentUploadLimit) " +
                    "VALUES ('https://example.com/a.zip', 'a.zip', 'ARCHIVE', 'PAUSED', 1, 1, 'Download', 10, 1, 0, 1, 1, 'NONE', 0, 'FILE', 0, 0, 0, 0, 0)",
            )
        }
        val db = openMigrated()
        try {
            assertNull(db.downloadDao().all().single().activeMs)
        } finally {
            db.close()
        }
    }
}
