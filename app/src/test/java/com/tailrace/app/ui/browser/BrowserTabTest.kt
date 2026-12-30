package com.tailrace.app.ui.browser

import com.tailrace.app.data.network.PageReader
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.engine.http.VideoHeader
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.stream.StreamLoader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.tailrace.app.engine.stream.StreamRefusal
import org.junit.Test

class BrowserTabTest {
    /** Answers with a size that grows on every check of an address, so a fresh check can be told from a kept one. */
    private class CountingProber : LinkProber {
        val calls = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome {
            calls += url
            gate?.await()
            val size = calls.count { it == url } * 10_000_000L
            return ProbeOutcome.Success(ProbeResult(url, "clip.mp4", FileCategory.VIDEO, "video/mp4", size, true, null, null))
        }
    }

    /** A tab whose page's `<video>` elements play [videos], each checked once found. */
    private fun TestScope.tabWith(prober: LinkProber, vararg videos: String, reader: PageReader = PageReader.None): BrowserTab {
        val tab = BrowserTab(1, "https://example.com/watch", null, null, this, StreamLoader(OkHttpClient()), prober, private = false, reader = reader) {}
        tab.detector.fromScan(VideoSources.PageScan(null, videos.toList()), "https://example.com/watch")
        return tab
    }

    @Test
    fun aVideoIsCheckedWhenFoundAndAgainOnEveryPress() = runTest(StandardTestDispatcher()) {
        val prober = CountingProber()
        val tab = tabWith(prober, "https://cdn.example.com/a.mp4", "https://cdn.example.com/b.mp4")
        advanceUntilIdle()
        assertEquals(2, tab.videos.value.size)
        assertEquals(2, prober.calls.size)
        assertEquals(10_000_000L, tab.videoDetails.value["https://cdn.example.com/a.mp4"]?.sizeBytes)

        // The list's refresh button: nothing kept, everything asked again.
        tab.refreshVideos(tab.videos.value)
        assertTrue(tab.refreshing.value)
        assertTrue(tab.videoDetails.value.isEmpty())
        advanceUntilIdle()
        assertFalse(tab.refreshing.value)
        assertEquals(4, prober.calls.size)
        assertEquals(20_000_000L, tab.videoDetails.value["https://cdn.example.com/b.mp4"]?.sizeBytes)
        tab.close()
    }

    @Test
    fun aCheckFromAnEarlierPressDoesNotLandInTheNewOne() = runTest(StandardTestDispatcher()) {
        val prober = CountingProber()
        val tab = tabWith(prober, "https://cdn.example.com/a.mp4")
        advanceUntilIdle()
        val slow = CompletableDeferred<Unit>()
        prober.gate = slow
        tab.refreshVideos(tab.videos.value)
        advanceUntilIdle()
        // Pressed again while the first check still waits on the server.
        prober.gate = null
        tab.refreshVideos(tab.videos.value)
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertFalse(tab.refreshing.value)
        // The second press's answer (the third call): the first press's was cancelled.
        assertEquals(30_000_000L, tab.videoDetails.value["https://cdn.example.com/a.mp4"]?.sizeBytes)
        tab.close()
    }

    @Test
    fun thePageGoingAwayEndsARefresh() = runTest(StandardTestDispatcher()) {
        val prober = CountingProber()
        val tab = tabWith(prober, "https://cdn.example.com/a.mp4")
        advanceUntilIdle()
        prober.gate = CompletableDeferred()
        tab.markRefreshing()
        tab.refreshVideos(tab.videos.value)
        runCurrent()
        assertTrue(tab.refreshing.value)
        tab.forgetPage()
        assertFalse(tab.refreshing.value)
        assertTrue(tab.videos.value.isEmpty())
        tab.close()
    }

    private val page = "https://example.com/watch"
    private val a = "https://cdn.example.com/a.mp4"
    private val b = "https://cdn.example.com/b.mp4"

