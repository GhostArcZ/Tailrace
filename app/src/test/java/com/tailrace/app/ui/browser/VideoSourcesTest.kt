package com.tailrace.app.ui.browser

import com.tailrace.app.data.repository.historyKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class VideoSourcesTest {
    @Test
    fun videoFilesAreRecognisedByTheirExtension() {
        for (url in listOf(
            "https://cdn.example.com/a/clip.mp4",
            "http://example.com/clip.WEBM",
            "https://example.com/dl/movie.mkv?token=abc&x=1",
            "https://example.com/v.m4v#t=10",
        )) assertTrue(url, VideoSources.isVideoFileUrl(url))
        for (url in listOf(
            "https://example.com/page.html",
            "https://example.com/watch?v=abc",
            "https://example.com/pic.jpg",
            "https://example.com/",
            "blob:https://example.com/3f5a",
            "data:video/mp4;base64,AAAA",
            "file:///sdcard/clip.mp4",
        )) assertFalse(url, VideoSources.isVideoFileUrl(url))
    }

    @Test
    fun aVideoElementsSourceNeedsNoExtensionButMustBeAFile() {
        assertTrue(VideoSources.isSavableMediaUrl("https://example.com/stream?id=7"))
        assertTrue(VideoSources.isSavableMediaUrl("https://example.com/a.mp4"))
        // Playlists describe a stream in pieces, and a blob has no file behind it.
        assertFalse(VideoSources.isSavableMediaUrl("https://example.com/live/index.m3u8"))
        assertFalse(VideoSources.isSavableMediaUrl("https://example.com/manifest.mpd?x=1"))
        assertFalse(VideoSources.isSavableMediaUrl("blob:https://example.com/3f5a"))
        assertFalse(VideoSources.isSavableMediaUrl(""))
    }

    @Test
    fun theScriptsResultIsReadBack() {
        // What evaluateJavascript hands over: a JSON string holding the JSON object.
        val scan = VideoSources.readScan("\"{\\\"t\\\":\\\"  Lecture 3:\\\\n  Sorting  \\\",\\\"v\\\":[\\\"https://a.example/v.mp4\\\",\\\"https://b.example/w.webm\\\"]}\"")
        assertEquals("Lecture 3: Sorting", scan.title)
        assertEquals(listOf("https://a.example/v.mp4", "https://b.example/w.webm"), scan.urls)
        assertNull("a page with no title", VideoSources.readScan("\"{\\\"t\\\":\\\"\\\",\\\"v\\\":[]}\"").title)
        for (bad in listOf("null", null, "not json at all", "\"[]\"", "\"{}\"")) {
            assertEquals(VideoSources.PageScan(null, emptyList()), VideoSources.readScan(bad))
        }
    }

    @Test
    fun theNameIsTheFileOrTheHost() {
        assertEquals("clip.mp4", VideoSources.displayName("https://cdn.example.com/a/b/clip.mp4?x=1"))
        assertEquals("cdn.example.com", VideoSources.displayName("https://cdn.example.com/"))
        assertEquals("example.com", VideoSource("https://example.com/v.mp4", null).host)
    }

    @Test
    fun historyKeepsOnePageOncePerAddress() {
        assertEquals("https://example.com/a?b=1", historyKey("https://example.com/a?b=1#section"))
        assertEquals("https://example.com/a?b=1", historyKey("https://example.com/a?b=1"))
        assertNull(historyKey("about:blank"))
        assertNull(historyKey("javascript:alert(1)"))
        assertNull(historyKey("blob:https://example.com/x"))
        assertNull(historyKey(""))
    }
}
