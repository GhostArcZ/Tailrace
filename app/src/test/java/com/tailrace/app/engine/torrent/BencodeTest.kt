package com.tailrace.app.engine.torrent

import com.tailrace.app.engine.DownloadEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BencodeTest {
    private val info = "d6:lengthi5e4:name5:a.bin12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaae"

    @Test
    fun rawValuesKeepTheInfoDictionaryByteForByte() {
        val resume = "d11:active_timei7e4:info${info}8:trackersll3:udpeee".toByteArray(Charsets.ISO_8859_1)
        val raw = Bencode.rawValues(resume)
        assertArrayEquals(info.toByteArray(Charsets.ISO_8859_1), raw["info"])
        assertEquals(7L, Bencode.decode(raw.getValue("active_time")))
    }

    @Test
    fun aTorrentFileFromResumeData() {
        val resume = "d4:info${info}e".toByteArray(Charsets.ISO_8859_1)
        val file = TorrentFileWriter.fromResume(
            resume,
            trackers = listOf(listOf("udp://t1:1337/announce", "udp://t2:1337/announce"), listOf("https://t3/announce")),
            urlSeeds = listOf("https://mirror/"),
            comment = "hi",
            createdBy = "maker",
            creationDate = 1700000000,
        )!!
        @Suppress("UNCHECKED_CAST")
        val torrent = Bencode.decode(file) as Map<String, Any>
        assertEquals(listOf("announce", "announce-list", "comment", "created by", "creation date", "info", "url-list"), torrent.keys.toList())
        assertEquals("udp://t1:1337/announce", String(torrent["announce"] as ByteArray))
        assertEquals(1700000000L, torrent["creation date"])
        // The info dictionary is unchanged, so the info-hash is the torrent's own.
        assertArrayEquals(info.toByteArray(Charsets.ISO_8859_1), Bencode.encode(torrent.getValue("info")))
        assertNull(TorrentFileWriter.fromResume("d4:name1:ae".toByteArray(), emptyList(), emptyList(), null, null, null))
    }

    @Test
    fun peersAndTrackersInMagnetLinks() {
        assertEquals("203.0.113.5" to 6881, DownloadEngine.parsePeer(" 203.0.113.5:6881 "))
        assertEquals("2001:db8::1" to 51413, DownloadEngine.parsePeer("[2001:db8::1]:51413"))
        assertNull(DownloadEngine.parsePeer("203.0.113.5"))
        assertNull(DownloadEngine.parsePeer("203.0.113.5:0"))
        assertNull(DownloadEngine.parsePeer("2001:db8::1:6881"))
        val magnet = "magnet:?xt=urn:btih:abc&dn=x&tr=udp%3A%2F%2Ft1%3A1337%2Fannounce&tr=https://t2/announce"
        assertEquals("magnet:?xt=urn:btih:abc&dn=x&tr=https://t2/announce", DownloadEngine.withoutTracker(magnet, "udp://t1:1337/announce"))
        assertEquals("magnet:?xt=urn:btih:abc&dn=x&tr=udp%3A%2F%2Ft1%3A1337%2Fannounce", DownloadEngine.withoutTracker(magnet, "https://t2/announce"))
    }

    @Test
    fun v2AndHybridTorrentsAreToldApart() {
        val v1 = "d4:info${info}e".toByteArray(Charsets.ISO_8859_1)
        val hybridInfo = "d9:file treed5:a.bind0:d6:lengthi5eeee6:lengthi5e12:meta versioni2e4:name5:a.bin12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaae"
        val hybrid = "d4:info${hybridInfo}e".toByteArray(Charsets.ISO_8859_1)
        org.junit.Assert.assertFalse(TorrentFileWriter.isV2(v1))
        org.junit.Assert.assertTrue(TorrentFileWriter.isV2(hybrid))
        org.junit.Assert.assertFalse(TorrentFileWriter.isV2("not bencode".toByteArray()))
    }

    /**
     * A hybrid torrent's resume data as libtorrent 2 saved it on a device (block hashes only, in
     * a mask): the file written from it has the very piece layers the torrent was made with.
     */
    @Test
    fun aV2TorrentFileGetsItsPieceLayersBack() {
        val resume = javaClass.getResourceAsStream("/torrent/hybrid.resume")!!.readBytes()
        val original = Bencode.decode(javaClass.getResourceAsStream("/torrent/hybrid.torrent")!!.readBytes()) as Map<*, *>
        val written = TorrentFileWriter.fromResume(resume, emptyList(), emptyList(), null, null, null)!!
        val file = Bencode.decode(written) as Map<*, *>
        val expected = original["piece layers"] as Map<*, *>
        val layers = file["piece layers"] as Map<*, *>
        assertEquals(expected.keys, layers.keys)
        expected.forEach { (root, hashes) -> assertArrayEquals(hashes as ByteArray, layers[root] as ByteArray) }
        // The info dictionary byte for byte: the same info-hashes (v1 and v2).
        assertArrayEquals(Bencode.rawValues(javaClass.getResourceAsStream("/torrent/hybrid.torrent")!!.readBytes())["info"], Bencode.rawValues(written)["info"])
    }

    /** Read by a function that calls itself: a file of nothing but "l" would run it out of stack. */
    @Test
    fun aFileNestedWithoutEndIsRefused() {
        val deep = "l".repeat(1_000_000).toByteArray()
        assertThrows(Bencode.FormatException::class.java) { Bencode.decode(deep) }
        assertThrows(Bencode.FormatException::class.java) { Bencode.rawValues("d1:a".toByteArray() + deep) }
        Bencode.decode(("l".repeat(100) + "e".repeat(100)).toByteArray())
        // Side by side is no nesting.
        Bencode.decode(("l" + "le".repeat(1_000) + "e").toByteArray())
    }

    @Test
    fun aTreeSmallerThanItsFileIsRefusedBeforeItIsRead() {
        val tree = mapOf("hashes" to ByteArray(32), "mask" to ByteArray(1))
        assertNull(PieceLayers.layerOf(tree, leaves = 1 shl 29, blocksPerPiece = 4, pieces = 1, root = ByteArray(32)))
        assertNull(PieceLayers.layerOf(tree - "mask", leaves = 1 shl 29, blocksPerPiece = 4, pieces = 1, root = ByteArray(32)))
    }

    @Test
    fun aTreeOfAnotherFileIsNotTaken() {
        val resume = Bencode.decode(javaClass.getResourceAsStream("/torrent/hybrid.resume")!!.readBytes()) as Map<*, *>
        val tree = (resume["trees"] as List<*>).first { ((it as Map<*, *>)["hashes"] as ByteArray).isNotEmpty() } as Map<*, *>
        assertNull(PieceLayers.layerOf(tree, leaves = 256, blocksPerPiece = 4, pieces = 46, root = ByteArray(32)))
    }
}
