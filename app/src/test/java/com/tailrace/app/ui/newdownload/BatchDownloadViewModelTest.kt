package com.tailrace.app.ui.newdownload

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.tailrace.app.data.repository.BatchDeleteResult
import com.tailrace.app.data.repository.DeleteResult
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.NewDownloadRequest
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.LinkCheck
import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.engine.stream.StreamContainer
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQuality
import com.tailrace.app.engine.torrent.TorrentLinks
import com.tailrace.app.engine.torrent.TorrentMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BatchDownloadViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings by lazy { SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") }) }
    private val repository = RecordingRepository()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        scope.cancel()
    }

    /** Links that failed at first and are served now. */
    private val back = mutableSetOf<String>()

    /** Links served as torrent files, whatever they end in. */
    private val torrentLinks = mutableSetOf<String>()

    private val prober = object : LinkProber {
        override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome = when {
            url in torrentLinks -> ProbeOutcome.Success(ProbeResult(url, "show.torrent", FileCategory.OTHER, "application/x-bittorrent", 1_000, true, null, null))
            url in back -> ProbeOutcome.Success(ProbeResult(url, "back.zip", FileCategory.ARCHIVE, "application/zip", 1_000, true, null, null))
            url.endsWith(".zip") -> ProbeOutcome.Success(ProbeResult(url, url.substringAfterLast('/'), FileCategory.ARCHIVE, "application/zip", 1_000, true, null, null))
            url.endsWith(".bin") -> ProbeOutcome.Success(ProbeResult(url, url.substringAfterLast('/'), FileCategory.OTHER, null, null, false, null, null))
            url.endsWith(".torrent") -> ProbeOutcome.Success(ProbeResult(url, url.substringAfterLast('/'), FileCategory.OTHER, "application/x-bittorrent", 1_000, true, null, null))
            url.endsWith(".m3u8") -> ProbeOutcome.Stream(stream(url))
            else -> ProbeOutcome.HttpError(404)
        }
    }

    /** "a-1080-720.m3u8" comes in 1080p and 720p; its 720p is VP9 when the name says so. */
    private fun stream(url: String): StreamInfo {
        val name = url.substringAfterLast('/').removeSuffix(".m3u8")
        val qualities = name.split('-').drop(1).filter { it != "vp9" }.map { h ->
            StreamQuality("${h}p", "$url?q=$h", null, h.toLong() * 1000, null, h.toInt(), if ("vp9" in name && h == "720") "vp09.00.10.08" else "avc1.4d401e")
        }
        return StreamInfo(url, qualities, 60.0, StreamContainer.FRAGMENTED_MP4, audioOnly = false, fileName = "$name.mp4")
    }

    private val hash = "0123456789abcdef0123456789abcdef01234567"
    private val otherHash = "f".repeat(40)

    /** What each `.torrent` link serves; one that isn't here serves something else. */
    private val served = mutableMapOf<String, TorrentMeta>()
    private val torrents = TorrentLinks { url, _ -> served[url] }

    private fun meta(hash: String) = TorrentMeta("Show", hash, listOf(TorrentFile(0, "a.mkv", 10), TorrentFile(1, "b.mkv", 20)), 1, 1, 0, "magnet:?xt=urn:btih:$hash&dn=Show", ByteArray(0))

    @Test
    fun torrentsStartAmongTheLinks() = runTest {
        served["https://t.example/show.torrent"] = meta(hash)
        val magnet = "magnet:?xt=urn:btih:$otherHash&dn=Linux"
        val vm = openChecked("https://t.example/show.torrent", magnet, "https://a.example/1.zip", "https://t.example/page.torrent")
        assertEquals(listOf("Show", "Linux", "1.zip", "page.torrent"), vm.state.value.items.map { it.fileName })
        vm.submitAndWait()
        val (show, linux, zip, page) = repository.requests
        assertEquals("magnet:?xt=urn:btih:$hash&dn=Show", show.url)
        assertEquals(2, show.torrent?.meta?.files?.size)
        assertEquals(magnet, linux.url)
        assertEquals(otherHash, linux.torrent?.infoHash)
        assertEquals(null, linux.torrent?.meta)
        assertEquals(null, zip.torrent)
        // Named as a torrent, but the server sends something else: a file like any other.
        assertEquals(null, page.torrent)
    }

    @Test
    fun aTorrentIsNeverAddedTwice() = runTest {
        served["https://t.example/show.torrent"] = meta(hash)
        repository.existing.value = listOf(sample("magnet:?xt=urn:btih:$otherHash").copy(kind = DownloadKind.TORRENT))
        val vm = openChecked("magnet:?xt=urn:btih:$hash", "https://t.example/show.torrent", "magnet:?xt=urn:btih:$otherHash&dn=Again")
        // The file is the magnet link's torrent: one row for both.
        assertEquals(listOf(hash, otherHash), vm.state.value.items.map { (it.probe as ProbeState.Torrent).infoHash })
        val again = vm.state.value.items.last()
        assertTrue(again.torrentAlreadyAdded)
        assertFalse("can't be started", again.usable)
        assertFalse("nothing to check again", again.failed)
        assertEquals(1, vm.state.value.toStart.size)

        // Added elsewhere while the sheet was open: not again from here.
        repository.existing.value += sample("magnet:?xt=urn:btih:$hash").copy(kind = DownloadKind.TORRENT)
        vm.submit()
        inRealTime { while (vm.state.value.submitting) kotlinx.coroutines.delay(10) }
        assertEquals(emptyList<Any>(), repository.requests)
        assertTrue(vm.state.value.items.first().torrentAlreadyAdded)
    }

    @Test
    fun aTorrentWhoseLinkIsAnOldFileDownloadCanStart() = runTest {
        // Its link is among the downloads as a plain file, and the server didn't answer at first.
        val link = "https://t.example/show"
        repository.existing.value = listOf(sample(link))
        val vm = openChecked(link, "https://a.example/1.zip")
        assertTrue(vm.state.value.items.first().failed)
        torrentLinks += link
        served[link] = meta(hash)
        vm.recheckFailed()
        inRealTime { while (vm.state.value.checking > 0) kotlinx.coroutines.delay(10) }
        assertTrue(vm.state.value.items.first().usable)
    }

    @Test
    fun severalVideosAreSavedInOneQuality() = runTest {
        val links = listOf("a-1080-720-480", "b-2160-1440", "c-720-360-vp9").map { "https://v.example/$it.m3u8" }
        val vm = openChecked(*links.toTypedArray(), "https://a.example/1.zip")
        assertEquals(listOf(2160, 1440, 1080, 720, 480, 360), vm.state.value.heights)

        vm.setMaxHeight(720)
        val names = vm.state.value.items.map { it.fileName }
        assertTrue("a WebM is named as one", names[2].endsWith(".webm"))
        vm.submitAndWait()
        // The one picked; above it there is nothing lower to take but the lowest; the file has no quality.
        assertEquals(listOf(720, 1440, 720, null), repository.requests.map { it.stream?.quality?.height })
    }

    @Test
    fun videosStartInTheBestQualityUnlessOneIsPicked() = runTest {
        val vm = openChecked("https://v.example/a-1080-720.m3u8")
        vm.setMaxHeight(720)
        vm.setMaxHeight(null)
        vm.submitAndWait()
        assertEquals(1080, repository.requests.single().stream?.quality?.height)
    }

    @Test
    fun linksInTextAreFoundOnceEach() {
        val text = "Here: https://a.example/1.zip, and https://b.example/2.zip.\nAgain https://a.example/1.zip"
        assertEquals(listOf("https://a.example/1.zip", "https://b.example/2.zip"), Links.allUrlsIn(text))
    }

    @Test
    fun theTickedUsableLinksStartWithOneSetOfOptions() = runTest {
        repository.existing.value = listOf(sample("https://a.example/old.zip"))
        val vm = BatchDownloadViewModel(prober, repository, settings, torrents)
        vm.open(listOf("https://a.example/1.zip", "https://a.example/2.bin", "https://a.example/gone", "https://a.example/old.zip"))
        inRealTime { while (vm.state.value.checking > 0) kotlinx.coroutines.delay(10) }
        val items = vm.state.value.items.associateBy { it.url }
        assertTrue(items.getValue("https://a.example/1.zip").checked)
        // Can't be downloaded: never started, whatever its tick says.
        assertFalse(items.getValue("https://a.example/gone").usable)
        // Already a download: starts unticked.
        assertTrue(items.getValue("https://a.example/old.zip").duplicate)
        assertFalse(items.getValue("https://a.example/old.zip").checked)

        vm.setConnections(4)
        vm.setWifiOnly(true)
        vm.toggle("https://a.example/1.zip")
        vm.toggle("https://a.example/1.zip")
        vm.submit()
        inRealTime { while (repository.requests.size < 2) kotlinx.coroutines.delay(10) }
        assertEquals(listOf("https://a.example/1.zip", "https://a.example/2.bin"), repository.requests.map { it.url })
        assertTrue(repository.requests.all { it.wifiOnly })
        // A server that can't resume gets one connection; the others the chosen number.
        assertEquals(listOf(4, 1), repository.requests.map { it.connections })
    }

    /** The links are looked up off the main thread, which the test's own clock doesn't wait for. */
    private suspend fun inRealTime(wait: suspend () -> Unit) = withContext(Dispatchers.Default.limitedParallelism(1)) { withTimeout(5_000) { wait() } }

    private suspend fun openChecked(vararg links: String) = BatchDownloadViewModel(prober, repository, settings, torrents).also { vm ->
        vm.open(links.toList())
        inRealTime { while (vm.state.value.checking > 0) kotlinx.coroutines.delay(10) }
    }

    private suspend fun BatchDownloadViewModel.submitAndWait() {
        submit()
        inRealTime { while (state.value.submitting) kotlinx.coroutines.delay(10) }
    }

    @Test
    fun linksThatCantBeDownloadedStayWithTheReasonOnceTheOthersStarted() = runTest {
        repository.existing.value = listOf(sample("https://a.example/old.zip"))
        val vm = openChecked("https://a.example/1.zip", "https://a.example/gone", "https://a.example/old.zip")

        vm.submitAndWait()

        assertEquals(1, vm.state.value.started)
        // Not the one left unticked: nobody asked for it.
        assertEquals(listOf("https://a.example/gone"), vm.state.value.items.map { it.url })
        assertEquals(ProbeState.HttpError(404), vm.state.value.items.single().probe)
    }

    @Test
    fun aLinkCheckedAgainCanStartAndTheSheetSaysHowManyDidInAll() = runTest {
        val vm = openChecked("https://a.example/1.zip", "https://a.example/gone")
        vm.submitAndWait()
        back += "https://a.example/gone"

        vm.recheckFailed()
        inRealTime { while (vm.state.value.toStart.isEmpty()) kotlinx.coroutines.delay(10) }
        vm.submitAndWait()

        assertEquals(BatchEffect.Started(2), withTimeout(5_000) { vm.effects.first() })
        assertEquals(listOf("https://a.example/1.zip", "https://a.example/gone"), repository.requests.map { it.url })
    }

    @Test
    fun aLinkThatCouldntBeAddedIsSaidAndCanBeTriedAgain() = runTest {
        val vm = openChecked("https://a.example/1.zip", "https://a.example/2.bin")
        repository.refuse = "https://a.example/2.bin"
        vm.submitAndWait()

        assertEquals(1, vm.state.value.started)
        assertTrue(vm.state.value.items.single().let { it.url == "https://a.example/2.bin" && it.notAdded })

        repository.refuse = null
        vm.submitAndWait()
        assertEquals(BatchEffect.Started(2), withTimeout(5_000) { vm.effects.first() })
    }

    @Test
    fun aBatchStillBeingAddedLeavesTheNextOneAlone() = runTest {
        val vm = openChecked("https://a.example/1.zip")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        repository.gate = gate
        vm.submit()
        vm.close()
        vm.open(listOf("https://a.example/2.zip", "https://a.example/3.zip"))
        inRealTime { while (vm.state.value.items.size != 2 || vm.state.value.checking > 0) kotlinx.coroutines.delay(10) }
        vm.toggle("https://a.example/3.zip")

        gate.complete(Unit)
        inRealTime { while (repository.requests.isEmpty()) kotlinx.coroutines.delay(10) }

        assertEquals("the first batch's link is still added", listOf("https://a.example/1.zip"), repository.requests.map { it.url })
        assertEquals(0, vm.state.value.started)
        assertEquals(listOf("https://a.example/2.zip", "https://a.example/3.zip"), vm.state.value.items.map { it.url })
    }

    private fun sample(url: String) = Download(
        id = 9, url = url, fileName = url.substringAfterLast('/'), category = FileCategory.ARCHIVE, status = DownloadStatus.COMPLETED,
        totalBytes = 1, downloadedBytes = 1, createdAt = Instant.EPOCH,
    )

    internal class RecordingRepository : DownloadRepository {
        val existing = MutableStateFlow<List<Download>>(emptyList())
        val requests = mutableListOf<NewDownloadRequest>()
        override val downloads = existing
        override fun download(id: Long) = flowOf<Download?>(null)
        @Volatile var refuse: String? = null

        /** When set, adding a download waits for it. */
        @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun enqueue(request: NewDownloadRequest): Long {
            gate?.await()
            return synchronized(requests) {
                if (request.url == refuse) throw java.io.IOException("the database is full")
                requests += request
                requests.size.toLong()
            }
        }
        override suspend fun pause(id: Long) = Unit
        override suspend fun resume(id: Long) = Unit
        override suspend fun retry(id: Long) = Unit
        override suspend fun cancel(id: Long) = Unit
        override suspend fun delete(id: Long, askUser: Boolean, deleteFile: Boolean) = DeleteResult.Done()
        override suspend fun deleteAll(ids: List<Long>, askUser: Boolean, deleteFile: Boolean) = BatchDeleteResult(0)
        override suspend fun updateHashCheck(id: Long, hashCheck: HashCheck) = Unit
        override suspend fun verify(id: Long) = Unit
        override suspend fun keepAnyway(id: Long) = Unit
        override suspend fun redownload(id: Long) = Unit
        override suspend fun computeHash(id: Long, algorithm: HashAlgorithm, onProgress: (Float) -> Unit): String? = null
        override suspend fun checkNewLink(id: Long, probe: ProbeResult): List<LinkCheck> = emptyList()
        override suspend fun reorderQueue(ids: List<Long>) = Unit
        override suspend fun startNext(id: Long) = Unit
        override suspend fun setSpeedLimit(id: Long, bytesPerSecond: Long) = Unit
        override suspend fun changeLink(id: Long, url: String, probe: ProbeResult?, restart: Boolean) = Unit
        override suspend fun stopSharing(id: Long) = Unit
        override suspend fun setTorrentFiles(id: Long, priorities: Map<Int, com.tailrace.app.domain.model.FilePriority>) = Unit
        override suspend fun setSequential(id: Long, sequential: Boolean) = Unit
        override suspend fun setFirstLastFirst(id: Long, on: Boolean) = Unit
        override suspend fun recheck(id: Long) = Unit
        override suspend fun addWebSeed(id: Long, url: String, fileIndex: Int) = Unit
        override suspend fun removeWebSeed(id: Long, seedId: Long) = Unit
    }
}
