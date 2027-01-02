package com.tailrace.app.engine.stream

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.FakeDownloadStore
import com.tailrace.app.engine.RetryPolicy
import com.tailrace.app.engine.TempPartFiles
import com.tailrace.app.engine.http.HttpProber
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DashLoaderTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val hls = HlsServer()
    private val loader = StreamLoader(client)
    private val store = FakeDownloadStore()

    @Before
    fun setUp() {
        server.start()
        server.dispatcher = hls
        hls.mount("/t", "dash/tpl", listOf("manifest.mpd", "init-stream0.m4s", "init-stream1.m4s") + (1..3).map { "chunk-stream0-0000$it.m4s" } + (1..4).map { "chunk-stream1-0000$it.m4s" })
        hls.mount("/s", "dash/single", listOf("manifest.mpd", "manifest-stream0.mp4", "manifest-stream1.mp4"))
    }

    @After
    fun tearDown() = server.close()

    private fun url(path: String) = server.url(path).toString()

    @Test
    fun aManifestOffersItsVideoWithTheBestSound() = runBlocking {
        val probe = loader.probe(url("/t/manifest.mpd"), null) as StreamProbe.Success

        val q = probe.info.qualities.single()
        assertEquals("120p", q.label)
        assertEquals(url("/t/manifest.mpd") + "#rep=0", q.videoUrl)
        assertEquals(url("/t/manifest.mpd") + "#rep=1", q.audioUrl)
        assertEquals(6.0, probe.info.durationSec, 0.001)
        assertFalse(probe.info.audioOnly)
        assertTrue(probe.info.fileName.endsWith(".mp4"))
    }

    @Test
    fun theProberCallsAManifestLinkAStream() = runBlocking {
        assertTrue(HttpProber(client).probe(url("/t/manifest.mpd")) is ProbeOutcome.Stream)
    }

    @Test
    fun liveManifestsAndOtherThingsAreSaidSo() = runBlocking {
        hls.put("/live.mpd", """<MPD type="dynamic"><Period/></MPD>""")
        hls.put("/page.mpd", "<html>hi</html>")
        assertEquals(StreamProbe.Refused(StreamRefusal.LIVE), loader.probe(url("/live.mpd"), null))
        assertEquals(StreamProbe.NotAStream, loader.probe(url("/page.mpd"), null))
        assertEquals(StreamProbe.HttpError(404), loader.probe(url("/none.mpd"), null))
    }

    @Test
    fun thePartsOfAManifestAreHiddenFromTheBrowserList() = runBlocking {
        val c = StreamLoader(client).look(url("/t/manifest.mpd"), null).parts

        assertTrue(c.usable)
        assertTrue(url("/t/chunk-stream0-00001.m4s") in c.hide)
        assertTrue(url("/t/init-stream1.m4s") in c.hide)
        assertFalse(url("/t/manifest.mpd") in c.hide)
    }

    /** A player asks for the parts of the quality it is on: they say which one, by the link the sheet knows it by. */
    @Test
    fun aPicturesPartsNameTheirQuality() = runBlocking {
        val c = StreamLoader(client).look(url("/t/manifest.mpd"), null).parts
        val info = (loader.probe(url("/t/manifest.mpd"), null) as StreamProbe.Success).info

        val quality = c.qualityOf.getValue(url("/t/chunk-stream0-00001.m4s"))
        assertTrue(quality in info.qualities.map { it.videoUrl })
        assertFalse("sound parts name no picture quality", url("/t/chunk-stream1-00001.m4s") in c.qualityOf)
    }

    private suspend fun newDash(manifest: String): Long {
        val link = url(manifest)
        return store.insert(
            DownloadEntity(
                url = link,
                fileName = "clip.mp4",
                category = FileCategory.VIDEO,
                status = DownloadStatus.DOWNLOADING,
                connections = 4,
                createdAt = 0,
                folder = "Download",
                kind = DownloadKind.STREAM,
                streamVideoUrl = "$link#rep=0",
                streamAudioUrl = "$link#rep=1",
            ),
        )
    }

    private fun task(id: Long, remux: Remuxer, files: TempPartFiles) = StreamTask(
        id = id,
        store = store,
        client = client,
        loader = loader,
        files = files,
        remuxer = remux,
        retry = RetryPolicy(delaysMs = listOf(10L)),
        flushIntervalMs = 20,
    )

    @Test
    fun aTemplatedManifestIsDownloadedAsTwoTracks() = runBlocking {
        val files = TempPartFiles(temp.newFolder())
        val id = newDash("/t/manifest.mpd")
        val remux = RecordingRemuxer()

        task(id, remux, files).run()

        val inputs = remux.calls.single()
        fun fixture(vararg names: String) = names.map { HlsFixtures.bytes("dash/tpl/$it") }.reduce { a, b -> a + b }
        assertArrayEquals(fixture("init-stream0.m4s", "chunk-stream0-00001.m4s", "chunk-stream0-00002.m4s", "chunk-stream0-00003.m4s"), inputs[0])
        assertArrayEquals(
            fixture("init-stream1.m4s", "chunk-stream1-00001.m4s", "chunk-stream1-00002.m4s", "chunk-stream1-00003.m4s", "chunk-stream1-00004.m4s"),
            inputs[1],
        )
        // The #rep= part of the stored link never goes to the server.
        assertTrue(hls.requests.none { it.contains("rep=") })
    }

    @Test
    fun aManifestWhoseAddressDoesNotEndInMpdIsDownloadedAsDash() = runBlocking {
        // Found by reading it (as a playlist first, then as a manifest), not by its name.
        hls.put("/t/video", HlsFixtures.bytes("dash/tpl/manifest.mpd"))
        val probe = loader.probe(url("/t/video"), null) as StreamProbe.Success
        val q = probe.info.qualities.single()
        assertEquals(url("/t/video") + "#rep=0", q.videoUrl)

        val id = store.insert(
            DownloadEntity(
                url = url("/t/video"),
                fileName = "clip.mp4",
                category = FileCategory.VIDEO,
                status = DownloadStatus.DOWNLOADING,
                connections = 4,
                createdAt = 0,
                folder = "Download",
                kind = DownloadKind.STREAM,
                streamVideoUrl = q.videoUrl,
                streamAudioUrl = q.audioUrl,
            ),
        )
        val remux = RecordingRemuxer()
        task(id, remux, TempPartFiles(temp.newFolder())).run()

        val inputs = remux.calls.single()
        assertEquals(2, inputs.size)
        assertArrayEquals(HlsFixtures.bytes("dash/tpl/init-stream0.m4s"), inputs[0].copyOf(HlsFixtures.bytes("dash/tpl/init-stream0.m4s").size))
    }

    @Test
    fun aSingleFileManifestIsDownloadedByByteRange() = runBlocking {
        val files = TempPartFiles(temp.newFolder())
        val id = newDash("/s/manifest.mpd")
        val remux = RecordingRemuxer()

        task(id, remux, files).run()

        // The ranges cover each file from the first byte to the last: joined, they are the file again.
        val inputs = remux.calls.single()
        assertArrayEquals(HlsFixtures.bytes("dash/single/manifest-stream0.mp4"), inputs[0])
        assertArrayEquals(HlsFixtures.bytes("dash/single/manifest-stream1.mp4"), inputs[1])
    }

    private val big = kotlin.random.Random(3).nextBytes(9 * 1024 * 1024 + 123)

    private fun putBig() {
        hls.put("/b/v.mp4", big)
        hls.put("/b/a.mp4", ByteArray(1000) { 1 })
        hls.put(
            "/b/m.mpd",
            """<MPD type="static" mediaPresentationDuration="PT90S"><Period>
            <AdaptationSet mimeType="video/mp4" codecs="avc1.4d401e"><Representation id="0" bandwidth="9"><BaseURL>v.mp4</BaseURL><SegmentBase indexRange="700-900"/></Representation></AdaptationSet>
            <AdaptationSet mimeType="audio/mp4" codecs="mp4a.40.2"><Representation id="1" bandwidth="1"><BaseURL>a.mp4</BaseURL></Representation></AdaptationSet>
            </Period></MPD>""",
        )
    }

    private suspend fun planOfBig() = loader.plan(url("/b/m.mpd") + "#rep=0", url("/b/m.mpd") + "#rep=1", null)

    /** Runs the download [id] and returns the picture it combined. */
    private suspend fun pictureOf(id: Long, files: TempPartFiles): ByteArray =
        RecordingRemuxer().also { task(id, it, files).run() }.calls.single()[0]

    /** As a pause halfway leaves it: the layout and the sizes, and only the first piece. */
    private suspend fun halfway(files: TempPartFiles): Long {
        val id = newDash("/b/m.mpd")
        val dir = files.streamDir(id).apply { mkdirs() }
        val sizes = mapOf((0 to 0) to big.size.toLong(), (1 to 0) to 1000L)
        PieceSizes.write(dir, sizes)
        StreamLayout.of(planOfBig().inPieces(sizes)).write(dir)
        java.io.File(dir, "t0-0.seg").writeBytes(big.copyOf(4 shl 20))
        return id
    }

    @Test
    fun aQualityInOneBigFileIsFetchedInPieces() = runBlocking {
        putBig()
        val files = TempPartFiles(temp.newFolder())
        val video = planOfBig().inPieces(mapOf((0 to 0) to big.size.toLong())).tracks[0]
        assertEquals(3, video.parts.size)
        assertEquals(90.0, video.durationSec, 0.001)

        assertArrayEquals(big, pictureOf(newDash("/b/m.mpd"), files))
        // Its size, then the three pieces.
        assertEquals(4, hls.requestsFor("/b/v.mp4").size)
    }

    @Test
    fun aServerWithoutRangesGivesTheFileInOneGo() = runBlocking {
        putBig()
        hls.ranges = false
        assertArrayEquals(big, pictureOf(newDash("/b/m.mpd"), TempPartFiles(temp.newFolder())))
        assertEquals(2, hls.requestsFor("/b/v.mp4").size)
    }

    @Test
    fun aHiccupWhileAskingForTheSizeIsTriedAgain() = runBlocking {
        putBig()
        hls.fail("/b/v.mp4", 503, times = 1)
        assertArrayEquals(big, pictureOf(newDash("/b/m.mpd"), TempPartFiles(temp.newFolder())))
        assertEquals("asked twice, then in pieces", 5, hls.requestsFor("/b/v.mp4").size)
    }

    @Test
    fun aResumeFetchesOnlyTheMissingPieces() = runBlocking {
        putBig()
        val files = TempPartFiles(temp.newFolder())
        val id = halfway(files)
        assertArrayEquals(big, pictureOf(id, files))
        assertEquals("the size is known", 2, hls.requestsFor("/b/v.mp4").size)
    }

    /** Another server of the same site may not hand out pieces: the download was laid out in them all the same. */
    @Test
    fun aResumeGoesOnWhenTheServerNoLongerGivesPieces() = runBlocking {
        putBig()
        val files = TempPartFiles(temp.newFolder())
        val id = halfway(files)
        store.update(id) { it.copy(connections = 1) }
        hls.ranges = false
        assertArrayEquals(big, pictureOf(id, files))
        assertEquals("one answer fills both missing pieces", 1, hls.requestsFor("/b/v.mp4").size)
        val row = store.get(id)!!
        assertEquals(big.size + 1000L, row.downloadedBytes)
    }

    /** Asking for the size is only to be quicker: a server that refuses ranges still gives the file. */
    @Test
    fun aServerThatRefusesRangesGivesTheFileInOneGo() = runBlocking {
        for (code in listOf(403, 404, 500)) {
            putBig()
            hls.refuseRanges = code
            assertArrayEquals(big, pictureOf(newDash("/b/m.mpd"), TempPartFiles(temp.newFolder())))
        }
    }

    /** The pieces give the size of the files to the byte: it isn't guessed from the picture's share of the time. */
    @Test
    fun theSizeIsKnownOnceTheFilesAreMeasured() = runBlocking {
        putBig()
        val files = TempPartFiles(temp.newFolder())
        val id = newDash("/b/m.mpd")
        val seen = java.util.concurrent.CopyOnWriteArrayList<Long?>()
        lateinit var task: StreamTask
        task = StreamTask(
            id, store, client, loader, files, RecordingRemuxer(), RetryPolicy(delaysMs = listOf(10L)),
            onProgress = { seen += task.totalBytes },
        )
        task.run()
        assertEquals(setOf<Long?>(big.size + 1000L), seen.toSet())
    }

    /** A server with room for two: the pieces take turns, however long that takes, instead of failing. */
    @Test
    fun piecesWaitForRoomOnTheServer() = runBlocking {
        for (refusal in com.tailrace.app.engine.LimitedServer.Refusal.entries) {
            com.tailrace.app.engine.LimitedServer(big, limit = 2, refusal = refusal, bytesPerSecond = 8_000_000).use { limited ->
                hls.put(
                    "/l/m.mpd",
                    """<MPD type="static" mediaPresentationDuration="PT90S"><Period>
                    <AdaptationSet mimeType="video/mp4" codecs="avc1.4d401e"><Representation id="0" bandwidth="9"><BaseURL>${limited.url("/v.mp4")}</BaseURL></Representation></AdaptationSet>
                    </Period></MPD>""",
                )
                val id = newDash("/l/m.mpd")
                store.update(id) { it.copy(connections = 8, streamAudioUrl = null) }
                assertArrayEquals("$refusal", big, pictureOf(id, TempPartFiles(temp.newFolder())))
            }
        }
    }

    /** As many pieces as before, of another file: they must never be joined to the old ones. */
    @Test
    fun aFileReplacedMeanwhileIsNotMixedWithTheOldOne() = runBlocking {
        putBig()
        val files = TempPartFiles(temp.newFolder())
        val id = halfway(files)
        hls.put("/b/v.mp4", big.copyOf(big.size - 1000))
        val failure = runCatching { pictureOf(id, files) }.exceptionOrNull() as com.tailrace.app.engine.TransferException
        assertEquals(com.tailrace.app.domain.model.DownloadError.FILE_CHANGED, failure.error)
    }

    /** Begun by an early version, with the sound in and the picture under way as one part: it goes on as it began. */
    @Test
    fun aDownloadBegunInOnePieceGoesOnInOnePiece() = runBlocking {
        putBig()
        for (legacy in listOf(false, true)) {
            val files = TempPartFiles(temp.newFolder())
            val id = newDash("/b/m.mpd")
            val dir = files.streamDir(id).apply { mkdirs() }
            // An early version kept only the part counts.
            if (legacy) java.io.File(dir, StreamLayout.LEGACY_PLAN).writeText("1,1") else StreamLayout.of(planOfBig()).write(dir)
            java.io.File(dir, "t1-0.seg").writeBytes(ByteArray(1000) { 1 })
            hls.requests.clear()

            assertArrayEquals(big, pictureOf(id, files))
            assertEquals(1, hls.requestsFor("/b/v.mp4").size)
            assertEquals(0, hls.requestsFor("/b/a.mp4").size)
        }
    }

    @Test
    fun theMainSoundWinsOverADubOfAHigherBitRate() {
        fun sound(id: String, lang: String, rate: Int, extra: String = "") =
            "<AdaptationSet mimeType=\"audio/mp4\" lang=\"$lang\">$extra<Representation id=\"$id\" bandwidth=\"$rate\" codecs=\"mp4a.40.2\"><BaseURL>$id.mp4</BaseURL></Representation></AdaptationSet>"
        fun role(value: String) = "<Role schemeIdUri=\"urn:mpeg:dash:role:2011\" value=\"$value\"/>"
        fun chosen(vararg sounds: String): String? {
            val text = "<MPD type=\"static\" mediaPresentationDuration=\"PT10S\"><Period><AdaptationSet mimeType=\"video/mp4\">" +
                "<Representation id=\"v\" bandwidth=\"9\" codecs=\"avc1.4d401e\"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet>${sounds.joinToString("")}</Period></MPD>"
            val probe = DashLoader(okhttp3.OkHttpClient()).probe(FetchedManifest(200, "https://x.example/m.mpd", text)) as StreamProbe.Success
            return probe.info.qualities.single().audioUrl?.substringAfter("#")
        }
        assertEquals("rep=main", chosen(sound("dub", "fr", 300, role("dub")), sound("main", "en", 100, role("main"))))
        assertEquals("the first language", "rep=hi", chosen(sound("lo", "en", 64), sound("hi", "en", 128), sound("de", "de", 300)))
        assertEquals("rep=en", chosen(sound("ad", "en", 300, "<Accessibility schemeIdUri=\"urn:tva:metadata:cs:AudioPurposeCS:2007\" value=\"1\"/>"), sound("en", "en", 128)))
    }

    /** VP9 can't be put in a file with AAC: that quality would be silent, and as the biggest it would be the one saved. */
    @Test
    fun aQualityThatWouldBeSilentIsNotOfferedBesideOnesWithSound() = runBlocking {
        hls.put(
            "/mix.mpd",
            """<MPD type="static" mediaPresentationDuration="PT10S"><Period>
            <AdaptationSet mimeType="video/webm" codecs="vp9"><Representation id="v4k" bandwidth="9000000" height="2160"><BaseURL>4k.webm</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="video/mp4" codecs="avc1.640028"><Representation id="v1080" bandwidth="4000000" height="1080"><BaseURL>1080.mp4</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="audio/mp4" codecs="mp4a.40.2"><Representation id="a" bandwidth="128000"><BaseURL>a.mp4</BaseURL></Representation></AdaptationSet>
            </Period></MPD>""",
        )
        val info = (loader.probe(url("/mix.mpd"), null) as StreamProbe.Success).info
        assertEquals(listOf(1080), info.qualities.map { it.height })
        assertTrue(info.qualities.all { it.audioUrl != null })
    }
}