    @Test
    fun eachVideoHasTheNameAndPictureThePageGivesIt() = runTest(StandardTestDispatcher()) {
        val tab = tabWith(CountingProber(), a, b)
        val said = listOf(
            VideoSources.Said(listOf(a), VideoAbout("First snow", "https://cdn.example.com/a.jpg", 347.0)),
            VideoSources.Said(listOf(b), VideoAbout(null, null, null)),
        )
        val scan = VideoSources.PageScan("Winter films", listOf(a, b), videoCount = 2, said = said, picture = "https://cdn.example.com/page.jpg")
        tab.videoTitleFound(scan.title)
        tab.detector.fromScan(scan, page)
        tab.videoShown(scan)
        advanceUntilIdle()
        // Its metadata is only read once: a later scan without it takes nothing away.
        tab.videoShown(VideoSources.PageScan("Winter films", listOf(a, b), videoCount = 2))
        val videos = tab.pageVideos.value.associateBy { it.id }
        assertEquals("First snow", videos.getValue(a).name)
        assertEquals("https://cdn.example.com/a.jpg", videos.getValue(a).picture)
        assertEquals(347.0, videos.getValue(a).durationSec!!, 0.0)

        val first = tab.pick(videos.getValue(a))
        assertEquals("First snow", first.session.video?.title)
        assertEquals("First snow", first.session.videoTitle)
        assertEquals("example.com", first.session.video?.site)
        assertEquals(1, first.video.others)
        // One without a name of its own has the page's, but not the page's picture: it may be of the other.
        val second = tab.pick(videos.getValue(b))
        assertEquals("Winter films", second.session.video?.title)
        assertEquals(null, second.session.video?.picture)
        tab.close()
    }

    @Test
    fun theOnlyVideoIsNamedAndPicturedAsThePageIs() = runTest(StandardTestDispatcher()) {
        val tab = tabWith(CountingProber(), a)
        val scan = VideoSources.PageScan(
            "Walking the ridge", listOf(a), videoCount = 1,
            said = listOf(VideoSources.Said(listOf(a), VideoAbout("Trailer 2"))), picture = "https://cdn.example.com/page.jpg",
        )
        tab.videoTitleFound(scan.title)
        tab.videoShown(scan)
        advanceUntilIdle()
        val pick = tab.pick(tab.pageVideos.value.single())
        assertEquals("Walking the ridge", pick.session.video?.title)
        assertEquals("https://cdn.example.com/page.jpg", pick.session.video?.picture)
        // What the check found goes along, so the sheet needs no answer to show it.
        assertEquals(10_000_000L, (pick.video.sources.single().outcome as ProbeOutcome.Success).result.totalBytes)
        assertEquals(a, pick.link)
        tab.close()
    }

    @Test
    fun theVideoThatPlaysIsTheOneMeant() = runTest(StandardTestDispatcher()) {
        val tab = tabWith(CountingProber(), a, b)
        advanceUntilIdle()
        fun meant() = PageVideos.meant(tab.pageVideos.value, tab.playback.value)?.id
        fun scan(shown: VideoSources.Shown?) = tab.videoShown(VideoSources.PageScan("Films", listOf(a, b), shown = shown, videoCount = 2))
        // Two, and neither has played: which one can't be told.
        scan(null)
        assertEquals(null, meant())
        scan(VideoSources.Shown(b, 720, playing = false, played = false, index = 1))
        assertEquals(null, meant())
        scan(VideoSources.Shown(b, 720, playing = true, played = true, index = 1))
        assertEquals(b, meant())
        // A clip in the background that isn't offered says nothing of the two.
        scan(VideoSources.Shown("https://cdn.example.com/hover.mp4", 180, playing = true, played = true, index = 0))
        assertEquals(null, meant())
        tab.close()
    }

    @Test
    fun aVideoPlayingInAnotherSitesFrameIsKnownToPlay() = runTest(StandardTestDispatcher()) {
        val tab = tabWith(CountingProber(), a, b)
        advanceUntilIdle()
        // The page itself has no video to ask about.
        tab.videoShown(VideoSources.PageScan("Films", emptyList(), videoCount = 0))
        assertEquals(null, PageVideos.meant(tab.pageVideos.value, tab.playback.value))
        tab.reported(PageReport(PageReport.Kind.PLAYING, a, "https://player.example.net/embed"))
        assertEquals(a, PageVideos.meant(tab.pageVideos.value, tab.playback.value)?.id)
        // A new page starts from nothing.
        tab.pageStarted()
        assertEquals(null, PageVideos.meant(tab.pageVideos.value, tab.playback.value))
        tab.close()
    }

