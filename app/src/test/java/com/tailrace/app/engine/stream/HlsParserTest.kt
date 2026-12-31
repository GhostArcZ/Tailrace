package com.tailrace.app.engine.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsParserTest {
    private val base = "https://cdn.example.com/video/index.m3u8"

    private fun media(text: String, url: String = base) = HlsParser.parse(text, url) as HlsPlaylist.Media

    @Test
    fun onlyPlaylistsAreRecognised() {
        assertTrue(HlsParser.looksLikePlaylist("#EXTM3U\n#EXT-X-VERSION:3"))
        assertTrue(HlsParser.looksLikePlaylist("﻿  \n#EXTM3U"))
        assertFalse(HlsParser.looksLikePlaylist("<html>"))
        assertNull(HlsParser.parse("<html></html>", base))
    }

    @Test
    fun aVodTransportStreamPlaylist() {
        val p = media(HlsFixtures.text("ts/media.m3u8"), "https://h.example/a/media.m3u8")
        assertTrue(p.ended)
        assertNull(p.refusal)
        assertEquals(StreamContainer.TRANSPORT_STREAM, p.container)
        assertEquals(listOf("https://h.example/a/seg0.ts", "https://h.example/a/seg1.ts", "https://h.example/a/seg2.ts"), p.parts.map { it.url })
        assertEquals(6.0, p.durationSec, 0.001)
        assertNull(p.init)
        assertEquals(listOf(0L, 1L, 2L), p.parts.map { it.sequence })
    }

    @Test
    fun fragmentedMp4HasAnInitPart() {
        val p = media(HlsFixtures.text("fmp4/media.m3u8"), "https://h.example/f/media.m3u8")
        assertEquals(StreamContainer.FRAGMENTED_MP4, p.container)
        assertEquals("https://h.example/f/init.mp4", p.init!!.url)
        assertEquals(3, p.parts.size)
    }

    @Test
    fun aKeyAndItsIvAreKept() {
        val p = media(HlsFixtures.text("aes/media.m3u8"), "https://h.example/e/media.m3u8")
        val key = p.parts.first().key!!
        assertEquals("https://h.example/e/key.bin", key.url)
        val iv = key.iv!!
        assertEquals(16, iv.size)
        assertEquals(0xb8.toByte(), iv[0])
        assertNull(p.refusal)
    }

    @Test
    fun withoutAnIvTheKeyHasNone() {
        val p = media("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST")
        assertNull(p.parts.single().key!!.iv)
    }

    @Test
    fun aLivePlaylistIsRefused() {
        val p = media("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\na.ts\n#EXTINF:4,\nb.ts")
        assertEquals(StreamRefusal.LIVE, p.refusal)
    }

    @Test
    fun protectedStreamsAreRefused() {
        for (key in listOf(
            "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"k\",KEYFORMAT=\"com.apple.streamingkeydelivery\"",
            "#EXT-X-KEY:METHOD=SAMPLE-AES-CTR,URI=\"data:text/plain;base64,AA==\",KEYFORMAT=\"urn:uuid:edef8ba9\"",
        )) {
            val p = media("#EXTM3U\n$key\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST")
            assertEquals(key, StreamRefusal.PROTECTED, p.refusal)
        }
    }

    @Test
    fun emptyAndKeyFrameOnlyPlaylistsAreUnsupported() {
        assertEquals(StreamRefusal.UNSUPPORTED, media("#EXTM3U\n#EXT-X-ENDLIST").refusal)
        assertEquals(
            StreamRefusal.UNSUPPORTED,
            media("#EXTM3U\n#EXT-X-I-FRAMES-ONLY\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST").refusal,
        )
    }

    @Test
    fun keyNoneEndsEncryption() {
        val p = media(
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:1,\na.ts\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:1,\nb.ts\n#EXT-X-ENDLIST",
        )
        assertNotNull(p.parts[0].key)
        assertNull(p.parts[1].key)
    }

    @Test
    fun byteRangesCarryOnFromTheLastEnd() {
        val p = media(
            """
            #EXTM3U
            #EXT-X-MAP:URI="m.mp4",BYTERANGE="100@0"
            #EXTINF:2,
            #EXT-X-BYTERANGE:1000@100
            f.mp4
            #EXTINF:2,
            #EXT-X-BYTERANGE:500
            f.mp4
            #EXTINF:2,
            #EXT-X-BYTERANGE:300
            f.mp4
            #EXT-X-ENDLIST
            """.trimIndent(),
        )
        val init = p.init!!
        assertEquals(0L, init.offset)
        assertEquals(100L, init.length)
        assertEquals(listOf(100L, 1100L, 1600L), p.parts.map { it.offset })
        assertEquals(listOf(1000L, 500L, 300L), p.parts.map { it.length })
    }

    @Test
    fun aMapRangeWithoutAnOffsetIsTheStartOfTheFile() {
        // Not the whole file: only its first 720 bytes are the header.
        val p = media("#EXTM3U\n#EXT-X-MAP:URI=\"main.mp4\",BYTERANGE=\"720\"\n#EXTINF:2,\n#EXT-X-BYTERANGE:1000@720\nmain.mp4\n#EXT-X-ENDLIST")
        val init = p.init!!
        assertEquals(0L, init.offset)
        assertEquals(720L, init.length)
    }

    @Test
    fun theSequenceNumberCountsFromTheStart() {
        val p = media("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:100\n#EXTINF:1,\na.ts\n#EXTINF:1,\nb.ts\n#EXT-X-ENDLIST")
        assertEquals(listOf(100L, 101L), p.parts.map { it.sequence })
    }

    @Test
    fun referencesResolveAgainstThePlaylist() {
        val p = media("#EXTM3U\n#EXTINF:1,\n../seg/a.ts?t=1\n#EXTINF:1,\n/abs/b.ts\n#EXTINF:1,\nhttps://other.example/c.ts\n#EXT-X-ENDLIST")
        assertEquals(
            listOf("https://cdn.example.com/seg/a.ts?t=1", "https://cdn.example.com/abs/b.ts", "https://other.example/c.ts"),
            p.parts.map { it.url },
        )
    }

    @Test
    fun aMasterPlaylistListsVariantsAndRenditions() {
        val master = HlsParser.parse(HlsFixtures.text("split/master.m3u8"), "https://h.example/s/master.m3u8") as HlsPlaylist.Master
        val v = master.variants.single()
        assertEquals("https://h.example/s/video.m3u8", v.url)
        assertEquals(64672L, v.bandwidth)
        assertEquals(160, v.width)
        assertEquals(120, v.height)
        assertEquals("avc1.640009,mp4a.40.2", v.codecs)
        assertEquals("group_aud", v.audioGroup)
        val r = master.renditions.single()
        assertEquals("AUDIO", r.type)
        assertEquals("https://h.example/s/audio.m3u8", r.url)
        assertTrue(r.isDefault)
    }

    @Test
    fun quotedAttributesMayHoldCommas() {
        val a = HlsParser.attributes("BANDWIDTH=1000,CODECS=\"avc1.4d401f,mp4a.40.2\",RESOLUTION=1280x720,NAME=\"a=b\"")
        assertEquals("1000", a["BANDWIDTH"])
        assertEquals("avc1.4d401f,mp4a.40.2", a["CODECS"])
        assertEquals("1280x720", a["RESOLUTION"])
        assertEquals("a=b", a["NAME"])
    }

    @Test
    fun anIvShorterThanSixteenBytesIsPadded() {
        val p = media("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0x01\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST")
        val iv = p.parts.single().key!!.iv!!
        assertEquals(1.toByte(), iv[15])
        assertEquals(0.toByte(), iv[0])
    }

    @Test
    fun aDiscontinuityMarksTheNextPartOnly() {
        val p = media("#EXTM3U\n#EXTINF:1,\na.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:1,\nb.ts\n#EXTINF:1,\nc.ts\n#EXT-X-ENDLIST")
        assertEquals(listOf(false, true, false), p.parts.map { it.discontinuity })
        val track = StreamTrack(TrackKind.MUXED, StreamContainer.TRANSPORT_STREAM, null, p.parts)
        assertEquals(listOf(1, 2), track.groups().map { it.size })
    }

    @Test
    fun aStreamWhoseFormatChangesHasARunForEachInitPart() {
        val changed = media(
            "#EXTM3U\n#EXT-X-MAP:URI=\"a.mp4\"\n#EXTINF:1,\nx.m4s\n#EXT-X-DISCONTINUITY\n#EXT-X-MAP:URI=\"b.mp4\"\n#EXTINF:1,\ny.m4s\n#EXTINF:1,\nz.m4s\n" +
                "#EXT-X-DISCONTINUITY\n#EXT-X-MAP:URI=\"a.mp4\"\n#EXTINF:1,\nw.m4s\n#EXT-X-ENDLIST",
        )
        assertNull(changed.refusal)
        assertNull(changed.init)
        assertEquals(StreamContainer.FRAGMENTED_MP4, changed.container)
        val runs = StreamTrack(TrackKind.MUXED, changed.container, changed.init, changed.parts).groups().map { run -> run.map { it.url.substringAfterLast('/') } }
        assertEquals(listOf(listOf("a.mp4", "x.m4s"), listOf("b.mp4", "y.m4s", "z.m4s"), listOf("a.mp4", "w.m4s")), runs)
        assertEquals(4.0, changed.durationSec, 0.001)

        val same = media("#EXTM3U\n#EXT-X-MAP:URI=\"a.mp4\"\n#EXTINF:1,\nx.m4s\n#EXT-X-DISCONTINUITY\n#EXT-X-MAP:URI=\"a.mp4\"\n#EXTINF:1,\ny.m4s\n#EXT-X-ENDLIST")
        assertNull(same.refusal)
        assertEquals("a.mp4", same.init!!.url.substringAfterLast('/'))
        assertEquals(2, same.parts.size)
    }

    @Test
    fun aKeyTheAppCanUseIsEnoughBesideThoseOfLicensedPlayers() {
        val licensed = "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\""
        val open = "#EXT-X-KEY:METHOD=AES-128,URI=\"k\""
        for (keys in listOf("$licensed\n$open", "$open\n$licensed")) {
            val p = media("#EXTM3U\n$keys\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST")
            assertNull(p.refusal)
            assertEquals("k", p.parts.single().key!!.url.substringAfterLast('/'))
        }
        // Later pieces with only the other kind are still protected.
        assertEquals(StreamRefusal.PROTECTED, media("#EXTM3U\n$open\n#EXTINF:1,\na.ts\n$licensed\n#EXTINF:1,\nb.ts\n#EXT-X-ENDLIST").refusal)
        val opened = media("#EXTM3U\n$open\n#EXTINF:1,\na.ts\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:1,\nb.ts\n#EXT-X-ENDLIST")
        assertEquals(listOf(true, false), opened.parts.map { it.key != null })
    }

    @Test
    fun brokenRangesAndKeysAreRefusedInsteadOfGuessed() {
        assertEquals(StreamRefusal.UNSUPPORTED, media("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0xZZ\n#EXTINF:1,\na.ts\n#EXT-X-ENDLIST").refusal)
        assertEquals(StreamRefusal.UNSUPPORTED, media("#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"x\"\n#EXTINF:1,\na.m4s\n#EXT-X-ENDLIST").refusal)
    }

    @Test
    fun aPieceOfNoBytesOrWithoutAnAddressIsLeftOutAndStillCounted() {
        val p = media("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:3\n#EXTINF:1,\n#EXT-X-BYTERANGE:0@0\na.ts\n#EXTINF:2,\ndata:video/mp2t;base64,AA==\n#EXTINF:4,\n#EXT-X-BYTERANGE:10@5\na.ts\n#EXT-X-ENDLIST")
        assertNull(p.refusal)
        val part = p.parts.single()
        assertEquals(5L, part.sequence)
        assertEquals(5L, part.offset)
        assertEquals(3.0, part.skippedSec, 0.001)
    }

    @Test
    fun spacesAroundAttributesDontMatter() {
        val a = HlsParser.attributes("TYPE=AUDIO,URI=\"a,b\" , NAME= \"x\",DEFAULT=YES")
        assertEquals(mapOf("TYPE" to "AUDIO", "URI" to "a,b", "NAME" to "x", "DEFAULT" to "YES"), a)
    }

    @Test
    fun aPlaylistOfMillionsOfLinesIsRefusedInsteadOfListed() {
        // Whatever ends its lines: a lone \r splits a line as well.
        for (end in listOf("\n", "\r\n", "\r")) {
            val text = buildString {
                append("#EXTM3U").append(end)
                repeat(HlsParser.MAX_LINES + 1) { append("a").append(end) }
                append("#EXT-X-ENDLIST")
            }
            val p = media(text)
            assertEquals(StreamRefusal.UNSUPPORTED, p.refusal)
            assertTrue(p.parts.isEmpty())
        }
    }

    @Test
    fun aLongPlaylistWithinTheLimitIsRead() {
        val text = buildString {
            append("#EXTM3U\r\n")
            repeat(50_000) { append("#EXTINF:2,\r\n\r\nseg$it.ts\r\n") }
            append("#EXT-X-ENDLIST")
        }
        val p = media(text)
        assertNull(p.refusal)
        assertEquals(50_000, p.parts.size)
    }

    @Test
    fun aVodPlaylistWithoutItsEndMarkerIsComplete() {
        val p = media("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:2,\na.ts\n#EXTINF:2,\nb.ts\n")
        assertTrue(p.ended)
        assertNull(p.refusal)
        assertEquals(2, p.parts.size)
    }

    @Test
    fun rangesAndLengthsThatMakeNoSenseAreNotUsed() {
        fun refusal(range: String) = media("#EXTM3U\n#EXTINF:2,\n#EXT-X-BYTERANGE:$range\na.ts\n#EXT-X-ENDLIST\n").refusal
        assertNull(refusal("100@0"))
        assertNull(refusal("100"))
        // Read as no range, every part would be the whole file.
        for (range in listOf("-5@0", "100@-1", "all", "9223372036854775807@1", "5@x")) assertEquals(range, StreamRefusal.UNSUPPORTED, refusal(range))
        val p = media("#EXTM3U\n#EXTINF:NaN,\na.ts\n#EXTINF:1e300,\nb.ts\n#EXTINF:-3,\nc.ts\n#EXTINF:2.5,\nd.ts\n#EXT-X-ENDLIST\n")
        assertEquals(listOf(0.0, 0.0, 0.0, 2.5), p.parts.map { it.durationSec })
    }

    /** The address a playlist came from is part of each of its parts': a long one, many times. */
    @Test
    fun manyPartsUnderALongAddressAreRefused() {
        val base = "https://x.example/" + "d".repeat(8_000) + "/media.m3u8"
        val text = "#EXTM3U\n" + "a\n".repeat(20_000) + "#EXT-X-ENDLIST\n"
        assertEquals(StreamRefusal.UNSUPPORTED, (HlsParser.parse(text, base) as HlsPlaylist.Media).refusal)
        assertEquals(20_000, (HlsParser.parse(text, "https://x.example/media.m3u8") as HlsPlaylist.Media).parts.size)
    }

    @Test
    fun anEventPlaylistWithoutItsEndMarkerIsStillLive() {
        val p = media("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:EVENT\n#EXTINF:2,\na.ts\n")
        assertFalse(p.ended)
        assertEquals(StreamRefusal.LIVE, p.refusal)
    }
}

