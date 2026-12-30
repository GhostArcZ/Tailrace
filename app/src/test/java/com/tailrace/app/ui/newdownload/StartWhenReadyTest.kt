package com.tailrace.app.ui.newdownload

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.tailrace.app.data.network.PagePictures
import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.PickedVideos
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.ChecksumLookup
import com.tailrace.app.engine.torrent.TorrentFileFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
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

/** The copied link's button and shared links that start right away: only a file does, and only untouched. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class StartWhenReadyTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings by lazy { SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") }) }
    private var mime = "application/zip"
    private var failing = false
    private var asked = 0
    private var answer: CompletableDeferred<Unit>? = null

    private val prober = object : LinkProber {
        override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome {
            answer?.await()
            asked++
            if (failing) return ProbeOutcome.Unreachable
            return ProbeOutcome.Success(ProbeResult(url, url.substringAfterLast('/'), FileCategory.OTHER, mime, 1_000, true, null, null))
        }
    }

    // Nothing answers on this port, so no checksum is found beside the file.
    private val link = "http://127.0.0.1:1/file.zip"

    private val repository = BatchDownloadViewModelTest.RecordingRepository()

    private val viewModel by lazy {
        NewDownloadViewModel(
            prober,
            repository,
            settings,
            ChecksumLookup(OkHttpClient()),
            TorrentFileFetcher(RuntimeEnvironment.getApplication(), OkHttpClient(), ProxyRouting()),
            PickedVideos(),
            PagePictures(OkHttpClient()),
        )
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        scope.cancel()
    }

    private suspend fun effect() = withTimeoutOrNull(2_000) { viewModel.effects.first() }

    @Test
    fun aFileStartsOnceItIsChecked() = runBlocking {
        viewModel.open("1", link, startWhenReady = true)
        assertEquals(NewDownloadEffect.StartNow, effect())
        assertEquals("file.zip", viewModel.state.value.fileName)
    }

    @Test
    fun withoutBeingAskedNothingStarts() = runBlocking {
        viewModel.open("1", link)
        assertNull(effect())
    }

    @Test
    fun aWebPageIsLookedAtFirst() = runBlocking {
        mime = "text/html; charset=utf-8"
        viewModel.open("1", link, startWhenReady = true)
        assertNull(effect())
        // Said so, with the Browser offered; the page itself can still be saved.
        assertTrue(viewModel.state.value.isWebPage)
        assertTrue(viewModel.state.value.canStart)
    }

    @Test
    fun aFileIsNotTakenForAPage() = runBlocking {
        viewModel.open("1", link)
        withTimeoutOrNull(2_000) { viewModel.state.first { it.probe is ProbeState.Ready } }
        assertTrue(viewModel.state.value.canStart)
        assertFalse(viewModel.state.value.isWebPage)
    }

    @Test
    fun aChangeInTheFormLeavesItToTheButton() = runBlocking {
        answer = CompletableDeferred()
        viewModel.open("1", link, startWhenReady = true)
        viewModel.onEvent(NewDownloadEvent.WifiOnlyChanged(true))
        answer?.complete(Unit)
        assertNull(effect())
    }

    @Test
    fun aFailedCheckIsMadeAgainWhenAsked() = runBlocking {
        failing = true
        viewModel.open("1", link)
        withTimeoutOrNull(2_000) { viewModel.state.first { it.canRetry } }
        assertTrue(viewModel.state.value.canRetry)
        failing = false
        viewModel.onEvent(NewDownloadEvent.Retry)
        withTimeoutOrNull(2_000) { viewModel.state.first { it.canStart } }
        assertTrue(viewModel.state.value.canStart)
        // Shared again: checked again, from the start.
        viewModel.open("2", link)
        withTimeoutOrNull(2_000) { viewModel.state.first { it.canStart } }
        assertEquals(3, asked)
    }

    private suspend fun openReady(opening: String = "1") {
        viewModel.open(opening, link)
        withTimeoutOrNull(2_000) { viewModel.state.first { it.canStart } }
        assertTrue(viewModel.state.value.canStart)
    }

    @Test
    fun aSecondTapDoesNotAddTheDownloadAgain() = runBlocking {
        openReady()
        viewModel.onEvent(NewDownloadEvent.DownloadNow)
        assertEquals(NewDownloadEffect.Started(1), effect())
        // Before the sheet has gone.
        viewModel.onEvent(NewDownloadEvent.DownloadNow)
        assertEquals(1, repository.requests.size)
        // The next form starts with its buttons on.
        openReady("2")
    }

    @Test
    fun aDownloadThatCannotBeAddedCanBeTriedAgain() = runBlocking {
        openReady()
        repository.refuse = link
        viewModel.onEvent(NewDownloadEvent.DownloadNow)
        assertTrue(viewModel.state.value.canStart)
        repository.refuse = null
        viewModel.onEvent(NewDownloadEvent.DownloadNow)
        assertEquals(NewDownloadEffect.Started(1), effect())
    }

    @Test
    fun aFormOpenedMeanwhileIsNotToldOfTheLastDownload() = runBlocking {
        openReady()
        val adding = CompletableDeferred<Unit>().also { repository.gate = it }
        viewModel.onEvent(NewDownloadEvent.DownloadNow)
        viewModel.close()
        openReady("2")
        adding.complete(Unit)
        assertEquals(1, repository.requests.size)
        assertNull(effect())
        assertTrue(viewModel.state.value.canStart)
    }

    @Test
    fun aChecksumFoundBesideTheFileGoesWithItsLink() = runBlocking {
        val hash = "a".repeat(64)
        val server = mockwebserver3.MockWebServer()
        try {
            server.start()
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest) =
                    if (request.url.encodedPath == "/file.zip.sha256") mockwebserver3.MockResponse.Builder().body("$hash  file.zip").build() else mockwebserver3.MockResponse.Builder().code(404).build()
            }
            viewModel.open("1", server.url("/file.zip").toString())
            withTimeoutOrNull(5_000) { viewModel.state.first { it.foundChecksum != null } }
            viewModel.onEvent(NewDownloadEvent.UseFoundChecksum)
            assertEquals(hash, viewModel.state.value.expectedHash)
            viewModel.onEvent(NewDownloadEvent.LinkChanged(link))
            assertEquals("", viewModel.state.value.expectedHash)
            // One the user typed is theirs.
            viewModel.onEvent(NewDownloadEvent.HashChanged(hash))
            viewModel.onEvent(NewDownloadEvent.LinkChanged("$link?again"))
            assertEquals(hash, viewModel.state.value.expectedHash)
        } finally {
            server.close()
        }
    }
}
