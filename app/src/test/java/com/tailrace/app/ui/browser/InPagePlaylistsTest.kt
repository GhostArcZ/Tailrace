package com.tailrace.app.ui.browser

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InPagePlaylistsTest {
    private val page = "https://site.example/watch/1"
    private val kept = LinkedHashMap<String, String>()
    private val found = ArrayList<String>()
    private val playlists = InPagePlaylists(
        keep = { text, _, dash -> "https://in-page.invalid/${kept.size}${if (dash) ".mpd" else ".m3u8"}".also { kept[it] = text } },
        onFound = { url, _ -> found += url },
    )

    private fun media(vararg pieces: String) =
        "#EXTM3U\n#EXT-X-TARGETDURATION:5\n" + pieces.joinToString("") { "#EXTINF:5,\n$it\n" } + "#EXT-X-ENDLIST\n"

    private val text get() = kept.getValue(found.last())

    @Test
    fun wholeAddressesAreReadAtOnce() {
        playlists.heard(media("https://cdn.example/a/1.ts", "https://cdn.example/a/2.ts"), page)
        assertEquals(1, found.size)
        assertTrue("https://cdn.example/a/2.ts" in text)
    }

    @Test
    fun namesWaitForThePieceThePageAsksForAndTakeItsToken() {
        playlists.heard("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:5,\nf0.m4s\n#EXTINF:5,\nf1.m4s?x=1\n#EXT-X-ENDLIST", page)
        assertTrue("nothing tells where the names are", found.isEmpty())
        playlists.requested("https://site.example/logo.png".toHttpUrl())
        assertTrue(found.isEmpty())
        playlists.requested("https://cdn.example/s/9/f0.m4s?token=abc".toHttpUrl())
        assertEquals(1, found.size)
        assertTrue(text, "URI=\"https://cdn.example/s/9/init.mp4?token=abc\"" in text)
        assertTrue(text, "https://cdn.example/s/9/f0.m4s?token=abc" in text)
        assertTrue("its own query stays", "https://cdn.example/s/9/f1.m4s?x=1" in text)
        playlists.requested("https://cdn.example/s/9/f1.m4s?token=abc".toHttpUrl())
        assertEquals("once", 1, found.size)
    }

    @Test
    fun aPieceAskedForBeforeThePlaylistWasHeardCounts() {
        playlists.requested("https://cdn.example/v/1.ts".toHttpUrl())
        playlists.heard(media("1.ts", "2.ts"), page)
        assertTrue("https://cdn.example/v/2.ts" in text)
    }

    @Test
    fun lookingAgainTakesThePagesOwnFolder() {
        playlists.heard(media("v/1.ts", "/w/2.ts"), page)
        assertTrue(found.isEmpty())
        playlists.settle()
        assertTrue("https://site.example/watch/v/1.ts" in text)
        assertTrue("https://site.example/w/2.ts" in text)
    }

    @Test
    fun anAnswersOwnAddressIsWhereItsNamesCountFrom() {
        playlists.heard(media("1.ts"), page, base = "https://api.example/v/7/get")
        assertTrue("https://api.example/v/7/1.ts" in text)
    }

    @Test
    fun aMasterOfBlobsWaitsForItsQualities() {
        val low = "blob:https://site.example/low"
        playlists.heard("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n$low", page, blob = "blob:https://site.example/master")
        assertTrue(found.isEmpty())
        playlists.heard(media("https://cdn.example/1.ts"), page, blob = low)
        assertEquals(2, found.size)
        assertTrue("the master names the kept one", text.endsWith(found.first()))
    }

    @Test
    fun aPlayersOwnCodeIsNoPlaylist() {
        playlists.heard("#EXTM3U\";if(!e){return t(\"#EXTINF\")}", page)
        playlists.heard("#EXTM3U", page)
        playlists.heard("<html><body>hello</body></html>", page)
        playlists.settle()
        assertTrue(found.isEmpty())
    }

    @Test
    fun theSamePlaylistWithOtherLineEndsIsTheSame() {
        playlists.heard("#EXTM3U\r\n#EXTINF:5,\r\nhttps://cdn.example/1.ts\r\n\r\n#EXT-X-ENDLIST\r\n", page)
        playlists.heard("#EXTM3U\n#EXTINF:5,\nhttps://cdn.example/1.ts\n#EXT-X-ENDLIST", page)
        assertEquals(1, kept.values.toSet().size)
    }

    @Test
    fun aDashManifestCountsFromItsPageUnlessItSays() {
        playlists.heard("<?xml version=\"1.0\"?><MPD type=\"static\"><Period><BaseURL>v/</BaseURL></Period></MPD>", page)
        assertTrue(text, "<MPD type=\"static\"><BaseURL>https://site.example/watch/1</BaseURL><Period>" in text)
        playlists.heard("<MPD><BaseURL>/dash/</BaseURL><Period></Period></MPD>", page)
        assertTrue(text, "<BaseURL>https://site.example/dash/</BaseURL>" in text)
        val own = "<MPD><BaseURL>https://cdn.example/</BaseURL><Period></Period></MPD>"
        playlists.heard(own, page)
        assertEquals(own, text)
    }

    @Test
    fun aNewPageForgets() {
        playlists.heard(media("1.ts"), page)
        playlists.clear()
        playlists.requested("https://cdn.example/1.ts".toHttpUrl())
        assertTrue(found.isEmpty())
    }
}
