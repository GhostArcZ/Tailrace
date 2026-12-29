package com.tailrace.app.engine.torrent

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.VpnState
import com.tailrace.app.engine.FakeDownloadStore
import com.tailrace.app.engine.TempPartFiles
import com.tailrace.app.engine.VpnMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** A magnet link stopped between its file list and its folder: the next start still has to choose the folder. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class TorrentFolderDecisionTest {
    @get:Rule val temp = TemporaryFolder()

    private val scope = CoroutineScope(Job())
    private val settings by lazy {
        SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "settings.preferences_pb") })
    }

    @After fun tearDown() = scope.cancel()

    /** The app opened again: another session on the same files. */
    private fun session() = TorrentSession(
        RuntimeEnvironment.getApplication(),
        settings,
        object : VpnMonitor {
            override val state = MutableStateFlow(VpnState.None)
        },
        scope,
        time = { 0 },
    )

    @Test
    fun `a folder not decided on is remembered until it is, or the download is removed`() {
        assertFalse(session().records.isFolderUndecided(7))
        session().records.setFolderUndecided(7, true)
        assertTrue(session().records.isFolderUndecided(7))
        assertFalse("another download", session().records.isFolderUndecided(8))
        session().records.setFolderUndecided(7, false)
        assertFalse(session().records.isFolderUndecided(7))

        session().records.setFolderUndecided(7, true)
        session().discard(7)
        assertFalse(session().records.isFolderUndecided(7))
    }

    @Test
    fun `the file list saved as it was stopped is enough to keep out of the user's files`() = runBlocking {
        val dir = temp.newFolder("Download")
        File(dir, "Show").mkdirs()
        File(dir, "Show/a.mkv").writeText("mine")
        val meta = TorrentMeta(
            name = "Show", infoHash = "ab".repeat(20), files = listOf(TorrentFile(0, "a.mkv", 10), TorrentFile(1, "b.mkv", 10)),
            pieceSize = 16_384, pieceCount = 1, trackers = 0, magnet = "magnet:?xt=urn:btih:" + "ab".repeat(20), bytes = ByteArray(0),
        )
        session().records.remember(7, meta)

        val own = TorrentStorage(7, FakeDownloadStore(), session(), TempPartFiles(temp.root)).startingDir(dir)
        assertEquals(File(dir, "Show (1)"), own)
        assertEquals("mine", File(dir, "Show/a.mkv").readText())
    }
}
