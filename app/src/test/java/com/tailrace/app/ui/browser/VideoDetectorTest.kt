package com.tailrace.app.ui.browser

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.tailrace.app.engine.stream.StreamRefusal
import org.junit.Test

/** The detector on virtual time, with a server whose answers each test gives. */
@OptIn(ExperimentalCoroutinesApi::class)
class VideoDetectorTest {
    private val page = "https://site.example/watch/1"
    private val master = "https://cdn.example/v/master.m3u8"
    private val low = "https://cdn.example/v/360/index.m3u8"
    private val high = "https://cdn.example/v/720/index.m3u8"
    private val mb = 1024L * 1024

    /** What the fake server answers, by address; an address with no answer waits for [answer]. */
    private class Server {
        /** What is known of an address before its answer is. */
        val early = HashMap<String, Verdict>()
        val asked = ArrayList<VerifyRequest>()
        val fixed = HashMap<String, Verdict>()
        val pending = HashMap<String, CompletableDeferred<Verdict>>()
        val verifier = VideoVerifier { request, early ->
            asked += request
            this.early[request.url]?.let(early)
            fixed[request.url] ?: pending.getOrPut(request.url) { CompletableDeferred() }.await().also { pending.remove(request.url) }
        }

        fun answer(url: String, verdict: Verdict) {
            pending.getOrPut(url) { CompletableDeferred() }.complete(verdict)
        }
    }

    private fun file(bytes: Long?, video: Boolean = true) = Verdict.File(VideoDetails(sizeBytes = bytes), video)

    private fun stream(vararg hide: String, qualityOf: Map<String, String> = emptyMap(), bytes: Long = 50 * mb) =
        Verdict.Stream(hide.toSet(), qualityOf, VideoDetails(sizeBytes = bytes, approximate = true))

    private class Harness(val detector: VideoDetector, val server: Server, val reported: MutableList<List<Found>>) {
        val urls get() = reported.lastOrNull().orEmpty().map { it.video.url }
    }

    private fun TestScope.harness(retries: List<Long> = emptyList()): Harness {
        val server = Server()
        val reported = ArrayList<List<Found>>()
        val detector = VideoDetector(
            verifier = server.verifier,
            scope = this,
            clock = { testScheduler.currentTime * 1_000_000L },
            retryDelaysMs = retries,
        ) { reported += it }
        return Harness(detector, server, reported)
    }

    /** Lets everything due run, then leaves the page (so no waits outlive the test). */
    private fun TestScope.finish(h: Harness) {
        advanceUntilIdle()
        h.detector.clear()
        advanceUntilIdle()
    }