class StreamContainerTest {
    @org.junit.Test
    fun codecsPickTheFileTheyAreSavedIn() {
        org.junit.Assert.assertEquals(StreamCodecs.Container.MP4, StreamCodecs.containerOf("avc1.64001f,mp4a.40.2"))
        org.junit.Assert.assertEquals(StreamCodecs.Container.WEBM, StreamCodecs.containerOf("vp09.00.40.08,opus"))
        org.junit.Assert.assertEquals(StreamCodecs.Container.WEBM, StreamCodecs.containerOf("vorbis"))
        org.junit.Assert.assertEquals(StreamCodecs.Container.MP4, StreamCodecs.containerOf(null))
        // A mix the muxer can't write, and codecs it can't write at all.
        org.junit.Assert.assertNull(StreamCodecs.containerOf("vp09.00.40.08,mp4a.40.2"))
        org.junit.Assert.assertNull(StreamCodecs.containerOf("avc1.64001f,ec-3"))
        org.junit.Assert.assertNull(StreamCodecs.containerOf("av01.0.05M.08,opus"))
        // Subtitles say nothing about the file.
        org.junit.Assert.assertEquals(StreamCodecs.Container.MP4, StreamCodecs.containerOf("avc1.4d401f,mp4a.40.2,wvtt"))
    }

    @Test
    fun partsMarkedAsMissingAreLeftOut() {
        val text = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:5\n#EXTINF:6,\na.ts\n#EXT-X-DISCONTINUITY\n#EXT-X-GAP\n#EXTINF:6,\nb.ts\n#EXTINF:4,\nc.ts\n#EXT-X-ENDLIST\n"
        val media = HlsParser.parse(text, "https://x.example/v/i.m3u8") as HlsPlaylist.Media
        assertEquals(listOf("https://x.example/v/a.ts", "https://x.example/v/c.ts"), media.parts.map { it.url })
        assertEquals(listOf(5L, 7L), media.parts.map { it.sequence })
        assertEquals("the break before it still counts", listOf(false, true), media.parts.map { it.discontinuity })
        assertEquals(listOf(0.0, 6.0), media.parts.map { it.skippedSec })
    }
}
