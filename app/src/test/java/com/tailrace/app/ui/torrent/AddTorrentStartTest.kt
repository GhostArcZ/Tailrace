package com.tailrace.app.ui.torrent

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.VpnState
import com.tailrace.app.engine.TempPartFiles
import com.tailrace.app.engine.VpnMonitor
import com.tailrace.app.engine.torrent.MetadataProgress
import com.tailrace.app.engine.torrent.TorrentInspector
import com.tailrace.app.engine.torrent.TorrentMeta
import com.tailrace.app.ui.newdownload.BatchDownloadViewModelTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
import java.io.File

/** Add torrent's Download button: one tap, one download, told to the sheet that asked for it. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AddTorrentStartTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repository = BatchDownloadViewModelTest.RecordingRepository()

    private val inspector = object : TorrentInspector {
        override suspend fun parse(bytes: ByteArray): TorrentMeta = error("no file here")
        override fun fetch(magnet: String): Flow<MetadataProgress> = flowOf(MetadataProgress.Searching(1))
    }
    private val vpn = object : VpnMonitor {
        override val state = MutableStateFlow(VpnState.None)
    }

    private val viewModel by lazy { viewModel(repository) }

    private fun viewModel(repository: DownloadRepository): AddTorrentViewModel {
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") })
        return AddTorrentViewModel(inspector, repository, settings, vpn, RuntimeEnvironment.getApplication(), TempPartFiles(temp.root))
    }

    private val magnet = "magnet:?xt=urn:btih:${"a".repeat(40)}&dn=Show"
    private val other = "magnet:?xt=urn:btih:${"b".repeat(40)}&dn=Other"

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        scope.cancel()
    }

    private suspend fun open(link: String) {
        viewModel.open(link)
        withTimeoutOrNull(2_000) { viewModel.state.first { it.folder.isNotEmpty() } }
        assertTrue(viewModel.state.value.canStart)
    }

    private suspend fun started() = withTimeoutOrNull(1_000) { viewModel.starts.first() }

    @Test
    fun aSecondTapDoesNotAddTheTorrentAgain() = runBlocking {
        open(magnet)
        viewModel.onEvent(AddTorrentEvent.Start())
        assertEquals(1L, started())
        viewModel.onEvent(AddTorrentEvent.Start())
        assertEquals(1, repository.requests.size)
        // The next sheet starts with its button on.
        viewModel.close()
        open(other)
    }

    @Test
    fun aSheetOpenedMeanwhileIsNotToldOfTheLastTorrent() = runBlocking {
        open(magnet)
        val adding = CompletableDeferred<Unit>().also { repository.gate = it }
        viewModel.onEvent(AddTorrentEvent.Start())
        viewModel.close()
        open(other)
        adding.complete(Unit)
        assertEquals(1, repository.requests.size)
        assertNull(started())
        assertTrue(viewModel.state.value.canStart)
    }

    @Test
    fun oneThatCouldNotBeAddedKeepsWhatWasChosenAndCanBeTriedAgain() = runBlocking {
        open(magnet)
        viewModel.onEvent(AddTorrentEvent.Sequential(true))
        repository.refuse = magnet
        viewModel.onEvent(AddTorrentEvent.Start())
        withTimeout(2_000) { viewModel.state.first { it.notAdded } }
        assertTrue(viewModel.state.value.sequential)
        assertTrue(viewModel.state.value.canStart)

        repository.refuse = null
        viewModel.onEvent(AddTorrentEvent.Start())
        assertEquals(1L, started())
        assertTrue(repository.requests.single().torrent!!.sequential)
    }

    @Test
    fun nothingStartsBeforeTheSettingsAndTheListAreRead() = runBlocking {
        val list = MutableSharedFlow<List<Download>>(replay = 1)
        val slow = object : DownloadRepository by repository {
            override val downloads: Flow<List<Download>> = list
        }
        val waiting = viewModel(slow)
        waiting.open(magnet)
        waiting.onEvent(AddTorrentEvent.Start())
        assertFalse(waiting.state.value.canStart)
        assertTrue(repository.requests.isEmpty())
        list.emit(emptyList())
        withTimeout(2_000) { waiting.state.first { it.canStart } }
        assertTrue(waiting.state.value.folder.isNotEmpty())
    }
}