    @Test
    fun whatTheServerSaidIsNoVideoIsNotOfferedForBeingInAPlayer() = runTest {
        val h = harness()
        val url = "https://cdn.example/movie.mp4"
        h.server.fixed[url] = file(80 * mb, video = false)
        h.detector.fromRequest(url, page)
        advanceUntilIdle()
        h.detector.fromRequest(url, page, mediaLoad = true)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), h.urls)
        finish(h)
    }

    @Test
    fun anAnswerThatIsAPlaylistIsReadAsOneAfterTheCheckOfItAsAFile() = runTest {
        val h = harness()
        val url = "https://cdn.example/watch.mp4"
        h.detector.fromRequest(url, page, mediaLoad = true)
        runCurrent()
        assertEquals(listOf(false), h.server.asked.map { it.maybePlaylist })
        h.detector.fromPage(PageReport(PageReport.Kind.MANIFEST, url, page))
        h.server.answer(url, file(2_000, video = false))
        runCurrent()
        assertEquals(listOf(false, true), h.server.asked.map { it.maybePlaylist })
        h.server.answer(url, stream())
        runCurrent()
        assertEquals(listOf(url), h.urls)
        finish(h)
    }

    @Test
    fun aVideoIsOfferedOnlyOnceTheServerSaysItIsOne() = runTest {
        val h = harness()
        h.server.fixed["https://cdn.example/movie.mp4"] = file(80 * mb)
        h.server.fixed["https://cdn.example/page.mp4"] = file(80 * mb, video = false)
        h.detector.fromRequest("https://cdn.example/movie.mp4", page, mediaLoad = true)
        h.detector.fromRequest("https://cdn.example/page.mp4", page, mediaLoad = true)
        assertTrue("nothing before it is checked", h.urls.isEmpty())
        runCurrent()
        assertEquals(listOf("https://cdn.example/movie.mp4"), h.urls)
        assertEquals(80 * mb, h.reported.last().single().details.sizeBytes)
        finish(h)
    }

    @Test
    fun smallFilesAreNeverOffered() = runTest {
        val h = harness()
        h.server.fixed["https://cdn.example/ad.mp4"] = file(300 * 1024)
        h.server.fixed["https://cdn.example/clip.mp4"] = file(3 * mb)
        h.server.fixed["https://cdn.example/preview.mp4"] = file(900 * 1024)
        h.server.fixed["https://cdn.example/icon.mp4"] = file(40 * 1024)
        h.server.fixed["https://cdn.example/unknown.mp4"] = file(null)
        // Fetched by a script: under a megabyte, or of a size nobody tells, it is no video.
        h.detector.fromRequest("https://cdn.example/ad.mp4", page)
        h.detector.fromRequest("https://cdn.example/unknown.mp4", page)
        // Played by a <video> element: the same, a site's hover previews and adverts aren't offered.
        h.detector.fromRequest("https://cdn.example/clip.mp4", page, mediaLoad = true)
        h.detector.fromRequest("https://cdn.example/preview.mp4", page, mediaLoad = true)
        h.detector.fromRequest("https://cdn.example/icon.mp4", page, mediaLoad = true)
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.example/clip.mp4"), h.urls)
        finish(h)
    }

    @Test
    fun aStreamsPiecesAreNeverOffered() = runTest {
        val h = harness()
        h.server.fixed["https://cdn.example/v/720/seg-1.mp4"] = file(3 * mb)
        h.server.fixed["https://cdn.example/v/720/part9.mp4"] = file(3 * mb)
        h.detector.fromRequest(master, page)
        // The player fetches its first pieces while the app still reads the playlists.
        h.detector.fromRequest("https://cdn.example/v/720/init.mp4", page)
        h.detector.fromRequest("https://cdn.example/v/720/seg-1.mp4", page)
        advanceTimeBy(5_000)
        assertEquals("only the playlist is read while it is being read", listOf(master), h.server.asked.map { it.url })
        h.server.answer(master, stream(high, low, "https://cdn.example/v/720/init.mp4", "https://cdn.example/v/720/seg-1.mp4"))
        advanceUntilIdle()
        assertEquals(listOf(master), h.urls)
        // More pieces from that folder are never checked, whatever their names.
        h.detector.fromRequest("https://cdn.example/v/720/part9.mp4", page)
        advanceUntilIdle()
        assertEquals(listOf(master), h.server.asked.map { it.url })
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    @Test
    fun piecesAreKnownByTheirNamesAndByNumberedSeries() = runTest {
        val h = harness()
        listOf(1, 2, 3).forEach { h.server.fixed["https://cdn.example/x/clip_00$it.mp4"] = file(2 * mb) }
        h.detector.fromRequest("https://cdn.example/x/init-0.mp4", page)
        h.detector.fromRequest("https://cdn.example/x/chunk_12.mp4", page)
        listOf(1, 2, 3).forEach { h.detector.fromRequest("https://cdn.example/x/clip_00$it.mp4", page) }
        advanceUntilIdle()
        assertTrue(h.urls.isEmpty())
        assertTrue("pieces by name are never asked about", h.server.asked.none { "init" in it.url || "chunk" in it.url })
        finish(h)
    }

    @Test
    fun aPageNamingAVideoIsCheckedAndTheBiggestComesFirst() = runTest {
        val h = harness()
        h.server.fixed["https://cdn.example/trailer.mp4"] = file(8 * mb)
        h.server.fixed["https://cdn.example/full.mp4"] = file(700 * mb)
        h.server.fixed["https://cdn.example/thumb.mp4"] = file(200 * 1024)
        h.detector.fromScan(
            VideoSources.PageScan(null, emptyList(), named = listOf("https://cdn.example/trailer.mp4", "https://cdn.example/full.mp4", "https://cdn.example/thumb.mp4")),
            page,
        )
        advanceUntilIdle()
        assertEquals(setOf("https://cdn.example/trailer.mp4", "https://cdn.example/full.mp4"), h.urls.toSet())
        val details = h.reported.last().associate { it.video.url to it.details }
        assertEquals(
            listOf("https://cdn.example/full.mp4", "https://cdn.example/trailer.mp4"),
            PageVideos.of(h.reported.last().map { it.video }, details) { null }.map { it.id },
        )
        finish(h)
    }

    @Test
    fun anAddressChangedInPlaceTakesTheOldVideosAwayOnceItHasItsOwn() = runTest {
        val h = harness()
        val first = "https://cdn.example/first.mp4"
        val second = "https://cdn.example/second.mp4"
        val beside = "https://cdn.example/beside.mp4"
        for (url in listOf(first, second, beside)) h.server.fixed[url] = file(20 * mb)
        fun scan(vararg urls: String) = h.detector.fromScan(VideoSources.PageScan(null, urls.toList()), page)
        h.detector.fromRequest(first, page, mediaLoad = true)
        scan(first, beside)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(setOf(first, beside), h.urls.toSet())

        // The page only noted something in its address: nothing new, so nothing goes.
        h.detector.moved()
        advanceTimeBy(1_000)
        scan(first, beside)
        runCurrent()
        assertEquals(setOf(first, beside), h.urls.toSet())

        // Another video, in place: what the page no longer has goes, what it still shows stays.
        h.detector.fromRequest(second, page, mediaLoad = true)
        runCurrent()
        assertEquals(setOf(first, beside, second), h.urls.toSet())
        advanceTimeBy(1_000)
        scan(second, beside)
        runCurrent()
        assertEquals(setOf(beside, second), h.urls.toSet())

        // Back to the first: found anew.
        h.detector.moved()
        advanceTimeBy(1_000)
        h.detector.fromRequest(first, page, mediaLoad = true)
        scan(first)
        runCurrent()
        assertEquals(setOf(first), h.urls.toSet())
        finish(h)
    }

    @Test
    fun aStreamStillPlayingStaysWhenTheAddressChanges() = runTest {
        val h = harness()
        h.server.fixed[master] = stream(low, "$low.1.ts")
        h.detector.fromRequest(master, page)
        runCurrent()
        h.detector.moved()
        advanceTimeBy(1_000)
        // Its pieces are still asked for, while a preview beside it is loaded.
        h.detector.fromRequest("$low.1.ts", page)
        h.server.fixed["https://cdn.example/preview.mp4"] = file(3 * mb)
        h.detector.fromRequest("https://cdn.example/preview.mp4", page, mediaLoad = true)
        h.detector.fromScan(VideoSources.PageScan(null, emptyList()), page)
        runCurrent()
        assertEquals(setOf(master, "https://cdn.example/preview.mp4"), h.urls.toSet())
        finish(h)
    }

    @Test
    fun theQualitiesOfAStreamStayItsOwnWhicheverAnswersFirst() = runTest {
        val h = harness()
        h.detector.fromRequest(master, page)
        h.detector.fromRequest(low, page)
        runCurrent()
        // The quality answers first: offered on its own for now...
        h.server.answer(low, stream("$low.1.ts", bytes = 10 * mb))
        runCurrent()
        assertEquals(listOf(low), h.urls)
        // ...until its master says it is one of its own.
        h.server.answer(master, stream(low, high, "$low.1.ts", "$high.1.ts"))
        runCurrent()
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    @Test
    fun anUnusableStreamIsNotOfferedAndNeitherAreItsQualities() = runTest {
        val h = harness()
        h.server.fixed[master] = Verdict.NotVideo(setOf(low))
        h.detector.fromRequest(master, page)
        advanceUntilIdle()
        h.detector.fromRequest(low, page)
        advanceUntilIdle()
        assertTrue(h.urls.isEmpty())
        assertEquals(listOf(master), h.server.asked.map { it.url })
        finish(h)
    }

    @Test
    fun aRefusedStreamInThePlayerSaysWhy() = runTest {
        val h = harness()
        h.server.fixed[master] = Verdict.NotVideo(setOf(low), StreamRefusal.LIVE)
        // Only named by the page: nobody watches it.
        h.detector.fromScan(VideoSources.PageScan(null, listOf(master)), page)
        runCurrent()
        assertNull(h.detector.activity().refusal)
        // Its player asks for it, then for its pieces.
        h.detector.fromRequest(low, page)
        runCurrent()
        assertEquals(StreamRefusal.LIVE, h.detector.activity().refusal)
        assertTrue(h.urls.isEmpty())
        // Another video plays now.
        advanceTimeBy(1_000)
        val film = "https://cdn.example/film.mp4"
        h.server.fixed[film] = file(30 * mb)
        h.detector.fromRequest(film, page, mediaLoad = true)
        runCurrent()
        assertNull(h.detector.activity().refusal)
        assertEquals(film, h.detector.activity().active)
        finish(h)
    }

    @Test
    fun aBroadcastThatIsOverCanBeSavedAfterLookingAgain() = runTest {
        val h = harness()
        h.server.fixed[master] = Verdict.NotVideo(refusal = StreamRefusal.LIVE)
        h.detector.fromRequest(master, page)
        runCurrent()
        assertEquals(StreamRefusal.LIVE, h.detector.activity().refusal)
        h.server.fixed[master] = stream(low, "$low.1.ts")
        h.detector.retryRefused()
        runCurrent()
        assertNull(h.detector.activity().refusal)
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    @Test
    fun goingOnInPlaceToAPageWithoutAVideoLeavesTheRefusedOneBehind() = runTest {
        val h = harness()
        h.server.fixed[master] = Verdict.NotVideo(refusal = StreamRefusal.PROTECTED)
        h.detector.fromRequest(master, page)
        runCurrent()
        advanceTimeBy(1_000)
        h.detector.moved()
        assertEquals(StreamRefusal.PROTECTED, h.detector.activity().refusal)
        h.detector.fromScan(VideoSources.PageScan(null, emptyList()), page)
        assertNull(h.detector.activity().refusal)
        finish(h)
    }

    @Test
    fun aFailedCheckIsTriedAgainByItselfAndOnTheButton() = runTest {
        val h = harness(retries = listOf(2_000L))
        h.detector.fromRequest(master, page)
        runCurrent()
        h.server.answer(master, Verdict.Failed)
        runCurrent()
        assertEquals(1, h.server.asked.size)
        advanceTimeBy(2_001)
        assertEquals("tried again by itself", 2, h.server.asked.size)
        h.server.answer(master, Verdict.Failed)
        advanceTimeBy(60_000)
        assertEquals("no more by itself", 2, h.server.asked.size)
        h.detector.retryFailed()
        runCurrent()
        assertEquals("the button tries again", 3, h.server.asked.size)
        h.server.answer(master, stream())
        runCurrent()
        assertEquals(listOf(master), h.urls)
        h.detector.retryFailed()
        runCurrent()
        assertEquals(3, h.server.asked.size)
        finish(h)
    }

    @Test
    fun aVideoElementsFileIsOfferedEvenWhenItCantBeChecked() = runTest {
        val h = harness()
        h.server.fixed["https://cdn.example/v/720"] = Verdict.Failed
        h.server.fixed["https://cdn.example/other.mp4"] = Verdict.Failed
        h.detector.fromRequest("https://cdn.example/v/720", page, mediaLoad = true)
        h.detector.fromRequest("https://cdn.example/other.mp4", page)
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.example/v/720"), h.urls)
        assertTrue(h.reported.last().single().details.failed)
        finish(h)
    }

    @Test
    fun aBusyPageHasEverythingCheckedInTimeNothingDropped() = runTest {
        val h = harness()
        repeat(80) { h.server.fixed["https://cdn.example/m$it/movie.mp4"] = file(5 * mb) }
        repeat(80) { h.detector.fromRequest("https://cdn.example/m$it/movie.mp4", page, mediaLoad = true) }
        advanceTimeBy(1_000)
        assertEquals("a minute's budget at most", VideoDetector.BUDGET, h.server.asked.size)
        advanceTimeBy(61_000)
        assertEquals(80, h.server.asked.size)
        assertEquals(VideoDetector.MAX_OFFERED, h.urls.size)
        finish(h)
    }

    @Test
    fun aFileAskedForInPartsIsOneVideo() = runTest {
        val h = harness()
        h.server.fixed["https://video.example/v.mp4?id=1"] = file(90 * mb)
        h.detector.fromRequest("https://video.example/v.mp4?id=1&bytestart=0&byteend=999", page)
        h.detector.fromRequest("https://video.example/v.mp4?id=1&bytestart=1000&byteend=1999", page)
        advanceUntilIdle()
        assertEquals(listOf("https://video.example/v.mp4?id=1"), h.urls)
        assertEquals(1, h.server.asked.size)
        assertEquals("https://cdn.example/a.mp4?x=1", VideoDetector.keyOf("https://cdn.example/a.mp4?x=1&range=0-1023#t=5"))
        assertEquals("https://cdn.example/a.mp4?range=all", VideoDetector.keyOf("https://cdn.example/a.mp4?range=all"))
        finish(h)
    }

    @Test
    fun thePagesOwnAnswersSayWhatIsAPieceWithoutAsking() = runTest {
        val h = harness()
        h.server.fixed["https://cdn.example/big.mp4"] = file(40 * mb)
        // A whole answer of 600 KB: a piece. A byte range of a file: the file is checked.
        h.detector.fromPage(PageReport(PageReport.Kind.MEDIA, "https://cdn.example/small.mp4", page, "video/mp4", 600_000, 200))
        h.detector.fromPage(PageReport(PageReport.Kind.MEDIA, "https://cdn.example/big.mp4", page, "video/mp4", 65_536, 206, ranged = true))
        // A sound track's pieces never.
        h.detector.fromPage(PageReport(PageReport.Kind.MEDIA, "https://cdn.example/a/1.m4s", page, "audio/mp4", 65_536, 200))
        advanceUntilIdle()
        assertEquals(listOf("https://cdn.example/big.mp4"), h.server.asked.map { it.url })
        assertEquals(listOf("https://cdn.example/big.mp4"), h.urls)
        finish(h)
    }

    @Test
    fun aManifestThePlayerGotIsReadWhateverItsAddress() = runTest {
        val h = harness()
        h.server.fixed["https://api.example/v1/media/42"] = stream()
        h.detector.fromPage(PageReport(PageReport.Kind.MANIFEST, "https://api.example/v1/media/42", page))
        // An address inside the player's settings: the page names it.
        h.server.fixed["https://cdn.example/progressive/1080.mp4"] = file(300 * mb)
        h.detector.fromPage(PageReport(PageReport.Kind.LINK, "https://cdn.example/progressive/1080.mp4", page))
        advanceUntilIdle()
        assertEquals(setOf("https://api.example/v1/media/42", "https://cdn.example/progressive/1080.mp4"), h.urls.toSet())
        assertTrue(h.server.asked.first { it.url.endsWith("42") }.maybePlaylist)
        finish(h)
    }

    @Test
    fun aNewPageStartsFromNothingButKeepsWhatItsOwnRequestsFound() = runTest {
        val h = harness()
        h.server.fixed["https://old.example/old.mp4"] = file(10 * mb)
        h.server.fixed["https://new.example/new.mp4"] = file(10 * mb)
        h.detector.fromRequest("https://old.example/old.mp4", page, mediaLoad = true)
        advanceUntilIdle()
        advanceTimeBy(1_000)
        h.detector.mainFrameRequested()
        h.detector.fromRequest("https://new.example/new.mp4", page, mediaLoad = true)
        advanceTimeBy(10)
        // The WebView says the page started a little later.
        h.detector.reset()
        advanceUntilIdle()
        assertEquals(listOf("https://new.example/new.mp4"), h.urls)
        h.detector.clear()
        assertTrue(h.urls.isEmpty())
        finish(h)
    }

    @Test
    fun anAnswerForAPageThatWasLeftIsDropped() = runTest {
        val h = harness()
        h.detector.fromRequest(master, page)
        runCurrent()
        h.detector.clear()
        h.server.answer(master, stream())
        advanceUntilIdle()
        assertTrue(h.urls.isEmpty())
        finish(h)
    }

    @Test
    fun theSheetIsToldWhileAddressesAreChecked() = runTest {
        val h = harness()
        assertFalse(h.detector.isReading())
        h.detector.fromRequest(master, page)
        assertTrue(h.detector.isReading())
        runCurrent()
        h.server.answer(master, stream())
        runCurrent()
        assertFalse(h.detector.isReading())
        finish(h)
    }

    @Test
    fun theStreamsPlayerIsOnTheQualityWhosePiecesItAskedForLast() = runTest {
        val h = harness()
        h.detector.fromRequest(master, page)
        runCurrent()
        h.server.answer(master, stream(low, high, "$low.1.ts", "$high.1.ts", qualityOf = mapOf("$low.1.ts" to low, "$high.1.ts" to high)))
        runCurrent()
        assertEquals(master, h.detector.activity().active)
        h.detector.fromRequest("$high.1.ts", page)
        assertEquals(high, h.detector.activity().variants[master])
        h.detector.fromRequest("$low.1.ts", page)
        assertEquals(low, h.detector.activity().variants[master])
        finish(h)
    }

    @Test
    fun theFileAPlayerLoadedLastIsTheOneInIt() = runTest {
        val h = harness()
        h.server.fixed["https://cdn.example/360.mp4"] = file(10 * mb)
        h.server.fixed["https://cdn.example/720.mp4"] = file(30 * mb)
        h.detector.fromRequest("https://cdn.example/360.mp4", page, mediaLoad = true)
        h.detector.fromRequest("https://cdn.example/720.mp4", page, mediaLoad = true)
        advanceUntilIdle()
        assertEquals("https://cdn.example/720.mp4", h.detector.activity().active)
        h.detector.fromRequest("https://cdn.example/360.mp4", page, mediaLoad = true)
        assertEquals("https://cdn.example/360.mp4", h.detector.activity().active)
        h.detector.clear()
        assertNull(h.detector.activity().active)
        finish(h)
    }

    @Test
    fun pieceNamesAndSeries() {
        listOf("init.mp4", "init-v1.mp4", "seg-12.mp4", "segment_3.mp4", "chunk-stream0-00001.mp4", "video_frag5.mp4", "720p-init.mp4")
            .forEach { assertTrue(it, VideoSources.looksLikePiece("https://cdn.example/a/$it")) }
        listOf("movie.mp4", "seagull.mp4", "fragrance-ad.mp4", "initial-d.mp4", "segway.mp4")
            .forEach { assertFalse(it, VideoSources.looksLikePiece("https://cdn.example/a/$it")) }
        assertEquals("https://cdn.example:443/a/clip_#.mp4", VideoDetector.seriesOf("https://cdn.example/a/clip_007.mp4"))
        assertNull(VideoDetector.seriesOf("https://cdn.example/a/movie.mp4"))
    }

    @Test
    fun theHooksReportsAreRead() {
        assertEquals(
            PageReport(PageReport.Kind.MEDIA, "https://cdn.example/a.mp4", "https://site.example/", "video/mp4", 1234, 206, ranged = true),
            PageReport.parse("""{"k":"v","u":"https://cdn.example/a.mp4","p":"https://site.example/","t":"video/mp4","n":1234,"s":206,"r":1}"""),
        )
        assertEquals(PageReport.Kind.MANIFEST, PageReport.parse("""{"k":"m","u":"https://cdn.example/x"}""")?.kind)
        assertNull(PageReport.parse("""{"k":"m","u":"javascript:alert(1)"}"""))
        assertNull(PageReport.parse("https://cdn.example/x"))
        assertNull(PageReport.parse("""{"k":"z","u":"https://cdn.example/x"}"""))
    }

    @Test
    fun theScanReadsWhatThePageNames() {
        val inner = """{"t":"A film","v":["https://cdn.example/a.mp4"],"s":["https://cdn.example/play/7"],"m":["https://cdn.example/og.mp4"],"n":1}"""
        val scan = VideoSources.readScan(kotlinx.serialization.json.JsonPrimitive(inner).toString())
        assertEquals(listOf("https://cdn.example/a.mp4"), scan.urls)
        assertEquals(listOf("https://cdn.example/play/7"), scan.streams)
        assertEquals(listOf("https://cdn.example/og.mp4"), scan.named)
    }

    @Test
    fun aFileOnlyLinkedToIsAskedAboutAsSuchUntilItPlays() = runTest {
        val h = harness()
        val link = "https://cdn.example/get/film.mp4"
        h.server.fixed[link] = file(700 * mb)
        h.detector.fromScan(VideoSources.PageScan(null, emptyList(), linked = listOf(link)), page)
        advanceUntilIdle()
        assertEquals(listOf(Strength.LINKED), h.server.asked.map { it.strength })
        assertEquals(listOf(link), h.urls)
        assertTrue(h.detector.isOnlyLinked(link))
        h.detector.fromScan(VideoSources.PageScan(null, listOf(link)), page)
        assertFalse(h.detector.isOnlyLinked(link))
        finish(h)
    }

    @Test
    fun aShortVideoIsOfferedOnceTheUserLooksAgain() = runTest {
        val h = harness()
        val clip = "https://cdn.example/clip.mp4"
        val icon = "https://cdn.example/icon.mp4"
        val named = "https://cdn.example/preview.mp4"
        h.server.fixed[clip] = file(300 * 1024)
        h.server.fixed[icon] = file(9 * 1024)
        h.server.fixed[named] = file(300 * 1024)
        h.detector.fromScan(VideoSources.PageScan(null, listOf(clip, icon), named = listOf(named)), page)
        advanceUntilIdle()
        assertTrue(h.urls.isEmpty())
        h.detector.includeSmall()
        advanceUntilIdle()
        assertEquals(listOf(clip), h.urls)
        h.detector.clear()
        assertEquals("only on that page", VideoDetector.MIN_BYTES, h.detector.least)
        finish(h)
    }

    @Test
    fun lookingAgainBesideAFilmLeavesTheShortOnesOut() = runTest {
        val h = harness()
        val film = "https://cdn.example/film.mp4"
        val advert = "https://cdn.example/advert.mp4"
        h.server.fixed[film] = file(700 * mb)
        h.server.fixed[advert] = file(300 * 1024)
        h.detector.fromScan(VideoSources.PageScan(null, listOf(film, advert)), page)
        advanceUntilIdle()
        h.detector.includeSmall()
        advanceUntilIdle()
        assertEquals(listOf(film), h.urls)
        finish(h)
    }

    @Test
    fun theHooksTextsAreReadWhole() {
        val long = "#EXTM3U\\n" + "https://cdn.example/1.ts\\n".repeat(1000)
        val read = PageReport.parse("""{"k":"t","u":"blob:https://site.example/1","x":"$long","p":"https://site.example/"}""")
        assertEquals(PageReport.Kind.TEXT, read?.kind)
        assertEquals("blob:https://site.example/1", read?.url)
        assertEquals(1001, read?.text?.trimEnd()?.lines()?.size)
        assertEquals("a=1", PageReport.parse("""{"k":"f","u":"https://site.example/get","x":"a=1"}""")?.text)
        assertNull("only a text may be long", PageReport.parse("""{"k":"u","u":"https://site.example/","x":"$long"}"""))
        assertNull(PageReport.parse("""{"k":"f","u":"javascript:x","x":"a=1"}"""))
    }

    @Test
    fun aPlayingVideoIsOfferedOnceEveryTryHasFailed() = runTest {
        val h = harness(retries = listOf(2_000L, 6_000L))
        val video = "https://cdn.example/v/720"
        h.server.fixed[video] = Verdict.Failed
        h.detector.fromRequest(video, page, mediaLoad = true)
        advanceTimeBy(60_000)
        assertEquals("the first try and both later ones", 3, h.server.asked.size)
        assertEquals(listOf(video), h.urls)
        assertTrue(h.reported.last().single().details.failed)
        finish(h)
    }

    @Test
    fun aFileThatCouldntBeCheckedIsOfferedOnceAVideoElementPlaysIt() = runTest {
        val h = harness()
        val video = "https://cdn.example/other.mp4"
        h.server.fixed[video] = Verdict.Failed
        h.detector.fromRequest(video, page)
        advanceUntilIdle()
        assertTrue(h.urls.isEmpty())
        h.detector.fromScan(VideoSources.PageScan(null, listOf(video)), page)
        advanceUntilIdle()
        assertEquals(listOf(video), h.urls)
        finish(h)
    }

    /** Many slow adverts at once, then the video: it is checked while they still are. */
    @Test
    fun slowAdvertsDontHoldUpTheVideo() = runTest {
        val h = harness()
        repeat(VideoDetector.MAX_CHECKING) { h.detector.fromRequest("https://ads$it.example/ad.m3u8", page) }
        h.server.fixed[master] = stream(high, low)
        h.detector.fromRequest(master, page)
        runCurrent()
        assertEquals(emptyList<String>(), h.urls)
        advanceTimeBy(VideoDetector.SLOW_NS / 1_000_000 + 1)
        runCurrent()
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    @Test
    fun aCheckThatNeverAnswersIsGivenUp() = runTest {
        val h = harness()
        h.detector.fromRequest(master, page)
        advanceTimeBy(VideoDetector.CHECK_MS + 1)
        runCurrent()
        assertFalse(h.detector.isReading())
        // Its answer comes when it is asked again.
        h.server.fixed[master] = stream(high, low)
        h.detector.retryFailed()
        runCurrent()
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    /** An advert that names a new address every few seconds: the button doesn't go on turning. */
    @Test
    fun readingIsNotSaidToGoOnForEver() = runTest {
        val h = harness()
        repeat(10) {
            h.detector.fromRequest("https://ads.example/live.m3u8?t=$it", page)
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(it * 2 + 2 < 10, h.detector.isReading())
        }
        h.server.fixed[master] = stream(high, low)
        h.detector.fromRequest(master, page)
        runCurrent()
        assertEquals(listOf(master), h.urls)
        // Asked by the user, it is said again.
        h.detector.retryFailed()
        assertTrue(h.detector.isReading())
        finish(h)
    }

    /** A video that couldn't be checked stays on the button while it is checked again. */
    @Test
    fun anOfferedVideoStaysWhileItIsCheckedAgain() = runTest {
        val clip = "https://cdn.example/clip.mp4"
        val h = harness()
        h.server.fixed[clip] = Verdict.Failed
        h.detector.fromRequest(clip, page, mediaLoad = true)
        runCurrent()
        assertEquals(listOf(clip), h.urls)
        h.server.fixed.remove(clip)
        h.detector.retryFailed()
        runCurrent()
        assertEquals(listOf(clip), h.urls)
        h.server.answer(clip, file(80 * mb))
        runCurrent()
        assertEquals(listOf(clip), h.urls)
        assertTrue(h.reported.none { it.isEmpty() })
        finish(h)
    }

    /** The page changes its address as an advert starts: the video under it is back as soon as it plays. */
    @Test
    fun theVideoComesBackAfterAnAdvert() = runTest {
        val advert = "https://ads.example/advert.mp4"
        val piece = "https://cdn.example/v/720/7.ts"
        val h = harness()
        h.server.fixed[master] = stream(high, low, piece)
        h.server.fixed[advert] = file(5 * mb)
        h.detector.fromRequest(master, page)
        advanceTimeBy(1_000)
        h.detector.moved()
        advanceTimeBy(1_000)
        h.detector.fromScan(VideoSources.PageScan(null, listOf(advert), videoCount = 1), page)
        h.detector.fromRequest(advert, page, mediaLoad = true)
        advanceTimeBy(1_000)
        h.detector.fromScan(VideoSources.PageScan(null, listOf(advert), videoCount = 1), page)
        h.detector.fromRequest(piece, page)
        runCurrent()
        assertTrue(master in h.urls)
        assertEquals(master, h.detector.activity().active)
        finish(h)
    }

    /** One ad server's many hanging addresses take only their share: the video on another is checked at once. */
    @Test
    fun oneSitesSlowAdvertsLeaveRoomForAnother() = runTest {
        val h = harness()
        repeat(40) { h.detector.fromRequest("https://ads.example/$it/ad.m3u8", page) }
        h.server.fixed[master] = stream(high, low)
        h.detector.fromRequest(master, page)
        runCurrent()
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    /** All places taken by servers that never answer: the one that has taken longest goes. */
    @Test
    fun aFullHouseOfHangingChecksStillLetsAVideoIn() = runTest {
        val h = harness()
        repeat(40) { h.detector.fromRequest("https://ads$it.example/ad.m3u8", page) }
        advanceTimeBy(7_000)
        h.server.fixed[master] = stream(high, low)
        h.detector.fromRequest(master, page)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(h.server.asked.size > VideoDetector.MAX_RUNNING)
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    /** Adverts have used up the minute's checks: a video of another kind or place needn't wait for the next. */
    @Test
    fun aFloodOfAdvertsLeavesChecksForTheVideo() = runTest {
        val h = harness()
        repeat(100) {
            val advert = "https://cdn.example/ads$it/a.mp4"
            h.server.fixed[advert] = file(200 * 1024)
            h.detector.fromRequest(advert, page, mediaLoad = true)
        }
        advanceTimeBy(1_000)
        assertEquals(VideoDetector.BUDGET, h.server.asked.size)
        h.server.fixed[master] = stream(high, low)
        h.detector.fromRequest(master, page)
        val film = "https://films.example/film.mp4"
        h.server.fixed[film] = file(80 * mb)
        h.detector.fromRequest(film, page, mediaLoad = true)
        runCurrent()
        assertEquals(setOf(master, film), h.urls.toSet())
        finish(h)
    }

    /** What an ad server names is an advert, whichever of the two is heard first, and the film stays the one in the player. */
    @Test
    fun anAdServersVideoIsNeverOffered() = runTest {
        val h = harness()
        val known = "https://ads.example/known.mp4"
        val late = "https://ads.example/late.mp4"
        val stream = "https://ads.example/ad.m3u8"
        val piece = "https://ads.example/ad/360.m3u8"
        h.server.fixed[master] = stream(high, low)
        h.server.fixed[late] = file(20 * mb)
        h.server.fixed[stream] = stream(piece)
        h.detector.fromRequest(master, page)
        runCurrent()
        advanceTimeBy(1_000)
        fun advert(url: String) = h.detector.fromPage(PageReport(PageReport.Kind.ADVERT, url, page))
        advert(known)
        h.detector.fromRequest(known, page, mediaLoad = true)
        h.detector.fromScan(VideoSources.PageScan(null, listOf(known)), page)
        advert(stream)
        h.detector.fromRequest(stream, page)
        assertFalse("an advert is nothing to wait for", h.detector.isReading())
        runCurrent()
        h.detector.fromRequest(piece, page)
        runCurrent()
        assertEquals(listOf(master), h.urls)
        assertEquals(master, h.detector.activity().active)
        assertEquals(listOf(master, stream), h.server.asked.map { it.url })
        // Played before the ad server's answer was heard.
        advanceTimeBy(1_000)
        h.detector.fromRequest(late, page, mediaLoad = true)
        runCurrent()
        assertEquals(late, h.detector.activity().active)
        advert(late)
        assertEquals(listOf(master), h.urls)
        assertEquals(master, h.detector.activity().active)
        h.detector.includeSmall()
        advanceUntilIdle()
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    /** The button needn't wait for all a stream's qualities, nor lose the video when the rest never comes. */
    @Test
    fun aVideoIsOfferedAsSoonAsItIsKnownToBeOne() = runTest {
        val h = harness()
        val piece = "https://cdn.example/v/360/part.mp4"
        h.server.early[master] = stream(high, low)
        h.detector.fromRequest(master, page)
        runCurrent()
        assertEquals(listOf(master), h.urls)
        assertEquals(master, h.detector.activity().active)
        h.server.answer(master, stream(high, low, piece, bytes = 70 * mb))
        runCurrent()
        assertEquals(70 * mb, h.reported.last().single().details.sizeBytes)

        val other = "https://cdn.example/w/master.m3u8"
        h.server.early[other] = stream()
        h.detector.fromRequest(other, page)
        advanceTimeBy(VideoDetector.CHECK_MS * 2)
        runCurrent()
        assertEquals("asked once", 1, h.server.asked.count { it.url == other })
        assertTrue(other in h.urls)
        assertFalse(h.detector.isReading())
        finish(h)
    }

    /** A quality offered by itself for a moment goes as soon as its stream is known, though its own check goes on. */
    @Test
    fun aQualityBeingCheckedGoesOnceItsStreamIsKnown() = runTest {
        val h = harness()
        h.server.early[low] = stream()
        h.server.fixed[master] = stream(high, low)
        h.detector.fromRequest(low, page)
        runCurrent()
        assertEquals(listOf(low), h.urls)
        h.detector.fromRequest(master, page)
        runCurrent()
        assertEquals(listOf(master), h.urls)
        h.server.answer(low, stream())
        runCurrent()
        assertEquals(listOf(master), h.urls)
        finish(h)
    }

    /** What the last page's slow servers were asked doesn't stand in the way of the next page's video. */
    @Test
    fun aNewPageTakesThePlacesOfTheLastOnesChecks() = runTest {
        val h = harness()
        repeat(VideoDetector.MAX_CHECKING) { h.detector.fromRequest("https://ads$it.example/ad.m3u8", page) }
        runCurrent()
        advanceTimeBy(100)
        h.detector.reset()
        h.server.fixed[master] = stream(high, low)
        h.detector.fromRequest(master, page)
        runCurrent()
        assertEquals(listOf(master), h.urls)
        finish(h)
    }
}
