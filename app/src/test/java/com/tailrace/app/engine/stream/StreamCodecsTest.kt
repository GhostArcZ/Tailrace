package com.tailrace.app.engine.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamCodecsTest {
    @Test
    fun vp08MapsToWebm() {
        assertEquals(StreamCodecs.Container.WEBM, StreamCodecs.containerOf("vp08.00.41.08, opus", allowAv1 = false))
        assertEquals(StreamCodecs.Container.WEBM, StreamCodecs.containerOf("vp8, vorbis", allowAv1 = false))
        assertTrue(StreamCodecs.hasVideoCodec("vp08.00.41.08"))
    }

    @Test
    fun av1InMp4DependsOnPlatformSupport() {
        assertEquals(StreamCodecs.Container.MP4, StreamCodecs.containerOf("av01.0.08M.08, mp4a.40.2", allowAv1 = true))
        assertNull(StreamCodecs.containerOf("av01.0.08M.08, mp4a.40.2", allowAv1 = false))
        assertTrue(StreamCodecs.supported("av01.0.04M.08", allowAv1 = true))
        assertFalse(StreamCodecs.supported("av01.0.04M.08", allowAv1 = false))
    }

    @Test
    fun mixedFamiliesAreRefused() {
        assertNull(StreamCodecs.containerOf("avc1.640028, opus", allowAv1 = true))
        assertNull(StreamCodecs.containerOf("vp09.00.41.08, mp4a.40.2", allowAv1 = true))
    }

    @Test
    fun aFrameRateIsCalledWhatPeopleCallIt() {
        for ((rate, called) in listOf(23.976 to 24, 25.0 to 25, 29.97 to 30, 59.94 to 60, 59.2 to 60, 47.952 to 48, 15.0 to 15, 119.88 to 120)) assertEquals(called, StreamCodecs.frames(rate))
        for (none in listOf(null, 0.0, -30.0, Double.NaN, Double.POSITIVE_INFINITY, 90_000.0)) assertNull(StreamCodecs.frames(none))
        assertEquals(listOf("720p", "720p60", "720p"), listOf(29.97, 59.94, null).map { StreamCodecs.heightLabel(720, it) })
    }

    @Test
    fun aNameCanTellTheFrameRate() {
        for (name in listOf("1080p60", "clip_1080p60.mp4", "v/1080p60/index.m3u8", "ridge-1080p-60fps.mp4", "ridge 60 fps", "1080p60fps")) assertEquals(name, 60.0, StreamCodecs.saidFrameRate(name)!!, 0.0)
        // No rate, a codec, colours of 10 bits, a word that only ends like it.
        for (name in listOf("1080p", "720p265", "1080p10", "1080p60a", "x60", "s1080p6", "clip-2060fps", null)) assertNull(name, StreamCodecs.saidFrameRate(name))
    }

    @Test
    fun codecsHaveTheNamesPeopleKnow() {
        assertEquals(
            listOf("H.264", "H.265", "AV1", "VP9", "VP8", null, null),
            listOf("mp4a.40.2, avc1.640028", "HEV1.1.6.L93", "av01.0.08M.08", "vp09.00.41.08,opus", "vp8", "mp4a.40.2", null).map(StreamCodecs::videoCodec),
        )
    }

    @Test
    fun soundThatIsOnlyCalledMp4aIsTakenForAac() {
        assertEquals(StreamCodecs.Container.MP4, StreamCodecs.containerOf("avc1.64001f,mp4a.40"))
        assertEquals(StreamCodecs.Container.MP4, StreamCodecs.containerOf("avc1.64001f,mp4a"))
        // MP3 can't be put in an MP4 here.
        assertEquals(null, StreamCodecs.containerOf("avc1.64001f,mp4a.69"))
        assertEquals(null, StreamCodecs.containerOf("avc1.64001f,mp3"))
    }
}
