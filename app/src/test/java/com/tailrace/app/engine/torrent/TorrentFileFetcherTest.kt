package com.tailrace.app.engine.torrent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentFileFetcherTest {
    @Test
    fun torrentLinksByTypeNameOrAddress() {
        assertTrue(TorrentFileFetcher.isTorrentLink("https://example.org/get?id=1", "application/x-bittorrent", null))
        assertTrue(TorrentFileFetcher.isTorrentLink("https://example.org/get?id=1", "application/x-bittorrent; charset=binary", null))
        assertTrue(TorrentFileFetcher.isTorrentLink("https://example.org/get?id=1", "application/octet-stream", "attachment; filename=\"ubuntu.iso.torrent\""))
        assertTrue(TorrentFileFetcher.isTorrentLink("https://example.org/get?id=1", null, "attachment; filename*=UTF-8''a%20b.torrent"))
        assertTrue(TorrentFileFetcher.isTorrentLink("https://example.org/files/ubuntu.TORRENT?x=1#top", null, null))
    }

    @Test
    fun otherFilesAreNot() {
        assertFalse(TorrentFileFetcher.isTorrentLink("https://example.org/ubuntu.iso", "application/octet-stream", "attachment; filename=\"ubuntu.iso\""))
        assertFalse(TorrentFileFetcher.isTorrentLink("https://example.org/page?file=a.torrent", "text/html", null))
        assertFalse(TorrentFileFetcher.isTorrentLink("https://example.org/a.torrent.html", null, null))
    }

    @Test
    fun onlyABencodedDictionaryWithInfoIsATorrent() {
        val torrent = "d8:announce30:http://tracker.example/announce4:infod6:lengthi1e4:name1:a12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaaee"
        assertTrue(TorrentFileFetcher.looksLikeTorrent(torrent.toByteArray()))
        assertFalse(TorrentFileFetcher.looksLikeTorrent("<!doctype html><html>please log in 4:infod</html>".toByteArray()))
        assertFalse(TorrentFileFetcher.looksLikeTorrent("d3:foo3:bar3:bazi1ee".toByteArray()))
        assertFalse(TorrentFileFetcher.looksLikeTorrent(ByteArray(0)))
    }
}
