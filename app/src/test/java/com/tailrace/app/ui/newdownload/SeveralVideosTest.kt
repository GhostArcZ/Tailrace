package com.tailrace.app.ui.newdownload

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.tailrace.app.data.repository.KnownSource
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.PickedVideo
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.stream.StreamContainer
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/** Several of a page's videos started together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SeveralVideosTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings by lazy { SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") }) }
    private val repository = BatchDownloadViewModelTest.RecordingRepository()
    private val answers = HashMap<String, ProbeOutcome>()
    private val prober = object : LinkProber {
        override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome {
            // The first ones answer last.
            delay(if ("a." in url) 60 else 0)
            return answers.getValue(url)
        }
    }
    private val several by lazy { SeveralVideos(prober, repository, settings) }

    private fun url(name: String) = "https://cdn.example.com/$name"

    private fun file(url: String, resumable: Boolean = true, mime: String = "video/mp4") =
        ProbeOutcome.Success(ProbeResult(url, url.substringAfterLast('/'), FileCategory.VIDEO, mime, 30_000_000, resumable, null, null))

    private fun stream(url: String, vararg heights: Int) = ProbeOutcome.Stream(
        StreamInfo(url, heights.map { StreamQuality("${it}p", "$url/$it", null, it * 1_000L, it * 16 / 9, it) }, 60.0, StreamContainer.FRAGMENTED_MP4, audioOnly = false, fileName = "master.mp4"),
    )

    private fun session(title: String) = BrowserSession("UA", "https://example.com/watch", videoTitle = title)

    private fun video(name: String, title: String, outcome: ProbeOutcome, relook: suspend (KnownSource) -> KnownSource? = { null }): PickedVideo {
        answers.putIfAbsent(url(name), outcome)
        return PickedVideo(listOf(KnownSource(url(name), session(title), outcome)), relook = relook)
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun eachStartsInTheQualityWantedAndInTheListsOrder() = runBlocking {
        settings.setDefaultConnections(4)
        val videos = listOf(
            video("a.m3u8", "The ridge", stream(url("a.m3u8"), 1080, 720, 480)),
            video("b.m3u8", "The valley", stream(url("b.m3u8"), 1080, 480)),
            video("c.mp4", "The lake", file(url("c.mp4"), resumable = false)),
        )
        val at = Instant.ofEpochSecond(2_000_000_000)
        assertEquals(listOf(true, true, true), several.start(videos, 720, at))
        val asked = repository.requests
        assertEquals(listOf("The ridge.mp4", "The valley.mp4", "The lake.mp4"), asked.map { it.fileName })
        assertEquals(listOf(720, 480, null), asked.map { it.stream?.quality?.height })
        assertEquals("a server without resume gets one", listOf(4, 4, 1), asked.map { it.connections })
        assertEquals(listOf(at, at, at), asked.map { it.startAt })
        assertEquals("The lake", asked[2].session?.videoTitle)
    }

    @Test
    fun aVideoInSeveralFilesStartsAsTheOneWantedOrAnotherThatWorks() = runBlocking {
        val sources = listOf(1080, 720).map { KnownSource(url("$it.mp4"), session("The ridge"), file(url("$it.mp4")), "${it}p", it) }
        sources.forEach { answers[it.url] = it.outcome!! }
        several.start(listOf(PickedVideo(sources)), 720)
        assertEquals(url("720.mp4"), repository.requests.single().url)
        answers[url("720.mp4")] = ProbeOutcome.HttpError(500)
        several.start(listOf(PickedVideo(sources)), 720)
        assertEquals(url("1080.mp4"), repository.requests.last().url)
    }

    @Test
    fun aLinkThatRanOutIsAskedForAgainAndOneThatDoesNotWorkIsSaid() = runBlocking {
        val fresh = KnownSource(url("fresh.mp4"), session("The ridge"), file(url("fresh.mp4")))
        answers[url("old.mp4")] = ProbeOutcome.HttpError(403)
        answers[url("gone.mp4")] = file(url("gone.mp4"), mime = "text/html")
        answers[url("offline.mp4")] = ProbeOutcome.Unreachable
        val videos = listOf(
            video("old.mp4", "The ridge", file(url("old.mp4"))) { fresh },
            video("gone.mp4", "The valley", file(url("gone.mp4"))),
            video("offline.mp4", "The lake", file(url("offline.mp4"))),
            video("full.mp4", "The hill", file(url("full.mp4"))),
        )
        repository.refuse = url("full.mp4")
        assertEquals(listOf(true, false, true, false), several.start(videos, null))
        assertEquals(listOf(fresh.url, url("offline.mp4")), repository.requests.map { it.url })
    }

    @Test
    fun upToTakesTheNextOneDown() {
        fun options(vararg heights: Int?) = heights.map { VideoOption("u$it", 0, "", it, null, false) }
        assertEquals(720, VideoOptions.upTo(options(2160, 720, 480), 1080)?.height)
        assertEquals("none that low: the lowest", 720, VideoOptions.upTo(options(1080, 720), 480)?.height)
        assertEquals(1080, VideoOptions.upTo(options(1080, 720), null)?.height)
        assertEquals("unull", VideoOptions.upTo(options(null), 480)?.url)
        assertNull(VideoOptions.upTo(emptyList(), 480))
    }
}
