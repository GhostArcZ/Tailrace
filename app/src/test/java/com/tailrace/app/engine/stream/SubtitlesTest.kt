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
            Subtitles.join(listOf(Subtitles.Piece(first, 0.0, 6.0), Subtitles.Piece(second, 6.0, 6.0))),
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

    private fun vtt(vararg cues: String, map: String? = null) = "WEBVTT\n" + (map?.let { "X-TIMESTAMP-MAP=$it\n" } ?: "") + "\n" + cues.joinToString("\n\n") + "\n"

    private fun cuesOf(text: String?) = text!!.lines().filter { "-->" in it }.map { it.substringBefore(" -->") }

    @Test
    fun aLineOnScreenAcrossPiecesIsKeptOnce() {
        val joined = Subtitles.join(
            listOf(
                Subtitles.Piece(vtt("00:04.000 --> 00:08.000\nLong line"), 0.0, 6.0),
                Subtitles.Piece(vtt("00:04.000 --> 00:08.000\nLong line", "00:09.000 --> 00:10.000\nNext"), 6.0, 6.0),
                // Cut where the pieces meet instead of repeated.
                Subtitles.Piece(vtt("00:12.000 --> 00:18.000\nSplit"), 12.0, 6.0),
                Subtitles.Piece(vtt("00:18.000 --> 00:20.000\nSplit"), 18.0, 6.0),
            ),
        )
        assertEquals(
            "WEBVTT\n\n00:00:04.000 --> 00:00:08.000\nLong line\n\n00:00:09.000 --> 00:00:10.000\nNext\n\n00:00:12.000 --> 00:00:20.000\nSplit\n",
            joined,
        )
    }

    @Test
    fun aLineSaidTwiceInOnePieceStaysTwice() {
        val piece = Subtitles.Piece(vtt("00:01.000 --> 00:02.000\nNo!", "00:02.000 --> 00:03.000\nNo!"), 0.0, 6.0)
        assertEquals(2, cuesOf(Subtitles.join(listOf(piece, Subtitles.Piece(vtt(), 6.0, 6.0)))).size)
    }

    @Test
    fun timesThatStartOverWithEachPieceAreMovedToWhereItPlays() {
        val piece = vtt("00:01.000 --> 00:02.000\nA")
        val other = vtt("00:01.500 --> 00:02.000\nB")
        assertEquals(listOf("00:00:01.000", "00:00:07.500"), cuesOf(Subtitles.join(listOf(Subtitles.Piece(piece, 0.0, 6.0), Subtitles.Piece(other, 6.0, 6.0)))))
    }

    @Test
    fun theTimestampMapSaysHowFarAPieceIsMoved() {
        val first = vtt("00:01.000 --> 00:02.000\nA", map = "MPEGTS:900000,LOCAL:00:00:00.000")
        val second = vtt("00:01.000 --> 00:02.000\nB", map = "LOCAL:00:00:00.000,MPEGTS:1440000")
        assertEquals(listOf("00:00:01.000", "00:00:07.000"), cuesOf(Subtitles.join(listOf(Subtitles.Piece(first, 0.0, 6.0), Subtitles.Piece(second, 6.0, 6.0)))))
    }

    @Test
    fun aDashPeriodsTimesCountFromItsStart() {
        val parts = listOf(
            StreamPart("a", 100.0),
            StreamPart("b", 50.0, discontinuity = true, skippedSec = 30.0),
            StreamPart("c", 50.0, skippedSec = 30.0),
        )
        val texts = listOf(vtt("00:50.000 --> 00:51.000\nA"), vtt("00:10.000 --> 00:11.000\nB"), vtt("01:00.000 --> 01:01.000\nC"))
        assertEquals(listOf("00:00:50.000", "00:02:20.000", "00:03:10.000"), cuesOf(Subtitles.join(Subtitles.pieces(parts, texts))))
    }

    @Test
    fun whatIsNotWebVttIsNoSubtitleFile() {
        assertEquals(null, Subtitles.join(listOf(Subtitles.Piece("\u0000\u0000\u0000\u0018styp", 0.0, 6.0), Subtitles.Piece("x", 6.0, 6.0))))
        assertEquals(null, Subtitles.join(listOf(Subtitles.Piece("<tt xmlns=\"http://www.w3.org/ns/ttml\"/>"))))
    }

    @Test
    fun stylesOfEveryPieceComeBeforeTheLines() {
        val styled = "WEBVTT\n\nSTYLE\n::cue { color: red }\n\n1\n00:01.000 --> 00:02.000 line:0\nA\n"
        val joined = Subtitles.join(listOf(Subtitles.Piece(styled, 0.0, 6.0), Subtitles.Piece(styled.replace("00:0", "00:1"), 6.0, 60.0)))!!
        assertEquals(1, Regex("STYLE").findAll(joined).count())
        assertEquals(true, "1\n00:00:01.000 --> 00:00:02.000 line:0\nA" in joined)
    }
}
