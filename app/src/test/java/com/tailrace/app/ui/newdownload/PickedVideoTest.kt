package com.tailrace.app.ui.newdownload

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.tailrace.app.data.network.PagePictures
import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.data.repository.KnownSource
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.PickedVideo
import com.tailrace.app.data.repository.PickedVideos
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.engine.http.ChecksumLookup
import com.tailrace.app.engine.stream.StreamContainer
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQuality
import com.tailrace.app.engine.stream.SubtitleTrack
import com.tailrace.app.engine.torrent.TorrentFileFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

/** A video picked in the Browser: shown at once with what is known, checked again behind that. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PickedVideoTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings by lazy { SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") }) }
    private val picked = PickedVideos()

    /** Each check waits here until the test lets it answer. */
    private var answer = CompletableDeferred<ProbeOutcome>()
    private val asked = mutableListOf<String>()
    private val prober = object : LinkProber {
        override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome {
            asked += url
            return answer.await()
        }
    }

    private val viewModel by lazy {
        NewDownloadViewModel(
            prober,
            BatchDownloadViewModelTest.RecordingRepository(),
            settings,
            ChecksumLookup(OkHttpClient()),
            TorrentFileFetcher(RuntimeEnvironment.getApplication(), OkHttpClient(), ProxyRouting()),
            picked,
            PagePictures(OkHttpClient()),
        )
    }
    private val state get() = viewModel.state.value

    private val link = "https://cdn.example.com/master.m3u8?token=1"
    private val card = BrowserSession.VideoCard("Walking the ridge", "example.com", null, 754.0)
    private val session = BrowserSession("UA", "https://example.com/watch", videoTitle = "Walking the ridge", knownStream = true, video = card)

    private fun quality(height: Int, token: Int = 1) =
        StreamQuality("${height}p", "https://cdn.example.com/$height.m3u8?token=$token", null, height * 3_000L, height * 16 / 9, height)

    private fun stream(vararg heights: Int, token: Int = 1, subtitles: List<SubtitleTrack> = emptyList()) = ProbeOutcome.Stream(
        StreamInfo(link, heights.map { quality(it, token) }, 754.0, StreamContainer.FRAGMENTED_MP4, audioOnly = false, fileName = "master.mp4", subtitles = subtitles),
    )

    private fun file(url: String, bytes: Long, mime: String = "video/mp4") =
        ProbeOutcome.Success(ProbeResult(url, url.substringAfterLast('/'), FileCategory.VIDEO, mime, bytes, true, null, null))

    private suspend fun open(known: ProbeOutcome?, session: BrowserSession = this.session, others: Int = 0) {
        picked.put(link, PickedVideo(listOf(KnownSource(link, session, known)), playing = link, others = others))
        viewModel.open("1", link, session)
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        scope.cancel()
    }

    @Test
    fun itIsReadyBeforeTheServerAnswersAgain() = runBlocking {
        open(stream(2160, 1080, 720), others = 3)
        assertEquals(listOf(link), asked)
        assertTrue(state.canStart)
        assertEquals("Walking the ridge.mp4", state.fileName)
        assertEquals(listOf("2160p", "1080p", "720p"), state.options.map { it.label })
        assertEquals("2160p", state.option?.label)
        assertEquals(3, state.others)
        assertEquals(card, state.video)
    }

    @Test
    fun itStartsOnTheQualityThePlayerIsOn() = runBlocking {
        open(stream(2160, 1080, 720), session.copy(playingHeight = 720))
        assertEquals("720p", state.option?.label)
        assertEquals("720p", state.playing?.label)
    }

    @Test
    fun itStartsOnTheQualityTheSettingsAskFor() = runBlocking {
        settings.setVideoQuality(VideoQuality.P1080)
        // No 1080p: the next one down, whatever the player is on, which is still marked.
        open(stream(2160, 720, 480), session.copy(playingHeight = 480))
        assertEquals("720p", state.option?.label)
        assertEquals("480p", state.playing?.label)
        // What is picked in the sheet wins over the setting when the check answers.
        viewModel.onEvent(NewDownloadEvent.QualityChanged(0))
        answer.complete(stream(2160, 1080, 720, 480, token = 2))
        assertEquals("2160p", state.option?.label)
    }

    @Test
    fun ofAVideoInSeveralFilesItStartsOnTheOneTheSettingsAskFor() = runBlocking {
        settings.setVideoQuality(VideoQuality.P720)
        val high = "https://cdn.example.com/ridge-1080p.mp4"
        val low = "https://cdn.example.com/ridge-720p.mp4"
        val sources = listOf(high to 1080, low to 720).map { (url, height) -> KnownSource(url, session.copy(knownStream = false, referer = "https://example.com/$height"), file(url, height * 1_000_000L), "${height}p", height) }
        picked.put(high, PickedVideo(sources, playing = high))
        viewModel.open("1", high, sources[0].session)
        assertEquals(low, state.link)
        assertEquals("720p", state.option?.label)
        assertEquals("1080p", state.playing?.label)
        assertEquals(listOf(low), asked)
    }

    @Test
    fun checkingAgainKeepsWhatWasChosen() = runBlocking {
        val english = SubtitleTrack("English", "en", "https://cdn.example.com/en.vtt", playlist = false)
        open(stream(2160, 1080, 720, subtitles = listOf(english)))
        viewModel.onEvent(NewDownloadEvent.QualityChanged(1))
        viewModel.onEvent(NewDownloadEvent.SubtitleChanged(0))
        viewModel.onEvent(NewDownloadEvent.Rename("Ridge.mp4"))
        viewModel.onEvent(NewDownloadEvent.ConnectionsChanged(4))
        // The answer has one quality more, new tokens, and another language first.
        val german = SubtitleTrack("Deutsch", "de", "https://cdn.example.com/de.vtt", playlist = false)
        answer.complete(stream(2160, 1440, 1080, 720, token = 2, subtitles = listOf(german, english)))
        assertEquals("1080p", state.option?.label)
        assertEquals(2, state.qualityIndex)
        assertEquals("https://cdn.example.com/1080.m3u8?token=2", (state.probe as ProbeState.Stream).info.qualities[state.qualityIndex].videoUrl)
        assertEquals(1, state.subtitleIndex)
        assertEquals("Ridge.mp4", state.fileName)
        assertEquals(4, state.connections)
    }

    @Test
    fun aLinkThatRanOutSaysSoAndCanBeTriedAgain() = runBlocking {
        open(stream(2160, 1080, 720))
        viewModel.onEvent(NewDownloadEvent.QualityChanged(2))
        answer.complete(ProbeOutcome.HttpError(403))
        assertEquals(ProbeState.HttpError(403), state.probe)
        assertFalse(state.canStart)
        answer = CompletableDeferred()
        viewModel.onEvent(NewDownloadEvent.Retry)
        assertEquals(ProbeState.Probing, state.probe)
        answer.complete(stream(2160, 1080, 720, token = 2))
        // Back where the user was.
        assertEquals("720p", state.option?.label)
        assertTrue(state.canStart)
    }

    @Test
    fun aNewLinkFromThePageTakesTheOldOnesPlaceUnseen() = runBlocking {
        val fresh = "https://cdn.example.com/master.m3u8?token=2"
        var looked = 0
        val known = KnownSource(link, session, stream(2160, 1080))
        picked.put(link, PickedVideo(listOf(known), playing = link) { source -> looked++; source.copy(url = fresh, outcome = stream(2160, 1080, token = 2)) })
        viewModel.open("1", link, session)
        viewModel.onEvent(NewDownloadEvent.QualityChanged(1))
        answer.complete(ProbeOutcome.HttpError(403))
        assertEquals(1, looked)
        assertEquals(fresh, state.link)
        assertEquals("1080p", state.option?.label)
        assertTrue(state.canStart)
    }

    @Test
    fun thePageIsAskedOnceBeforeAnError() = runBlocking {
        var looked = 0
        picked.put(link, PickedVideo(listOf(KnownSource(link, session, stream(1080)))) { looked++; null })
        viewModel.open("1", link, session)
        answer.complete(ProbeOutcome.HttpError(410))
        assertEquals(ProbeState.HttpError(410), state.probe)
        assertEquals(1, looked)
        // The user tries again: the page is asked again too. No answer at all is not a link that ran out.
        viewModel.onEvent(NewDownloadEvent.Retry)
        assertEquals(2, looked)
        answer = CompletableDeferred(ProbeOutcome.Unreachable)
        viewModel.onEvent(NewDownloadEvent.Retry)
        assertEquals(2, looked)
        assertEquals(ProbeState.Unreachable, state.probe)
    }

    @Test
    fun filesOfOneQualityAreToldApartByTheirKind() {
        val options = VideoOptions.of(
            listOf(
                KnownSource("https://a.example/v.webm", session, file("https://a.example/v.webm", 5)),
                KnownSource("https://a.example/v.mp4?x=1", session, file("https://a.example/v.mp4", 9)),
            ),
        )
        assertEquals(listOf("MP4", "WEBM"), options.map { it.label })
    }

    private fun source(name: String, height: Int, rate: Double?, codec: String?) = "https://a.example/$name".let {
        KnownSource(it, session, file(it, 9), height = height, frameRate = rate, codec = codec)
    }

    @Test
    fun everyFrameRateIsAChoiceOfItsOwn() {
        val options = VideoOptions.of(
            listOf(source("a.mp4", 1080, 29.97, "H.264"), source("b.mp4", 1080, 59.94, "H.264"), source("c.mp4", 720, 25.0, null), source("d.mp4", 480, 60.0, "AV1")),
        )
        // Named where a height comes in two, or where it is high.
        assertEquals(listOf("1080p60", "1080p30", "720p", "480p60"), options.map { it.label })
        assertEquals(listOf("H.264", "H.264", null, "AV1"), options.map { it.codec })
        assertEquals("1080p60", VideoOptions.upTo(options, 1080)?.label)
    }

    @Test
    fun filesOfOneQualityInTwoCodecsNeedNoOtherWord() {
        val options = VideoOptions.of(listOf(source("a.mp4", 1080, 30.0, "AV1"), source("b.mp4", 1080, 30.0, "H.265"), source("c.webm", 1080, 30.0, "AV1")))
        assertEquals(setOf("1080p MP4" to "AV1", "1080p" to "H.265", "1080p WEBM" to "AV1"), options.map { it.label to it.codec }.toSet())
    }

    @Test
    fun aStreamsQualityGivesWayOnlyToAFileOfTheSamePicture() {
        fun quality(rate: Double?, codecs: String?) = StreamQuality(StreamCodecs.heightLabel(1080, rate), "https://a.example/$rate$codecs.m3u8", null, 4_000_000, 1920, 1080, codecs, rate)
        fun beside(file: KnownSource, vararg qualities: StreamQuality): List<String> {
            val info = StreamInfo("https://a.example/m.m3u8", StreamCodecs.distinctLabels(qualities.toList()), 60.0, StreamContainer.FRAGMENTED_MP4, false, "m.mp4")
            return VideoOptions.of(listOf(file, KnownSource(info.manifestUrl, session, ProbeOutcome.Stream(info)))).map { "${it.label} ${it.codec}" }
        }
        val h264 = "avc1.640028"
        assertEquals(listOf("1080p60 H.264", "1080p30 H.264"), beside(source("a.mp4", 1080, 30.0, "H.264"), quality(60.0, h264), quality(30.0, h264)))
        assertEquals(listOf("1080p null"), beside(source("a.mp4", 1080, null, null), quality(30.0, h264)))
        assertEquals(setOf("1080p AV1", "1080p H.264"), beside(source("a.mp4", 1080, 30.0, "H.264"), quality(30.0, h264), quality(30.0, "av01.0.08M.08")).toSet())
        // Which of the two it is, nobody knows: all stay.
        assertEquals(3, beside(source("a.mp4", 1080, null, null), quality(60.0, h264), quality(30.0, h264)).size)
    }

    private val dash = "https://cdn.example.com/manifest.mpd"

    /** The same video as a DASH stream, in these heights. */
    private fun dashStream(vararg heights: Int) = StreamInfo(
        dash, heights.map { quality(it).copy(videoUrl = "$dash#rep=$it") }, 754.0, StreamContainer.FRAGMENTED_MP4, audioOnly = false, fileName = "manifest.mp4",
    ).let(ProbeOutcome::Stream)

    @Test
    fun aVideoInTwoStreamsHasEachQualityOnce() = runBlocking {
        val sources = listOf(KnownSource(link, session, stream(1080, 720)), KnownSource(dash, session.copy(playingHeight = 720), dashStream(1440, 1080, 720)))
        assertEquals(listOf("1440p" to dash, "1080p" to link, "720p" to link), VideoOptions.of(sources).map { it.label to it.url })
        // The player is on the one that isn't listed: what stands for it is picked, and marked.
        picked.put(dash, PickedVideo(sources, playing = dash))
        viewModel.open("1", dash, sources[1].session)
        assertEquals("720p", state.option?.label)
        assertEquals("720p", state.playing?.label)
        assertEquals(link, state.link)
        answer.complete(stream(1080, 720, token = 2))
        assertEquals("720p", state.option?.label)
        assertEquals("720p", state.playing?.label)
    }

    @Test
    fun aFileStandsForTheQualityThePlayerIsOn() = runBlocking {
        val high = "https://cdn.example.com/ridge-1080p.mp4"
        val sources = listOf(KnownSource(link, session.copy(playingHeight = 1080), stream(1080, 720)), KnownSource(high, session, file(high, 9_000_000), height = 1080))
        picked.put(link, PickedVideo(sources, playing = link))
        viewModel.open("1", link, sources[0].session)
        assertEquals(high, state.option?.url)
        assertEquals(high, state.playing?.url)
        assertEquals(high, state.link)
        assertTrue(state.canStart)
    }

    @Test
    fun thePlayingQualityStaysMarkedWhenAFileIsPicked() = runBlocking {
        val low = "https://cdn.example.com/ridge-480p.mp4"
        val sources = listOf(KnownSource(link, session.copy(playingHeight = 720), stream(1080, 720)), KnownSource(low, session, file(low, 9_000_000), height = 480))
        picked.put(link, PickedVideo(sources, playing = link))
        viewModel.open("1", link, sources[0].session)
        assertEquals("720p", state.playing?.label)
        viewModel.onEvent(NewDownloadEvent.QualityChanged(2))
        assertEquals("480p", state.option?.label)
        assertEquals("720p", state.playing?.label)
    }

    @Test
    fun aPageInPlaceOfTheVideoIsNotTheVideo() = runBlocking {
        open(file(link, 9_000_000))
        assertTrue(state.canStart)
        answer.complete(file(link, 4_000, mime = "text/html"))
        assertFalse(state.canStart)
    }

    @Test
    fun withNothingKnownItWaitsForTheAnswer() = runBlocking {
        // The process was gone: only what the screen saved is left.
        viewModel.open("1", link, session)
        assertEquals(ProbeState.Probing, state.probe)
        assertEquals(card, state.video)
        assertFalse(state.canStart)
        answer.complete(stream(1080, 720))
        assertEquals("1080p", state.option?.label)
        assertTrue(state.canStart)
    }

    @Test
    fun aVideoInSeveralFilesChangesFileWithItsQuality() = runBlocking {
        val high = "https://cdn.example.com/ridge-1080p.mp4"
        val low = "https://cdn.example.com/ridge-480p.mp4"
        val page = session.copy(knownStream = false)
        picked.put(high, PickedVideo(listOf(KnownSource(low, page, file(low, 113), height = 480), KnownSource(high, page, file(high, 452), height = 1080)), playing = low))
        viewModel.open("1", high, page)
        assertEquals(listOf("1080p", "480p"), state.options.map { it.label })
        assertEquals("1080p", state.option?.label)
        assertEquals("480p", state.playing?.label)
        viewModel.onEvent(NewDownloadEvent.QualityChanged(1))
        assertEquals(low, state.link)
        assertEquals("480p", state.option?.label)
        assertEquals(113L, state.bytes)
        assertTrue(state.canStart)
        // Only the one picked is asked about again.
        assertEquals(listOf(high, low), asked)
    }

    @Test
    fun anotherLinkAfterwardsIsALinkAgain() = runBlocking {
        open(stream(1080))
        viewModel.close()
        assertNull(picked.of(link))
        viewModel.open("2", "https://example.com/file.zip")
        assertNull(state.video)
        assertTrue(state.options.isEmpty())
    }
}
