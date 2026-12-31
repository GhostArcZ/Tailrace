package com.tailrace.app.engine.stream

import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.engine.http.HttpProber
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HlsLoaderTest {
    private val server = MockWebServer()
    private val hls = HlsServer()
    private val client = OkHttpClient()
    private val loader = HlsLoader(client)

    @Before
    fun setUp() {
        server.start()
        server.dispatcher = hls
    }

    @After
    fun tearDown() = server.close()

    private fun url(path: String) = server.url(path).toString()

    @Test
    fun aPlaylistTooLargeToReadIsRefusedNotTakenForLive() = runBlocking {
        // Read in part it would have no end marker, which is what a live stream looks like.
        val line = "#EXTINF:2,\nseg.ts\n"
        hls.put("/big/media.m3u8", "#EXTM3U\n" + line.repeat(ManifestFetcher.MAX_BYTES / line.length + 10) + "#EXT-X-ENDLIST\n")
        assertEquals(StreamProbe.Refused(StreamRefusal.UNSUPPORTED), loader.probe(url("/big/media.m3u8"), null))
    }

    @Test
    fun aMasterPlaylistOffersItsQualitiesBestFirst() = runBlocking {
        hls.put(
            "/movie/master.m3u8",
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/media.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080
            high/media.m3u8
            """.trimIndent(),
        )
        hls.put("/movie/high/media.m3u8", HlsFixtures.bytes("ts/media.m3u8"))
        hls.put("/movie/low/media.m3u8", HlsFixtures.bytes("ts/media.m3u8"))

        val probe = loader.probe(url("/movie/master.m3u8"), null) as StreamProbe.Success

        assertEquals(listOf("1080p", "360p"), probe.info.qualities.map { it.label })
        assertEquals(url("/movie/high/media.m3u8"), probe.info.qualities.first().videoUrl)
        assertEquals(6.0, probe.info.durationSec, 0.01)
        assertEquals(3_000_000L / 8 * 6, probe.info.qualities.first().estimatedBytes(probe.info.durationSec))
        assertFalse(probe.info.audioOnly)
        assertEquals("movie.mp4", probe.info.fileName)
    }

    @Test
    fun aVariantWithItsOwnAudioTrackKeepsTheAudioPlaylist() = runBlocking {
        hls.mount("/s", "split", listOf("master.m3u8", "video.m3u8", "audio.m3u8"))

        val probe = loader.probe(url("/s/master.m3u8"), null) as StreamProbe.Success

        val q = probe.info.qualities.single()
        assertEquals(url("/s/video.m3u8"), q.videoUrl)
        assertEquals(url("/s/audio.m3u8"), q.audioUrl)
    }

    @Test
    fun aPlainMediaPlaylistIsOneQuality() = runBlocking {
        hls.mount("/p", "ts", listOf("media.m3u8"))

        val probe = loader.probe(url("/p/media.m3u8"), null) as StreamProbe.Success

        assertEquals(1, probe.info.qualities.size)
        assertEquals(6.0, probe.info.durationSec, 0.01)
    }

    @Test
    fun audioOnlyStreamsAreRecognised() = runBlocking {
        hls.put("/a/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"\nlow.m3u8\n")
        hls.put("/a/low.m3u8", "#EXTM3U\n#EXTINF:10,\na.aac\n#EXT-X-ENDLIST\n")

        val probe = loader.probe(url("/a/master.m3u8"), null) as StreamProbe.Success

        assertTrue(probe.info.audioOnly)
        assertTrue(probe.info.fileName.endsWith(".m4a"))
    }

    @Test
    fun liveProtectedAndOtherThingsAreSaidSo() = runBlocking {
        hls.put("/live.m3u8", "#EXTM3U\n#EXTINF:4,\na.ts\n")
        hls.put("/drm.m3u8", "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n")
        hls.put("/page.html", "<html>hello</html>")
        hls.fail("/down.m3u8", 503)
        hls.put("/down.m3u8", "x")
        hls.put("/gone.m3u8", "x")

        assertEquals(StreamProbe.Refused(StreamRefusal.LIVE), loader.probe(url("/live.m3u8"), null))
        assertEquals(StreamProbe.Refused(StreamRefusal.PROTECTED), loader.probe(url("/drm.m3u8"), null))
        assertEquals(StreamProbe.NotAStream, loader.probe(url("/page.html"), null))
        assertEquals(StreamProbe.HttpError(503), loader.probe(url("/down.m3u8"), null))
        assertEquals(StreamProbe.HttpError(404), loader.probe(url("/nothing.m3u8"), null))
    }

    @Test
    fun linksResolveAgainstWhereARedirectEnded() = runBlocking {
        hls.put("/real/media.m3u8", "#EXTM3U\n#EXTINF:2,\nseg.ts\n#EXT-X-ENDLIST\n")
        val redirecting = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse =
                if (request.url.encodedPath == "/short") {
                    MockResponse.Builder().code(302).addHeader("Location", "/real/media.m3u8").build()
                } else {
                    hls.dispatch(request)
                }
        }
        server.dispatcher = redirecting

        val plan = loader.plan(url("/short"), null, null)

        assertEquals(url("/real/seg.ts"), plan.tracks.single().parts.single().url)
    }

    @Test
    fun thePlayerIsToldWhichFileNameTheLinkImplies() {
        assertEquals("holiday.mp4", HlsLoader.suggestFileName("https://cdn.example.com/v/holiday/index.m3u8"))
        assertEquals("holiday.mp4", HlsLoader.suggestFileName("https://cdn.example.com/holiday.m3u8?token=1"))
        assertEquals("cdn.example.com.mp4", HlsLoader.suggestFileName("https://cdn.example.com/master.m3u8"))
        assertEquals("song.m4a", HlsLoader.suggestFileName("https://cdn.example.com/song/playlist.m3u8", audioOnly = true))
        assertEquals("a_b.mp4", HlsLoader.suggestFileName("https://cdn.example.com/a:b/index.m3u8"))
    }

    @Test
    fun theProberReportsAStreamForAPlaylistLink() = runBlocking {
        hls.mount("/p", "ts", listOf("media.m3u8"))
        hls.put("/p/data.bin", ByteArray(100))

        val prober = HttpProber(client)
        val stream = prober.probe(url("/p/media.m3u8"))
        val file = prober.probe(url("/p/data.bin"))

        assertTrue(stream is ProbeOutcome.Stream)
        assertTrue(file is ProbeOutcome.Success)
        assertTrue(prober.probe(url("/live2.m3u8")).let { it is ProbeOutcome.HttpError && it.code == 404 })
    }

    @Test
    fun aPlaylistLinkThatIsAFileIsDownloadedAsAFile() = runBlocking {
        // Named like a playlist, but it isn't one: nothing to stream.
        hls.put("/odd.m3u8", ByteArray(2000) { 7 })

        val outcome = HttpProber(client).probe(url("/odd.m3u8"))

        assertTrue(outcome is ProbeOutcome.Success)
        assertNull((outcome as ProbeOutcome.Success).result.etag)
    }

    @Test
    fun qualitiesThatCantBeSavedAreLeftOut() = runBlocking {
        hls.put(
            "/c/master.m3u8",
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=3840x2160,CODECS="dvh1.05.06,ec-3"
            dv.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,CODECS="hvc1.2.4.L120,mp4a.40.2"
            hevc.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="avc1.640028,ec-3"
            eac3.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,CODECS="avc1.64001f,mp4a.40.2,wvtt"
            subs.m3u8
            """.trimIndent(),
        )
        for (n in listOf("dv", "hevc", "eac3", "subs")) hls.put("/c/$n.m3u8", HlsFixtures.bytes("ts/media.m3u8"))

        val probe = loader.probe(url("/c/master.m3u8"), null) as StreamProbe.Success

        // Dolby Vision and E-AC-3 are out; HEVC and AAC stay, and a subtitle codec doesn't count against a quality.
        assertEquals(listOf("1080p", "720p"), probe.info.qualities.map { it.label })
        assertEquals(url("/c/hevc.m3u8"), probe.info.qualities.first().videoUrl)
    }

    @Test
    fun nothingThatCanBeSavedIsRefused() = runBlocking {
        hls.put("/n/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000,CODECS=\"dvh1.05.06,ec-3\"\nx.m3u8\n")
        assertEquals(StreamProbe.Refused(StreamRefusal.UNSUPPORTED), loader.probe(url("/n/master.m3u8"), null))
    }

    @Test
    fun qualitiesWithTheSameHeightAreToldApartByBitRate() = runBlocking {
        hls.put(
            "/l/master.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080\na.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080\nb.m3u8\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=640x360\nc.m3u8\n",
        )
        for (n in listOf("a", "b", "c")) hls.put("/l/$n.m3u8", HlsFixtures.bytes("ts/media.m3u8"))

        val probe = loader.probe(url("/l/master.m3u8"), null) as StreamProbe.Success

        assertEquals(listOf("1080p · 6.0 Mbps", "1080p · 3.0 Mbps", "360p"), probe.info.qualities.map { it.label })
    }

    @Test
    fun aHighFrameRateIsPartOfTheLabel() = runBlocking {
        hls.put(
            "/f/master.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1280x720,FRAME-RATE=60.000\na.m3u8\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,FRAME-RATE=30.000\nb.m3u8\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,FRAME-RATE=59.940\nc.m3u8\n",
        )
        for (n in listOf("a", "b", "c")) hls.put("/f/$n.m3u8", HlsFixtures.bytes("ts/media.m3u8"))

        val probe = loader.probe(url("/f/master.m3u8"), null) as StreamProbe.Success

        // 60 and 59.94 both read 60, so those two are told apart by bit rate; beside them the 30 fps one says so too.
        assertEquals(listOf("720p60 · 4.5 Mbps", "720p60 · 2.5 Mbps", "720p30"), probe.info.qualities.map { it.label })
    }

    @Test
    fun aFrameRateOnlyTheNameTellsAndTheKindOfPicture() = runBlocking {
        hls.put(
            "/g/master.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=1920x1080,CODECS=\"avc1.64002a,mp4a.40.2\",VIDEO=\"1080p60\"\na.m3u8\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,CODECS=\"hvc1.1.6.L123.B0,mp4a.40.2\",VIDEO=\"1080p60\"\nb.m3u8\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080,CODECS=\"avc1.640028,mp4a.40.2\"\n1080p30/c.m3u8?t=720p60\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\nd.m3u8\n",
        )
        for (n in listOf("a", "b", "1080p30/c", "d")) hls.put("/g/$n.m3u8", HlsFixtures.bytes("ts/media.m3u8"))

        val probe = loader.probe(url("/g/master.m3u8"), null) as StreamProbe.Success

        assertEquals(listOf("1080p60 · H.264", "1080p60 · H.265", "1080p30", "720p"), probe.info.qualities.map { it.label })
        assertEquals(listOf("H.264", "H.265", "H.264", null), probe.info.qualities.map { it.codec })
    }

    @Test
    fun theHigherPictureComesFirstThoughItTakesLess() {
        fun quality(height: Int?, rate: Double?, bandwidth: Long, codecs: String?) = StreamQuality("$height/$rate/$bandwidth", "u", null, bandwidth, null, height, codecs, rate)
        val hd = quality(720, 30.0, 3_000_000, "avc1.64001f")
        val av1 = quality(1080, 30.0, 1_600_000, "av01.0.08M.08")
        val smooth = quality(1080, 60.0, 1_500_000, "hvc1.1.6.L123.B0")
        val sound = quality(null, null, 9_000_000, "mp4a.40.2")
        assertEquals(listOf(smooth, av1, hd, sound), StreamQualities.bestFirst(listOf(sound, hd, av1, smooth)))
        // One that doesn't say how high it is can't be placed: the bit rate decides.
        val unsaid = quality(null, null, 2_000_000, null)
        assertEquals(listOf(hd, unsaid, av1), StreamQualities.bestFirst(listOf(av1, unsaid, hd)))
    }

    /** A plain media playlist has no bit rate: its size is told from the size of its first and middle parts. */
    @Test
    fun aPlainMediaPlaylistIsAboutAsBigAsItsPartsSay() = runBlocking {
        hls.put("/s/media.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\na.ts\n#EXTINF:2,\nb.ts\n#EXTINF:2,\nc.ts\n#EXT-X-ENDLIST\n")
        hls.put("/s/a.ts", ByteArray(1_000))
        hls.put("/s/b.ts", ByteArray(3_000))
        hls.put("/s/c.ts", ByteArray(2_000))

        val info = (loader.probe(url("/s/media.m3u8"), null) as StreamProbe.Success).info

        // 4,000 bytes in 4 s, over 6 s.
        assertEquals(6_000L, info.approxBytes)
        assertEquals(6_000L, info.shownBytes(info.qualities.single()))
        assertEquals("the parts are asked with HEAD, never read", setOf("/s/media.m3u8", "/s/a.ts", "/s/b.ts"), hls.requests.toSet())
    }

    @Test
    fun aPlaylistOfByteRangesIsAsBigAsTheyAddUpTo() = runBlocking {
        hls.put("/r/media.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\n#EXT-X-BYTERANGE:1500@0\nall.ts\n#EXTINF:2,\n#EXT-X-BYTERANGE:2500\nall.ts\n#EXT-X-ENDLIST\n")
        hls.put("/r/all.ts", ByteArray(4_000))

        val info = (loader.probe(url("/r/media.m3u8"), null) as StreamProbe.Success).info

        assertEquals(4_000L, info.approxBytes)
        assertEquals(listOf("/r/media.m3u8"), hls.requests.toList())
    }

    @Test
    fun aServerThatWontSayHowBigPartsAreLeavesTheSizeUnknown() = runBlocking {
        hls.put("/n/media.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST\n")
        hls.put("/n/a.ts", ByteArray(1_000))
        hls.fail("/n/a.ts", 405)

        val info = (loader.probe(url("/n/media.m3u8"), null) as StreamProbe.Success).info

        assertNull(info.approxBytes)
        assertNull(info.shownBytes(info.qualities.single()))
    }

    /** A master says its bit rates: the size comes from them, and the estimate isn't needed. */
    @Test
    fun aMastersSizeComesFromItsBitRate() = runBlocking {
        hls.mount("/m", "ts", listOf("media.m3u8"))
        hls.put("/m/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nmedia.m3u8\n")

        val info = (loader.probe(url("/m/master.m3u8"), null) as StreamProbe.Success).info

        assertNull(info.approxBytes)
        assertEquals(600_000L, info.shownBytes(info.qualities.first()))
    }

    /** Each quality's parts are read with the master, so the page's requests for them say which quality its player is on. */
    @Test
    fun aMastersQualitiesPartsNameTheirQuality() = runBlocking {
        hls.put("/q/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\nhigh.m3u8\n")
        hls.put("/q/low.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\nlow1.ts\n#EXTINF:2,\nlow2.ts\n#EXT-X-ENDLIST\n")
        hls.put("/q/high.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\nhigh1.ts\n#EXTINF:2,\nhigh2.ts\n#EXT-X-ENDLIST\n")

        val c = StreamLoader(client).look(url("/q/master.m3u8"), null).parts

        assertTrue(c.usable)
        assertEquals(url("/q/low.m3u8"), c.qualityOf[url("/q/low2.ts")])
        assertEquals(url("/q/high.m3u8"), c.qualityOf[url("/q/high1.ts")])
        assertTrue("the parts are hidden too", url("/q/low1.ts") in c.hide && url("/q/high.m3u8") in c.hide)
        assertEquals("each quality read once", 1, hls.requestsFor("/q/high.m3u8").size)
    }

    /** A page's stream: known as soon as its best quality is, all of it afterwards, and nothing asked for twice. */
    @Test
    fun aPagesStreamIsReadOnceAndKnownEarly() = runBlocking {
        val media = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\n%s.ts\n#EXT-X-ENDLIST\n"
        hls.put(
            "/q/master.m3u8",
            "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",URI=\"sound.m3u8\"\n" +
                listOf("low" to 900_000, "mid" to 1_500_000, "high" to 2_500_000).joinToString("") { (name, rate) -> "#EXT-X-STREAM-INF:BANDWIDTH=$rate,AUDIO=\"a\"\n$name.m3u8\n" },
        )
        listOf("low", "mid", "high", "sound").forEach { hls.put("/q/$it.m3u8", media.format(it)) }
        val known = ArrayList<StreamLook>()
        val askedByThen = ArrayList<Int>()

        val look = StreamLoader(client).look(url("/q/master.m3u8"), null) { early ->
            known += early
            askedByThen += server.requestCount
        }

        assertEquals("the master and its best quality", listOf(2), askedByThen)
        assertEquals((look.probe as StreamProbe.Success).info, (known.single().probe as StreamProbe.Success).info)
        assertEquals(url("/q/high.m3u8"), known.single().parts.qualityOf[url("/q/high.ts")])
        assertTrue(url("/q/low.m3u8") in known.single().parts.hide)
        assertEquals("each once", 5, server.requestCount)
        assertEquals(url("/q/low.m3u8"), look.parts.qualityOf[url("/q/low.ts")])
        assertTrue(url("/q/sound.ts") in look.parts.hide)
    }

    @Test
    fun aPagesStreamThatCantBeSavedSaysWhyAndWhatIsItsOwn() = runBlocking {
        hls.put("/l/master.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nlow.m3u8\n")
        hls.put("/l/low.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\n1.ts\n")
        val look = StreamLoader(client).look(url("/l/master.m3u8"), null) { throw AssertionError("nothing to offer") }
        assertEquals(StreamProbe.Refused(StreamRefusal.LIVE), look.probe)
        assertEquals(setOf(url("/l/low.m3u8")), look.parts.hide)
        assertFalse(look.parts.failed)
        // Its qualities can't be read just now: to be asked again.
        hls.put("/l/other.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\ngone.m3u8\n")
        assertTrue(StreamLoader(client).look(url("/l/other.m3u8"), null).parts.failed)
    }

    @Test
    fun theQualityAPlayerIsOnIsFoundByItsPartsOrItsPicture() {
        val qualities = listOf(
            StreamQuality("1080p", "https://cdn.example.com/1080.m3u8?t=1", null, 5_000_000, 1920, 1080),
            StreamQuality("720p", "https://cdn.example.com/720.m3u8?t=1", null, 2_500_000, 1280, 720),
            StreamQuality("720p low", "https://cdn.example.com/720lo.m3u8?t=1", null, 1_500_000, 1280, 720),
            StreamQuality("360p", "https://cdn.example.com/360.m3u8?t=1", null, 800_000, 640, 360),
        )
        // The playlist asked for, whatever its token.
        assertEquals(3, StreamQualities.playing(qualities, "https://cdn.example.com/360.m3u8?t=2", null))
        // The picture's height: the nearest, the higher bit rate of two.
        assertEquals(1, StreamQualities.playing(qualities, null, 720))
        assertEquals(1, StreamQualities.playing(qualities, null, 700))
        // Two of that height: the one whose playlist was asked for.
        assertEquals(2, StreamQualities.playing(qualities, "https://cdn.example.com/720lo.m3u8", 720))
        assertEquals(null, StreamQualities.playing(qualities, null, null))
        assertEquals(null, StreamQualities.playing(qualities, "https://elsewhere.example/x.m3u8", null))
        // DASH qualities are one manifest told apart by #rep=.
        val dash = listOf(
            StreamQuality("720p", "https://cdn.example.com/m.mpd#rep=v2", null, 2_500_000, 1280, 720),
            StreamQuality("360p", "https://cdn.example.com/m.mpd#rep=v1", null, 800_000, 640, 360),
        )
        assertEquals(1, StreamQualities.playing(dash, "https://cdn.example.com/m.mpd?x=1#rep=v1", null))
    }

    @Test
    fun aQualityWhoseServerIsGoneDoesntHideTheOthers() = runBlocking {
        val gone = java.net.ServerSocket(0).use { it.localPort }
        hls.put(
            "/movie/master.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080\nhttp://localhost:$gone/high.m3u8\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow/media.m3u8\n",
        )
        hls.put("/movie/low/media.m3u8", HlsFixtures.bytes("ts/media.m3u8"))
        val probe = loader.probe(url("/movie/master.m3u8"), null)
        assertTrue("$probe", probe is StreamProbe.Success)
        assertTrue(StreamLoader(client).look(url("/movie/master.m3u8"), null).parts.usable)

        hls.put("/movie/none.m3u8", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nhttp://localhost:$gone/high.m3u8\n")
        assertEquals(StreamProbe.Unreachable, loader.probe(url("/movie/none.m3u8"), null))
    }

    @Test
    fun aQualityThatCantBeToldFromAnotherKeepsItsAddress() = runBlocking {
        hls.put(
            "/movie/master.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nmedia.m3u8?sig=new1\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nmedia.m3u8?sig=new2\n",
        )
        val stored = url("/movie/media.m3u8?sig=old2")
        assertEquals("not a guess", stored, loader.current(url("/movie/master.m3u8"), stored, null, null).first)
    }

    @Test
    fun theMainSoundInsideTheVideoIsNotReplacedByAnotherLanguage() {
        val variant = HlsVariant("https://x.example/v.m3u8", 1, null, null, null, null, audioGroup = "a")
        fun sound(name: String, url: String?, default: Boolean) = HlsRendition("AUDIO", "a", name, name, url, default)
        assertEquals(null, HlsLoader.audioUrlFor(variant, listOf(sound("fr", "https://x.example/fr", false), sound("en", null, true))))
        assertEquals("https://x.example/en", HlsLoader.audioUrlFor(variant, listOf(sound("fr", null, false), sound("en", "https://x.example/en", true))))
        assertEquals("https://x.example/fr", HlsLoader.audioUrlFor(variant, listOf(sound("fr", "https://x.example/fr", false))))
    }

    /** One picture listed with several sounds: the one that can be saved is found though another comes first. */
    @Test
    fun aPictureListedWithASoundThatCantBeSavedIsStillOffered() = runBlocking {
        hls.put(
            "/atmos/master.m3u8",
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="avc1.640028,ec-3"
            high/media.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2"
            high/media.m3u8
            """.trimIndent(),
        )
        hls.put("/atmos/high/media.m3u8", HlsFixtures.bytes("ts/media.m3u8"))
        val info = (loader.probe(url("/atmos/master.m3u8"), null) as StreamProbe.Success).info
        assertEquals("avc1.640028,mp4a.40.2", info.qualities.single().codecs)
    }
}
