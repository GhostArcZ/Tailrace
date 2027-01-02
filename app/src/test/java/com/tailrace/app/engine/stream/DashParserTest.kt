package com.tailrace.app.engine.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashParserTest {
    private val base = "https://cdn.example.com/v/manifest.mpd"

    private fun parse(text: String, url: String = base) = DashParser.parse(text, url)!!

    private fun mpd(period: String, attrs: String = """type="static" mediaPresentationDuration="PT10S"""") =
        """<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" $attrs><Period>$period</Period></MPD>"""

    @Test
    fun onlyManifestsAreRecognised() {
        assertTrue(DashParser.looksLikeManifest("<?xml version=\"1.0\"?>\n<MPD xmlns=\"x\"></MPD>"))
        assertFalse(DashParser.looksLikeManifest("#EXTM3U"))
        assertFalse(DashParser.looksLikeManifest("<html></html>"))
        assertNull(DashParser.parse("<html></html>", base))
        assertNull(DashParser.parse("<MPD><broken", base))
    }

    @Test
    fun aTimelineTemplateListsEverySegment() {
        val m = parse(HlsFixtures.text("dash/tpl/manifest.mpd"), "https://h.example/d/manifest.mpd")
        assertNull(m.refusal)
        assertEquals(6.0, m.durationSec, 0.001)
        val v = m.representations.single { it.kind == TrackKind.VIDEO }
        assertEquals("0", v.id)
        assertEquals(160, v.width)
        assertEquals(120, v.height)
        assertEquals("https://h.example/d/init-stream0.m4s", v.init!!.url)
        assertEquals(
            listOf("chunk-stream0-00001.m4s", "chunk-stream0-00002.m4s", "chunk-stream0-00003.m4s").map { "https://h.example/d/$it" },
            v.parts.map { it.url },
        )
        assertEquals(6.0, v.durationSec, 0.001)
        val a = m.representations.single { it.kind == TrackKind.AUDIO }
        assertEquals(4, a.parts.size)
        assertEquals("https://h.example/d/chunk-stream1-00004.m4s", a.parts.last().url)
        // The last audio segment is short: 4504 of 44100 per second.
        assertEquals(4504 / 44100.0, a.parts.last().durationSec, 0.0001)
    }

    @Test
    fun aSegmentListHasByteRangesOfOneFile() {
        val m = parse(HlsFixtures.text("dash/single/manifest.mpd"), "https://h.example/s/manifest.mpd")
        val v = m.representations.single { it.kind == TrackKind.VIDEO }
        val init = v.init!!
        assertEquals("https://h.example/s/manifest-stream0.mp4", init.url)
        assertEquals(0L, init.offset)
        assertEquals(832L, init.length)
        assertEquals(listOf(832L, 9362L, 20905L), v.parts.map { it.offset })
        assertEquals(listOf(8530L, 11543L, 11513L), v.parts.map { it.length })
        assertEquals(2.0, v.parts.first().durationSec, 0.001)
    }

    @Test
    fun aNumberedTemplateUsesTheDurationAndPeriodLength() {
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="video/mp4"><Representation id="v1" bandwidth="500000" width="640" height="360" codecs="avc1.4d401e">
                <SegmentTemplate timescale="1000" duration="4000" startNumber="5" initialization="i-${'$'}RepresentationID$.mp4" media="s-${'$'}Number%03d$.m4s"/>
                </Representation></AdaptationSet>""",
            ),
            "https://h.example/m.mpd",
        )
        val v = m.representations.single()
        // 10 s in 4 s pieces: three, the last one taking what is left over only in length, not in the count.
        assertEquals(3, v.parts.size)
        assertEquals("https://h.example/s-005.m4s", v.parts.first().url)
        assertEquals("https://h.example/s-007.m4s", v.parts.last().url)
        assertEquals("https://h.example/i-v1.mp4", v.init!!.url)
    }

    @Test
    fun timeTemplatesFollowTheTimeline() {
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="video/mp4"><Representation id="1" bandwidth="1">
                <SegmentTemplate timescale="100" media="t${'$'}Time$.m4s"><SegmentTimeline><S t="500" d="200" r="1"/><S d="300"/></SegmentTimeline></SegmentTemplate>
                </Representation></AdaptationSet>""",
            ),
            "https://h.example/m.mpd",
        )
        assertEquals(listOf("t500", "t700", "t900").map { "https://h.example/$it.m4s" }, m.representations.single().parts.map { it.url })
        assertEquals(listOf(2.0, 2.0, 3.0), m.representations.single().parts.map { it.durationSec })
    }

    @Test
    fun anEndlessRepeatRunsToTheEndOfThePeriod() {
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="audio/mp4"><Representation id="a" bandwidth="1">
                <SegmentTemplate timescale="1" media="a${'$'}Number$.m4s"><SegmentTimeline><S t="0" d="2" r="-1"/></SegmentTimeline></SegmentTemplate>
                </Representation></AdaptationSet>""",
            ),
        )
        assertEquals(5, m.representations.single().parts.size)
    }

    @Test
    fun anEndlessRepeatOnALargeClockStillRunsToTheEndOfThePeriod() {
        // A recording of a live stream: its timeline starts 10 000 s in, at 90 kHz.
        fun parts(template: String) = parse(
            mpd(
                """<AdaptationSet mimeType="audio/mp4"><Representation id="a" bandwidth="1">
                $template<SegmentTimeline><S t="900000000" d="180000" r="-1"/></SegmentTimeline></SegmentTemplate>
                </Representation></AdaptationSet>""",
            ),
        ).representations.single().parts

        val plain = parts("""<SegmentTemplate timescale="90000" media="a${'$'}Time$.m4s">""")
        assertEquals(5, plain.size)
        assertEquals(base.substringBeforeLast('/') + "/a900720000.m4s", plain.last().url)
        val offset = parts("""<SegmentTemplate timescale="90000" presentationTimeOffset="900000000" media="a${'$'}Time$.m4s">""")
        assertEquals(5, offset.size)
    }

    @Test
    fun aTimelineWithoutAStartTimeStartsAtZero() {
        // No t on the first S: the timeline starts at 0, whatever presentationTimeOffset says.
        val parts = parse(
            mpd(
                """<AdaptationSet mimeType="audio/mp4"><Representation id="a" bandwidth="1">
                <SegmentTemplate timescale="90000" presentationTimeOffset="900000000" media="a${'$'}Time$.m4s"><SegmentTimeline><S d="180000" r="-1"/></SegmentTimeline></SegmentTemplate>
                </Representation></AdaptationSet>""",
            ),
        ).representations.single().parts
        assertEquals(5, parts.size)
        assertEquals(base.substringBeforeLast('/') + "/a0.m4s", parts.first().url)
        assertEquals(base.substringBeforeLast('/') + "/a720000.m4s", parts.last().url)
    }

    @Test
    fun baseUrlsStackAndASingleFileIsOnePart() {
        val m = parse(
            """<MPD type="static" mediaPresentationDuration="PT30S"><BaseURL>https://cdn.example.com/root/</BaseURL><Period><BaseURL>p/</BaseURL>
            <AdaptationSet mimeType="video/mp4"><BaseURL>vid/</BaseURL><Representation id="r" bandwidth="1"><BaseURL>file.mp4</BaseURL>
            <SegmentBase indexRange="0-100"/></Representation></AdaptationSet></Period></MPD>""",
        )
        val r = m.representations.single()
        assertNull(r.init)
        assertEquals("https://cdn.example.com/root/p/vid/file.mp4", r.parts.single().url)
        assertEquals(30.0, r.durationSec, 0.001)
    }

    @Test
    fun liveProtectedAndUnusualManifestsAreRefused() {
        assertEquals(StreamRefusal.LIVE, parse(mpd("", """type="dynamic" minimumUpdatePeriod="PT2S"""")).refusal)
        val drm = parse(
            mpd(
                """<AdaptationSet mimeType="video/mp4"><ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                <Representation id="1" bandwidth="1"><BaseURL>a.mp4</BaseURL></Representation></AdaptationSet>""",
            ),
        )
        assertEquals(StreamRefusal.PROTECTED, drm.refusal)
        val twoPeriods = parse(
            """<MPD type="static" mediaPresentationDuration="PT10S"><Period/><Period/></MPD>""",
        )
        assertEquals(StreamRefusal.UNSUPPORTED, twoPeriods.refusal)
        assertEquals(StreamRefusal.UNSUPPORTED, parse("""<!DOCTYPE MPD [<!ENTITY a "b">]><MPD type="static"><Period/></MPD>""").refusal)
    }

    @Test
    fun formatsTheMuxerCantWriteAreLeftOut() {
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="video/webm"><Representation id="w" bandwidth="1" codecs="vp9"><BaseURL>a.webm</BaseURL></Representation></AdaptationSet>
                <AdaptationSet mimeType="video/mp4"><Representation id="x" bandwidth="1" codecs="avc1.4d401e"><BaseURL>a.mp4</BaseURL></Representation>
                <Representation id="y" bandwidth="2" codecs="vp09.00.10.08"><BaseURL>b.mp4</BaseURL></Representation></AdaptationSet>
                <AdaptationSet mimeType="audio/mp4"><Representation id="z" bandwidth="1" codecs="ec-3"><BaseURL>c.mp4</BaseURL></Representation></AdaptationSet>""",
            ),
        )
        // VP9 is kept (it is saved as a WebM since 0.14); E-AC-3 sound is still something no file here can hold.
        assertEquals(listOf("w", "x", "y"), m.representations.map { it.id })
    }

    @Test
    fun templatesAndDurationsAreExpanded() {
        assertEquals("a-7-00042-500-$", DashParser.expand("a-${'$'}Number$-${'$'}Time%05d$-${'$'}Bandwidth$-${'$'}${'$'}", "r", 500, 7, 42))
        assertEquals("r/x", DashParser.expand("${'$'}RepresentationID$/x", "r", 0, null, null))
        assertEquals(3723.5, DashParser.seconds("PT1H2M3.5S")!!, 0.0001)
        assertEquals(90000.0, DashParser.seconds("P1DT1H")!!, 0.0001)
        assertEquals(6.0, DashParser.seconds("PT6.0S")!!, 0.0001)
        assertNull(DashParser.seconds("six"))
        assertNull(DashParser.seconds(""))
        assertNotNull(DashParser.seconds("PT0S"))
    }

    @Test
    fun fastForwardPicturesAreNotOfferedAndFrameRatesAreRead() {
        val tpl = """<SegmentTemplate timescale="1000" duration="4000" media="s-${'$'}Number$.m4s"/>"""
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="video/mp4" frameRate="30000/1001"><Representation id="v" bandwidth="3000000" height="1080" codecs="avc1.640028">$tpl</Representation></AdaptationSet>
                <AdaptationSet mimeType="video/mp4"><EssentialProperty schemeIdUri="http://dashif.org/guidelines/trickmode" value="1"/>
                <Representation id="trick" bandwidth="200000" height="1080" frameRate="1" codecs="avc1.640028">$tpl</Representation></AdaptationSet>
                <AdaptationSet mimeType="video/mp4"><Representation id="iframes" codingDependency="false" bandwidth="150000" height="720" codecs="avc1.64001f">$tpl</Representation>
                <Representation id="v60" frameRate="60" bandwidth="4500000" height="720" codecs="avc1.64001f">$tpl</Representation></AdaptationSet>""",
            ),
        )
        assertEquals(listOf("v", "v60"), m.representations.map { it.id })
        assertEquals(29.97, m.representations[0].frameRate!!, 0.01)
        assertEquals(60.0, m.representations[1].frameRate!!, 0.01)
    }

    private fun templated(template: String, reps: Int = 1, duration: String = "PT10S") = mpd(
        """<AdaptationSet mimeType="video/mp4" codecs="avc1.64001f">$template""" +
            (1..reps).joinToString("") { """<Representation id="v$it" bandwidth="1000"/>""" } + "</AdaptationSet>",
        attrs = """type="static" mediaPresentationDuration="$duration"""",
    )

    @Test
    fun aRepeatOfBillionsIsRefusedInsteadOfListed() {
        val m = parse(templated("""<SegmentTemplate media="s-${'$'}Time${'$'}.m4s" timescale="1"><SegmentTimeline><S t="0" d="1" r="2000000000"/></SegmentTimeline></SegmentTemplate>"""))
        assertEquals(StreamRefusal.UNSUPPORTED, m.refusal)
        assertTrue(m.representations.isEmpty())
    }

    @Test
    fun aLengthThatMakesBillionsOfPartsIsRefused() {
        val byDuration = parse(templated("""<SegmentTemplate media="s-${'$'}Number${'$'}.m4s" timescale="1000" duration="1"/>""", duration = "PT99999H"))
        assertEquals(StreamRefusal.UNSUPPORTED, byDuration.refusal)
        val endless = parse(
            templated("""<SegmentTemplate media="s-${'$'}Time${'$'}.m4s" timescale="1000"><SegmentTimeline><S t="0" d="1" r="-1"/></SegmentTimeline></SegmentTemplate>""", duration = "PT99999H"),
        )
        assertEquals(StreamRefusal.UNSUPPORTED, endless.refusal)
    }

    @Test
    fun thePartLimitCountsEveryQualityTogether() {
        // 120,000 parts a quality: two are within the limit, three are not.
        val template = """<SegmentTemplate media="${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s" timescale="1" duration="1"/>"""
        val two = parse(templated(template, reps = 2, duration = "PT120000S"))
        assertNull(two.refusal)
        assertEquals(listOf(120_000, 120_000), two.representations.map { it.parts.size })
        assertEquals(StreamRefusal.UNSUPPORTED, parse(templated(template, reps = 3, duration = "PT120000S")).refusal)
    }

    @Test
    fun aManifestOfManyMegabytesIsRefusedUnread() {
        val padding = "<!--" + "x".repeat(DashParser.MAX_CHARS) + "-->"
        val m = parse(mpd("""<AdaptationSet mimeType="video/mp4"><Representation id="v" bandwidth="1"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet>$padding"""))
        assertEquals(StreamRefusal.UNSUPPORTED, m.refusal)
    }

    @Test
    fun periodsArePlayedOneAfterAnotherAsRunsOfOneTrack() {
        val template = """<SegmentTemplate initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/${'$'}Number${'$'}.m4s" duration="2" timescale="1" startNumber="1"/>"""
        val text = """<MPD type="static" mediaPresentationDuration="PT14S">
            <Period id="ad" duration="PT4S"><AdaptationSet mimeType="video/mp4">$template
              <Representation id="ad720" bandwidth="900" codecs="avc1.4d401f" height="720"/></AdaptationSet></Period>
            <Period id="show" duration="PT10S"><AdaptationSet mimeType="video/mp4">$template
              <Representation id="v1080" bandwidth="3000" codecs="avc1.64002a" height="1080"/>
              <Representation id="v720" bandwidth="1500" codecs="avc1.4d401f" height="720"/></AdaptationSet></Period></MPD>"""
        val m = DashParser.parse(text, base)!!
        assertNull(m.refusal)
        assertEquals(14.0, m.durationSec, 0.001)
        // The show's qualities, followed through the advert by the nearest picture.
        assertEquals(listOf("v1080", "v720"), m.representations.map { it.id })
        val v720 = m.representations.single { it.id == "v720" }
        assertNull(v720.init)
        assertEquals(
            listOf("ad720/init.mp4", "ad720/1.m4s", "ad720/2.m4s", "v720/init.mp4", "v720/1.m4s", "v720/2.m4s", "v720/3.m4s", "v720/4.m4s", "v720/5.m4s"),
            v720.parts.map { it.url.removePrefix("https://cdn.example.com/v/") },
        )
        // The show's run begins at its own init part.
        assertEquals(listOf(false, false, false, true, false, false, false, false, false), v720.parts.map { it.discontinuity })
    }

    private fun twoPeriods(first: String, second: String, total: String = "PT14S"): DashManifest {
        val template = """<SegmentTemplate media="${'$'}RepresentationID${'$'}/${'$'}Number${'$'}.m4s" duration="2" timescale="1" startNumber="1"/>"""
        return DashParser.parse(
            """<MPD type="static" mediaPresentationDuration="$total">
            <Period $first><AdaptationSet mimeType="video/mp4">$template<Representation id="a" bandwidth="1" codecs="avc1.4d401f" height="720"/></AdaptationSet></Period>
            <Period $second><AdaptationSet mimeType="video/mp4">$template<Representation id="b" bandwidth="1" codecs="avc1.4d401f" height="720"/></AdaptationSet></Period></MPD>""",
            base,
        )!!
    }

    @Test
    fun theLastPeriodStartsWhereTheOneBeforeItEnds() {
        // 4 s, then the rest of 14 s: 10 s (not 14 s, which would ask for parts that aren't there).
        val m = twoPeriods("""duration="PT4S"""", "")
        assertNull(m.refusal)
        assertEquals(14.0, m.durationSec, 0.001)
        assertEquals(2 + 5, m.representations.single().parts.size)
    }

    @Test
    fun theFirstPeriodStartsAtZero() {
        // No start or duration on the first: it runs from 0 to the second's start.
        val m = twoPeriods("", """start="PT4S"""")
        assertNull(m.refusal)
        assertEquals(14.0, m.durationSec, 0.001)
        assertEquals(2 + 5, m.representations.single().parts.size)
    }

    @Test
    fun isoDurationWithZeroYearsAndMonthsParses() {
        val m = parse(
            """<MPD type="static" mediaPresentationDuration="P0Y0M0DT0H0M12.5S">
               <Period><AdaptationSet mimeType="video/mp4"><Representation id="v" bandwidth="500" codecs="avc1.4d401e">
               <BaseURL>v.mp4</BaseURL></Representation></AdaptationSet></Period></MPD>""",
            base,
        )
        assertNull(m.refusal)
        assertEquals(12.5, m.durationSec, 0.001)
    }

    @Test
    fun negativeRepeatStopsAtNextSegmentTime() {
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="video/mp4"><Representation id="v" bandwidth="500" codecs="avc1.4d401e">
                <SegmentTemplate timescale="1" media="s-${'$'}Time${'$'}.m4s">
                  <SegmentTimeline>
                    <S t="0" d="2" r="-1"/>
                    <S t="6" d="4"/>
                  </SegmentTimeline>
                </SegmentTemplate></Representation></AdaptationSet>""",
                attrs = """type="static" mediaPresentationDuration="PT10S"""",
            ),
            base,
        )
        assertNull(m.refusal)
        assertEquals(
            listOf("s-0.m4s", "s-2.m4s", "s-4.m4s", "s-6.m4s"),
            m.representations.single().parts.map { it.url.substringAfterLast('/') },
        )
    }

    @Test
    fun representationTemplateInheritsAdaptationSetTemplateAttributes() {
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="video/mp4">
                <SegmentTemplate timescale="1000" duration="2000" startNumber="1" initialization="init-${'$'}RepresentationID${'$'}.mp4"/>
                <Representation id="v1" bandwidth="500" codecs="avc1.4d401e">
                  <SegmentTemplate media="seg-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"/>
                </Representation></AdaptationSet>""",
                attrs = """type="static" mediaPresentationDuration="PT6S"""",
            ),
            base,
        )
        assertNull(m.refusal)
        val rep = m.representations.single()
        assertEquals("init-v1.mp4", rep.init!!.url.substringAfterLast('/'))
        assertEquals(listOf("seg-v1-1.m4s", "seg-v1-2.m4s", "seg-v1-3.m4s"), rep.parts.map { it.url.substringAfterLast('/') })
    }

    private val video = """mimeType="video/mp4" codecs="avc1.4d401e""""

    @Test
    fun aTemplateOnThePeriodServesEveryQualityAndIsOverriddenNearer() {
        val m = parse(
            mpd(
                """<SegmentTemplate timescale="10" duration="50" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/${'$'}Number${'$'}.m4s"/>
                <AdaptationSet $video><SegmentTemplate startNumber="7"/>
                  <Representation id="a" bandwidth="1"/><Representation id="b" bandwidth="2"><SegmentTemplate startNumber="0"/></Representation>
                </AdaptationSet>""",
            ),
            base,
        )
        assertNull(m.refusal)
        val (a, b) = m.representations
        assertTrue(a.init!!.url.endsWith("/a/init.mp4"))
        assertEquals(listOf("7.m4s", "8.m4s"), a.parts.map { it.url.substringAfterLast('/') })
        assertEquals(listOf("0.m4s", "1.m4s"), b.parts.map { it.url.substringAfterLast('/') })
        assertEquals(10.0, a.durationSec, 0.001)
    }

    @Test
    fun aTemplateWithoutDurationsIsOneSegmentForThePeriod() {
        val m = parse(
            mpd(
                """<AdaptationSet $video><SegmentTemplate initialization="i-${'$'}RepresentationID${'$'}.mp4" media="${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"/>
                <Representation id="a" bandwidth="1"/></AdaptationSet>""",
            ),
            base,
        )
        assertNull(m.refusal)
        val part = m.representations.single().parts.single()
        assertTrue(part.url.endsWith("/a-1.m4s"))
        assertEquals(10.0, part.durationSec, 0.001)
        assertFalse("its header is a file of its own", part.wholeFile)
    }

    @Test
    fun aListTakesItsLengthsFromATimelineAndItsHeaderFromFurtherOut() {
        val m = parse(
            mpd(
                """<AdaptationSet $video><SegmentList timescale="2"><Initialization sourceURL="init.mp4"/></SegmentList>
                <Representation id="a" bandwidth="1"><SegmentList>
                  <SegmentTimeline><S t="0" d="8" r="1"/><S d="4"/></SegmentTimeline>
                  <SegmentURL media="1.m4s"/><SegmentURL media="2.m4s"/><SegmentURL media="3.m4s"/>
                </SegmentList></Representation></AdaptationSet>""",
            ),
            base,
        )
        val rep = m.representations.single()
        assertTrue(rep.init!!.url.endsWith("/init.mp4"))
        assertEquals(listOf(4.0, 4.0, 2.0), rep.parts.map { it.durationSec })
    }

    /** A file with an index beside qualities in segments: what the quality itself says goes. */
    @Test
    fun aFileWithAnIndexWinsOverATemplateFurtherOut() {
        val m = parse(
            mpd(
                """<SegmentTemplate duration="5" media="x-${'$'}Number${'$'}.m4s"/>
                <AdaptationSet $video><Representation id="a" bandwidth="1"><BaseURL>a.mp4</BaseURL>
                  <SegmentBase indexRange="700-900"><Initialization range="0-699"/></SegmentBase></Representation></AdaptationSet>""",
            ),
            base,
        )
        val part = m.representations.single().parts.single()
        assertTrue(part.url.endsWith("/a.mp4"))
        assertTrue(part.wholeFile)
    }

    /** The id goes in the subtitles' address, where nothing at all would lose them; the name shown is left to the app. */
    @Test
    fun subtitlesWithNoNameOrLanguageCanStillBeAddressed() {
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="video/mp4"><Representation id="v" bandwidth="500" codecs="avc1.4d401e"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet>
                <AdaptationSet contentType="text" mimeType="text/vtt">
                  <SegmentTemplate timescale="1" duration="5" startNumber="1" media="sub-${'$'}Number${'$'}.vtt"/>
                  <Representation bandwidth="1000"/>
                </AdaptationSet>""",
                attrs = """type="static" mediaPresentationDuration="PT15S"""",
            ),
            base,
        )
        assertEquals("Subtitles", m.subtitleTracks.single().id)
        assertEquals("", m.subtitles.single().label)
        assertTrue(m.subtitles.single().url.endsWith("#sub=Subtitles"))
    }

    @Test
    fun segmentedWebVttSubtitlesAreParsed() {
        val m = parse(
            mpd(
                """<AdaptationSet mimeType="video/mp4"><Representation id="v" bandwidth="500" codecs="avc1.4d401e"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet>
                <AdaptationSet contentType="text" mimeType="text/vtt" lang="en">
                  <SegmentTemplate timescale="1" duration="5" startNumber="1" media="sub-${'$'}Number${'$'}.vtt"/>
                  <Representation id="en" bandwidth="1000"/>
                </AdaptationSet>""",
                attrs = """type="static" mediaPresentationDuration="PT15S"""",
            ),
            base,
        )
        assertNull(m.refusal)
        assertEquals("en", m.subtitles.single().language)
        val sub = m.subtitleTracks.single()
        assertEquals("en", sub.language)
        assertEquals(listOf("sub-1.vtt", "sub-2.vtt", "sub-3.vtt"), sub.parts.map { it.url.substringAfterLast('/') })
    }

    /** On a phone the document is built one call inside another for each level: too many end the app. */
    @Test
    fun elementsNestedWithoutEndAreRefused() {
        val deep = "<MPD>" + "<a>".repeat(100_000) + "</a>".repeat(100_000) + "</MPD>"
        assertEquals(StreamRefusal.UNSUPPORTED, parse(deep).refusal)
        assertEquals(StreamRefusal.UNSUPPORTED, parse("<MPD>" + "<a>".repeat(100_000)).refusal)
        // Many beside one another are fine, whatever they hold.
        assertFalse(DashParser.isTooDeep("<MPD>" + """<a b="x>y"/><!-- <a> --><c d='/'></c><![CDATA[<a>]]>""".repeat(1_000) + "</MPD>"))
    }

    /** A manifest any page can hand the Browser must not fill the memory, however little of it there is. */
    @Test
    fun aSmallManifestThatWouldGrowWithoutEndIsRefused() {
        // A number padded to a billion digits: no more than a number has.
        assertEquals("s-00000000000000000007.m4s", DashParser.expand("s-${'$'}Number%0999999999d${'$'}.m4s", "v", 1, 7, null))
        // A long address, said once and used for each of very many parts.
        val long = "x".repeat(100_000)
        val timeline = """<SegmentTemplate media="$long-${'$'}Number${'$'}.m4s" timescale="1"><SegmentTimeline><S t="0" d="1" r="200000"/></SegmentTimeline></SegmentTemplate>"""
        assertEquals(StreamRefusal.UNSUPPORTED, parse(templated(timeline, duration = "PT200001S")).refusal)
        // Elements that say nothing, each an object of its own.
        assertTrue(DashParser.isTooDeep("<MPD>" + "<a/>".repeat(400_000) + "</MPD>"))
    }

    @Test
    fun aManifestIsReadAsTheTextItIsWhateverEncodingItNames() {
        val text = templated("""<SegmentTemplate media="é-${'$'}Number${'$'}.m4s" timescale="1" duration="5"/>""", duration = "PT10S").substringAfter("?>").trim()
        val m = parse("\uFEFF<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>" + text)
        assertTrue(m.representations.single().parts.first().url.endsWith("%C3%A9-1.m4s"))
    }

    @Test
    fun aLengthAHairOverAWholeNumberOfSegmentsIsNotOneMore() {
        // 10.01 s of 1.001 s segments: ten of them, and in floating point a little more.
        fun parts(duration: String) = parse(
            templated("""<SegmentTemplate media="s-${'$'}Number${'$'}.m4s" timescale="30000" duration="30030"/>""", duration = duration),
        ).representations.single().parts
        assertEquals(10, parts("PT10.01S").size)
        assertEquals(10, parts("PT10.0101S").size)
        assertFalse(parts("PT10.01S").last().optional)
        // Most of a segment is one; a sliver may not be there.
        assertEquals(11, parts("PT10.9S").size)
        assertFalse(parts("PT10.9S").last().optional)
        assertTrue(parts("PT10.2S").last().optional)
        assertEquals(1, parts("PT10.2S").count { it.optional })
    }

    @Test
    fun everyWayToWriteANumberInATemplateIsRead() {
        fun number(format: String) = DashParser.expand("${'$'}Number$format${'$'}", "r", 0, 255, null)
        assertEquals("255", number("%d"))
        assertEquals("00255", number("%05d"))
        assertEquals("00255", number("%5d"))
        assertEquals("00255", number("%05u"))
        assertEquals("000000ff", number("%08x"))
        assertEquals("FF", number("%X"))
        assertEquals("0000000255", number("%010d"))
    }

    @Test
    fun protectedQualitiesBesideFreeOnesAreLeftOut() {
        val lock = """<ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>"""
        val free = """<AdaptationSet mimeType="video/mp4"><Representation id="sd" bandwidth="1" height="360"><BaseURL>sd.mp4</BaseURL></Representation></AdaptationSet>"""
        val locked = """<AdaptationSet mimeType="video/mp4">$lock<Representation id="hd" bandwidth="9" height="1080"><BaseURL>hd.mp4</BaseURL></Representation></AdaptationSet>"""
        val m = parse(mpd(free + locked))
        assertNull(m.refusal)
        assertEquals(listOf("sd"), m.representations.map { it.id })
        assertEquals(setOf("https://cdn.example.com/v/hd.mp4"), m.leftOut)
        // A free sound beside a protected picture isn't the video.
        val sound = """<AdaptationSet mimeType="audio/mp4"><Representation id="a" bandwidth="1"><BaseURL>a.mp4</BaseURL></Representation></AdaptationSet>"""
        assertEquals(StreamRefusal.PROTECTED, parse(mpd(sound + locked)).refusal)
    }

    @Test
    fun namesWithAPrefixAreRead() {
        val m = parse(
            """<?xml version="1.0"?><mpd:MPD xmlns:mpd="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT10S"><mpd:Period><mpd:AdaptationSet mimeType="video/mp4">
                <mpd:Representation id="1" bandwidth="1"><mpd:BaseURL>a.mp4</mpd:BaseURL></mpd:Representation></mpd:AdaptationSet></mpd:Period></mpd:MPD>""",
        )
        assertNull(m.refusal)
        assertEquals("https://cdn.example.com/v/a.mp4", m.representations.single().parts.single().url)
    }

    @Test
    fun aLengthSaidNowhereComesFromTheSegments() {
        val period = """<AdaptationSet mimeType="video/mp4"><SegmentTemplate timescale="10" media="${'$'}Time${'$'}.m4s"><SegmentTimeline><S t="0" d="40" r="2"/><S d="20"/></SegmentTimeline></SegmentTemplate>
            <Representation id="1" bandwidth="1"/></AdaptationSet>"""
        val m = parse(mpd(period, "type=\"static\""))
        assertNull(m.refusal)
        assertEquals(14.0, m.durationSec, 0.001)
        assertEquals(4, m.representations.single().parts.size)
    }

    @Test
    fun twoQualitiesWithOneIdAreToldApart() {
        fun set(file: String) = """<AdaptationSet mimeType="video/mp4"><Representation id="1" bandwidth="1"><BaseURL>$file</BaseURL></Representation></AdaptationSet>"""
        val m = parse(mpd(set("a.mp4") + set("b.mp4")))
        assertEquals(listOf("1", "1~2"), m.representations.map { it.id })
    }

    @Test
    fun lengthsAndRangesWithoutEndAreNotTaken() {
        val tpl = """<SegmentTemplate duration="Infinity" media="${'$'}Number${'$'}.m4s"/>"""
        assertEquals(1, parse(mpd("""<AdaptationSet mimeType="video/mp4">$tpl<Representation id="1" bandwidth="1"/></AdaptationSet>""")).representations.single().parts.size)
        val list = """<SegmentList><SegmentURL media="a.m4s" mediaRange="0-${Long.MAX_VALUE}"/></SegmentList>"""
        assertNull(parse(mpd("""<AdaptationSet mimeType="video/mp4">$list<Representation id="1" bandwidth="1"/></AdaptationSet>""")).representations.single().parts.single().length)
    }
}
