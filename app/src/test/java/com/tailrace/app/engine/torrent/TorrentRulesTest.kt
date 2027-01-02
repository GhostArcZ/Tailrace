package com.tailrace.app.engine.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentRulesTest {
    @Test
    fun `libtorrent keeps fewer files open where Android allows fewer`() {
        assertEquals(341, filePool(1_024))
        assertEquals(40, filePool(60))
        assertEquals(filePool(32_768), filePool(1_000_000))
        assertTrue(filePool(32_768) >= filePool(1_024))
    }

    @Test
    fun `a tracker needs a host`() {
        assertTrue(isTrackerUrl("udp://t.example:1337/announce"))
        assertTrue(isTrackerUrl("https://user@t.example/announce"))
        assertTrue(isTrackerUrl("udp://[2001:db8::1]:1337"))
        for (bad in listOf("udp://", "udp://:1337/announce", "http:///announce", "wss://t.example", "t.example", "udp://a b/announce")) assertFalse(bad, isTrackerUrl(bad))
    }

    @Test
    fun `what a closed connection had sent stays counted, once`() {
        val sent = SentBytes()
        assertEquals(100, sent.with(listOf("a:1" to 60L, "b:1" to 40L)))
        // One closed, the other went on.
        assertEquals(130, sent.with(listOf("a:1" to 90L)))
        assertEquals(130, sent.with(emptyList()))
        assertEquals(135, sent.with(listOf("a:1" to 5L)))
        // Its count started over under the same address.
        assertEquals(137, sent.with(listOf("a:1" to 2L)))
    }
}