    @Test
    fun theFilesOfOneVideoAreItsQualities() = runTest(StandardTestDispatcher()) {
        val high = "https://cdn.example.com/ridge-1080p.mp4"
        val low = "https://cdn.example.com/ridge-480p.mp4"
        val reader = object : PageReader by PageReader.None {
            override suspend fun facts(url: String, session: BrowserSession, file: ProbeResult) =
                VideoHeader.Facts(754.0, null, null, frameRate = if (url == high) 59.94 else 25.0, codec = "H.265").copy(width = if (url == high) 1920 else 854, height = if (url == high) 1080 else 480)
        }
        val tab = tabWith(CountingProber(), low, high, reader = reader)
        advanceUntilIdle()
        val video = tab.pageVideos.value.single()
        assertEquals(listOf(high, low), video.sources.map { it.url })
        tab.reported(PageReport(PageReport.Kind.PLAYING, low, page))
        val pick = tab.pick(video)
        // It starts on the file the player is on; the other one is a tap away.
        assertEquals(low, pick.link)
        assertEquals(low, pick.video.playing)
        assertEquals(listOf("1080p60" to "H.265", "480p" to "H.265"), pick.video.sources.map { it.label to it.codec })
        assertEquals(0, pick.video.others)
        // Checked again, it still knows what the files said.
        tab.refreshVideos(tab.videos.value)
        advanceUntilIdle()
        assertEquals("1080p60", tab.videoDetails.value[high]?.quality)
        tab.close()
    }

    @Test
    fun aLinkThatRanOutIsLookedForInThePageAgain() = runTest(StandardTestDispatcher()) {
        val old = "https://cdn.example.com/ridge.mp4?sig=1"
        val new = "https://cdn.example.com/ridge.mp4?sig=2"
        var asked: String? = null
        val reader = object : PageReader by PageReader.None {
            override suspend fun text(url: String, session: BrowserSession): String {
                asked = url
                return "<video src=\"$new\"></video>"
            }
        }
        val tab = tabWith(CountingProber(), old, reader = reader)
        advanceUntilIdle()
        val pick = tab.pick(tab.pageVideos.value.single())
        val fresh = pick.video.relook(pick.video.sources.single())
        assertEquals(page, asked)
        assertEquals(new, fresh?.url)
        assertTrue(fresh?.outcome is ProbeOutcome.Success)
        tab.close()
    }

    @Test
    fun aPageInPlaceOfTheVideoIsNoNewLink() = runTest(StandardTestDispatcher()) {
        val old = "https://cdn.example.com/ridge.mp4?sig=1"
        val new = "https://cdn.example.com/ridge.mp4?sig=2"
        val reader = object : PageReader by PageReader.None {
            override suspend fun text(url: String, session: BrowserSession) = "<video src=\"$new\"></video>"
        }
        // The site answers the new address with its sign-in page, a big one.
        val signIn = object : LinkProber {
            override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome =
                ProbeOutcome.Success(ProbeResult(url, "ridge.mp4", FileCategory.VIDEO, if (url == new) "text/html" else "video/mp4", 9_000_000L, true, null, null))
        }
        val tab = tabWith(signIn, old, reader = reader)
        advanceUntilIdle()
        val pick = tab.pick(tab.pageVideos.value.single())
        assertNull(pick.video.relook(pick.video.sources.single()))
        tab.close()
    }

    @Test
    fun aFileOfAFewKilobytesIsNoVideo() = runTest(StandardTestDispatcher()) {
        val tiny = object : LinkProber {
            override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome =
                ProbeOutcome.Success(ProbeResult(url, "init.mp4", FileCategory.VIDEO, "video/mp4", if ("init" in url) 1_200L else 9_000_000L, true, null, null))
        }
        val tab = tabWith(tiny, "https://cdn.example.com/v/init.mp4", "https://cdn.example.com/movie.mp4")
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.example.com/movie.mp4"), tab.videos.value.map { it.url })
        tab.close()
    }

