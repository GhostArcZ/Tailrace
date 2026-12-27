package com.tailrace.app.ui.settings

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import com.tailrace.app.FakeDocuments
import com.tailrace.app.data.adblock.AdBlocker
import com.tailrace.app.data.backup.AutoBackup
import com.tailrace.app.data.backup.AutoBackupSchedule
import com.tailrace.app.data.backup.BackupFolder
import com.tailrace.app.data.backup.BackupManager
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.RoomDownloadStore
import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.data.network.ProxyTester
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.VpnState
import com.tailrace.app.engine.TimeSource
import com.tailrace.app.engine.VpnMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.OutputStream

/** An export that fails: half a backup goes, an older one picked to be replaced stays. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class BackupExportTest {
    @get:Rule val temp = TemporaryFolder()

    private val context get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var db: AppDatabase
    private lateinit var documents: FakeDocuments
    private lateinit var model: SettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        documents = FakeDocuments.start(temp.newFolder())
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val time = TimeSource { 1_000 }
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") })
        val backup = BackupManager(context, db, RoomDownloadStore(db), settings, time)
        val auto = AutoBackup(
            backup,
            object : BackupFolder {
                override fun create(folder: String, name: String): String = error("not used")
                override fun open(file: String): OutputStream = error("not used")
                override fun delete(file: String) = false
            },
            object : AutoBackupSchedule {
                override fun start() = Unit
                override fun keep() = Unit
                override fun stop() = Unit
            },
            PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "a.preferences_pb") },
            time,
        )
        val vpn = object : VpnMonitor {
            override val state = MutableStateFlow(VpnState.None)
        }
        model = SettingsViewModel(
            settings, backup, auto, AdBlocker(lookup = { _, _ -> error("not used") }, time = time),
            ProxyTester(OkHttpClient(), ProxyRouting()), vpn, context, scope,
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        Dispatchers.resetMain()
    }

    private fun export(name: String, locked: Boolean) = runBlocking {
        model.export(documents.uri(name), locked)
        withTimeout(20_000) { model.messages.first() }
    }

    private fun picked(name: String, text: String) = File(documents.dir, name).apply { writeText(text) }

    @Test
    fun `an older backup stays when the password was lost`() {
        val older = picked("old.json", "older backup")
        export("old.json", locked = true)
        assertEquals("older backup", older.readText())
    }

    @Test
    fun `an older backup stays when the file can't be opened`() {
        val older = picked("old.json", "older backup")
        documents.refusesWriting = true
        export("old.json", locked = false)
        assertEquals("older backup", older.readText())
    }

    @Test
    fun `an older backup stays when the new one can't be made`() {
        val older = picked("old.json", "older backup")
        db.close()
        export("old.json", locked = false)
        assertEquals("older backup", older.readText())
    }

    @Test
    fun `the empty file made for an export that failed goes`() {
        val made = picked("new.json", "")
        export("new.json", locked = true)
        assertFalse(made.exists())
    }

    @Test
    fun `a backup that is made replaces what was there`() {
        val older = picked("old.json", "older backup".repeat(500))
        export("old.json", locked = false)
        assertTrue(older.readText(), older.readText().trim().let { it.startsWith("{") && it.endsWith("}") })
    }
}
