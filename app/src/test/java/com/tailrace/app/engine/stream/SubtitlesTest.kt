package com.tailrace.app.engine.stream

import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitlesTest {
    @Test
    fun piecesBecomeOneFileWithOneHeader() {
        val first = "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n\n00:00:01.000 --> 00:00:02.000\nHello\n"
        val second = "WEBVTT\r\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\r\n\r\n00:00:07.000 --> 00:00:08.000\r\nWorld\r\n"
        assertEquals(
            "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello\n\n00:00:07.000 --> 00:00:08.000\nWorld\n",
            Subtitles.join(listOf(first, second)),
        )
    }

    @Test
    fun aDashManifestOffersItsWebVttFiles() {
        val text = """<MPD type="static" mediaPresentationDuration="PT10S"><Period>
            <AdaptationSet mimeType="video/mp4"><Representation id="v" bandwidth="1" codecs="avc1.4d401e"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="text/vtt" lang="en"><Label>English</Label><Representation id="s" bandwidth="1"><BaseURL>subs/en.vtt</BaseURL></Representation></AdaptationSet>
            </Period></MPD>"""
        val m = DashParser.parse(text, "https://cdn.example.com/v/manifest.mpd")!!
        assertEquals(listOf(SubtitleTrack("English", "en", "https://cdn.example.com/v/subs/en.vtt", playlist = false)), m.subtitles)
        assertEquals(listOf("v"), m.representations.map { it.id })
        assertEquals("pt-BR", Subtitles.safeTag("pt-BR"))
    }
}
