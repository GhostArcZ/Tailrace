package com.tailrace.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which addresses are one video, and which video is meant. */
class PageVideosTest {
    private val cdn = "https://cdn.example.com"

    private fun videos(vararg files: Pair<String, VideoDetails>, together: List<Set<String>> = emptyList()): List<PageVideo> {
        val details = files.associate { "$cdn/${it.first}" to it.second }
        return PageVideos.of(details.keys.map { VideoSource(it, null) }, details, together) { null }
    }

    private fun file(height: Int?, seconds: Double?, bytes: Long = (height ?: 100) * 1_000L) =
        VideoDetails(quality = height?.let { "${it}p" }, durationSec = seconds, sizeBytes = bytes, height = height)

    private fun List<PageVideo>.names() = map { video -> video.sources.map { it.url.removePrefix("$cdn/") } }

    @Test
    fun filesThatDifferOnlyInQualityAndAreAsLongAreOneVideo() {
        val found = videos("ridge-480p.mp4" to file(480, 754.0), "ridge-1080p.mp4" to file(1080, 754.4), "ridge-720p.mp4" to file(720, 754.2))
        assertEquals(listOf(listOf("ridge-1080p.mp4", "ridge-720p.mp4", "ridge-480p.mp4")), found.names())
        assertEquals(754.4, found.single().durationSec!!, 0.0)
        // The same height at two frame rates.
        assertEquals(1, videos("ridge-1080p60.mp4" to file(1080, 60.0), "ridge-1080p.mp4" to file(1080, 60.0)).size)
        assertEquals(1, videos("ridge-1080p-60fps.mp4" to file(1080, 60.0), "ridge-1080p-30fps.mp4" to file(1080, 60.0), "ridge-720p.mp4" to file(720, 60.0)).size)
        assertEquals(1, videos("ridge_60fps.mp4" to file(1080, 60.0), "ridge_30fps.mp4" to file(1080, 60.0)).size)
        // Wherever in the address the quality is.
        assertEquals(1, videos("720p/ridge.mp4" to file(720, 60.0), "1080p/ridge.mp4" to file(1080, 60.0)).size)
        assertEquals(1, videos("ridge_hd.mp4?t=1" to file(720, 60.0), "ridge_sd.mp4?t=2" to file(360, 60.0)).size)
        assertEquals(1, videos("ridge.1280x720.mp4" to file(720, 60.0), "ridge.640x360.mp4" to file(360, 60.0)).size)
    }

    @Test
    fun inDoubtTheyStayApart() {
        // Another length, or one that isn't known.
        assertEquals(2, videos("ridge-480p.mp4" to file(480, 754.0), "ridge-1080p.mp4" to file(1080, 700.0)).size)
        assertEquals(2, videos("ridge-480p.mp4" to file(480, null), "ridge-1080p.mp4" to file(1080, 754.0)).size)
        // Another name; a number that is no quality.
        assertEquals(2, videos("ridge-480p.mp4" to file(480, 754.0), "valley-1080p.mp4" to file(1080, 754.0)).size)
        assertEquals(2, videos("lesson-1.mp4" to file(720, 754.0), "lesson-2.mp4" to file(720, 754.0)).size)
        assertEquals(2, videos("shd.mp4" to file(720, 754.0), "ssd.mp4" to file(720, 754.0)).size)
        // The same address but for its query, which may be what names the video.
        assertEquals(2, videos("get-720.mp4?id=1" to file(720, 754.0), "get-720.mp4?id=2" to file(720, 754.0)).size)
    }

    @Test
    fun whatThePlayerListsTogetherIsOneVideo() {
        val found = videos(
            "a.webm" to file(null, null), "b.mp4" to file(null, null, bytes = 900_000), "c.mp4" to file(null, null),
            together = listOf(setOf("$cdn/a.webm", "$cdn/b.mp4", "$cdn/gone.mp4")),
        )
        assertEquals(listOf(listOf("b.mp4", "a.webm"), listOf("c.mp4")), found.names())
    }

    @Test
    fun aShortAdvertIsNotTheVideoMeant() {
        val advert = "advert.mp4" to file(720, 15.0)
        val film = "film.mp4" to file(1080, 754.0)
        val playing = Playback(active = "$cdn/advert.mp4", played = true)
        assertEquals("$cdn/film.mp4", PageVideos.meant(videos(advert, film), playing)?.id)
        // Several long ones: a page of videos, where the short one that plays was picked.
        assertEquals("$cdn/advert.mp4", PageVideos.meant(videos(advert, film, "other.mp4" to file(1080, 900.0)), playing)?.id)
        // Not much longer, or the one that plays is long itself.
        assertEquals("$cdn/advert.mp4", PageVideos.meant(videos(advert, "short.mp4" to file(1080, 40.0)), playing)?.id)
        assertEquals("$cdn/film.mp4", PageVideos.meant(videos("long.mp4" to file(720, 9_000.0), film), Playback("$cdn/film.mp4", played = true))?.id)
        assertNull(PageVideos.meant(videos(advert, film), Playback("$cdn/advert.mp4", played = false)))
    }

    @Test
    fun aNewLinkForTheSameVideoIsFoundInThePage() {
        val old = "https://cdn.example.com/v/ridge.mp4?expires=100&sig=aa"
        val page = """<script>var c={"file":"https:\/\/cdn.example.com\/v\/ridge.mp4?expires=200\u0026sig=bb","img":"/v/ridge.mp4.jpg"}</script>
            <a href="https://cdn.example.com/v/ridge.mp4?expires=300&amp;sig=cc">x</a> <a href='https://other.example.com/v/ridge.mp4?q=1'>y</a>
            <a href="//cdn.example.com/v/ridge.mp4?expires=400">z</a> $old"""
        assertEquals(
            listOf("https://cdn.example.com/v/ridge.mp4?expires=200&sig=bb", "https://cdn.example.com/v/ridge.mp4?expires=300&sig=cc", "https://cdn.example.com/v/ridge.mp4?expires=400"),
            VideoSources.sameIn(page, old),
        )
        assertEquals(emptyList<String>(), VideoSources.sameIn("<html></html>", old))
    }

    @Test
    fun aNameSaysWhichVideoItIs() {
        for (name in listOf("First snow on the pass", "Lecture 3", "The HD remaster", "Ünï – 東京")) assertEquals(name, VideoSources.videoName(name))
        for (none in listOf("Video player", "video", "Download", "Download 720p", "Watch now", "HD", "1080p", "mp4 (720p)", "720p MP4 45 MB", "clip-12.mp4", "12:34", "Play video", "Click here to download")) {
            assertNull(none, VideoSources.videoName(none))
        }
    }
}