    @Test
    fun aVideoThatCannotBeSavedSaysWhyOnlyWhenItIsTheOneWatched() = runTest(StandardTestDispatcher()) {
        val live = "https://live.example.com/now.mp4"
        val film = "https://cdn.example.com/film.mp4"
        val prober = object : LinkProber {
            override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome =
                if (url == live) ProbeOutcome.StreamRefused(StreamRefusal.LIVE) else ProbeOutcome.Success(ProbeResult(url, "clip.mp4", FileCategory.VIDEO, "video/mp4", 30_000_000L, true, null, null))
        }
        val tab = BrowserTab(1, "https://example.com/watch", null, null, this, StreamLoader(OkHttpClient()), prober, private = false) {}
        tab.detector.fromRequest(live, "https://example.com/watch", mediaLoad = true)
        advanceUntilIdle()
        assertEquals("the only thing there", StreamRefusal.LIVE, tab.refused.value)
        // A film beside it, and nothing has played: the film is what can be had.
        tab.detector.fromScan(VideoSources.PageScan(null, listOf(film)), "https://example.com/watch")
        advanceUntilIdle()
        tab.videoShown(VideoSources.PageScan(null, listOf(film), videoCount = 2))
        assertEquals(null, tab.refused.value)
        assertEquals(1, tab.pageVideos.value.size)
        tab.close()
    }

    @Test
    fun aLinkedFileIsNeverFetchedToBeLookedAt() = runTest(StandardTestDispatcher()) {
        val film = "https://cdn.example.com/get/film.mp4"
        val peeked = ArrayList<String>()
        val prober = object : LinkProber {
            override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome = throw AssertionError("asked for the file")
            override suspend fun peek(url: String, session: BrowserSession?): ProbeOutcome {
                peeked += url
                return ProbeOutcome.Success(ProbeResult(url, "Film.mp4", FileCategory.VIDEO, "video/mp4", 30_000_000L, true, null, null, nameFromServer = true))
            }
        }
        val reader = object : PageReader {
            override suspend fun facts(url: String, session: BrowserSession, file: ProbeResult) = throw AssertionError("read the file")
            override suspend fun text(url: String, session: BrowserSession) = null
        }
        val tab = BrowserTab(1, page, null, null, this, StreamLoader(OkHttpClient()), prober, private = false, reader = reader) {}
        tab.detector.fromScan(VideoSources.PageScan(null, emptyList(), linked = listOf(film)), page)
        advanceUntilIdle()
        assertEquals(listOf(film), tab.videos.value.map { it.url })
        assertTrue("known to be a file without opening it", tab.isFile(film))
        tab.refreshVideos(tab.videos.value)
        advanceUntilIdle()
        assertEquals("the list's refresh too", listOf(film, film), peeked)
        assertFalse(tab.isFile("https://cdn.example.com/other"))
        tab.close()
    }

    @Test
    fun aNewPageForgetsTheVideosOfTheLastOne() = runTest(StandardTestDispatcher()) {
        val tab = tabWith(CountingProber(), a)
        advanceUntilIdle()
        assertEquals(1, tab.videos.value.size)
        advanceTimeBy(1_000)
        tab.newPage("https://example.com/next")
        assertTrue(tab.videos.value.isEmpty())
        tab.close()
    }

    @Test
    fun aPageWhoseTitleKeepsChangingIsNotedAFewTimesOnly() = runTest(StandardTestDispatcher()) {
        val tab = tabWith(CountingProber())
        assertTrue(tab.notesVisit(page, null))
        assertTrue(tab.notesVisit(page, "Loading"))
        assertFalse("the same again", tab.notesVisit(page, "Loading"))
        val noted = (1..100).count { tab.notesVisit(page, "($it) Messages") }
        assertEquals(2, noted)
        assertTrue("another page", tab.notesVisit("https://example.com/next", "Next"))
        tab.newPage(page)
        assertTrue("the page loaded again", tab.notesVisit(page, "Messages"))
        tab.close()
    }

    @Test
    fun anAddressThatWasAFileGivesWayToThePageStillShown() = runTest(StandardTestDispatcher()) {
        val tab = tabWith(CountingProber())
        tab.load("https://example.com/file.zip")
        tab.stayedOn(page, "Watch")
        assertEquals(page, tab.url)
        assertEquals("Watch", tab.title)
        tab.load("https://example.com/file.zip")
        tab.stayedOn(null, null)
        assertEquals(null, tab.url)
        tab.close()
    }
}
