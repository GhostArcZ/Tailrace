package com.tailrace.app.engine.torrent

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
        assertEquals("203.0.113.5" to 6881, parsePeer(" 203.0.113.5:6881 "))
        assertEquals("2001:db8::1" to 51413, parsePeer("[2001:db8::1]:51413"))
        assertNull(parsePeer("203.0.113.5"))
        assertNull(parsePeer("203.0.113.5:0"))
        assertNull(parsePeer("2001:db8::1:6881"))
        val magnet = "magnet:?xt=urn:btih:abc&dn=x&tr=udp%3A%2F%2Ft1%3A1337%2Fannounce&tr=https://t2/announce"
        assertEquals("magnet:?xt=urn:btih:abc&dn=x&tr=https://t2/announce", withoutTracker(magnet, "udp://t1:1337/announce"))
        assertEquals("magnet:?xt=urn:btih:abc&dn=x&tr=udp%3A%2F%2Ft1%3A1337%2Fannounce", withoutTracker(magnet, "https://t2/announce"))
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

    @Test
    fun lengthsAndNumbersThatAreNoneAreRefused() {
        for (bad in listOf("2147483647:a", "-1:a", "+1:a", ":a", "ie", "i-e", "i+5e", "d1:a2147483647:be", "l1:a")) {
            assertThrows(bad, Exception::class.java) { Bencode.decode(bad.toByteArray()) }
        }
        assertThrows(Exception::class.java) { Bencode.rawValues("d1:a2147483647:be".toByteArray()) }
        assertEquals(-5L, Bencode.decode("i-5e".toByteArray()))
        assertEquals(setOf("a", "b"), Bencode.rawValues("d1:ali1e1:xd1:yi2eee1:bi3ee".toByteArray()).keys)
    }

    /** A tree of eight blocks and four pieces, kept whole, as leaves alone, and with the pieces' level left out. */
    @Test
    fun aPieceLayerIsTheSameHoweverMuchOfTheTreeWasKept() {
        fun sha(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b)
        val leaves = 8
        val nodes = arrayOfNulls<ByteArray>(2 * leaves - 1)
        // The last two blocks are past the end of the file.
        for (i in 0 until leaves) nodes[leaves - 1 + i] = if (i < 6) sha(byteArrayOf(i.toByte())) else ByteArray(32)
        for (i in leaves - 2 downTo 0) nodes[i] = sha(nodes[2 * i + 1]!! + nodes[2 * i + 2]!!)
        val root = nodes[0]!!
        fun kept(wanted: (Int) -> Boolean): Map<*, *> {
            val mask = ByteArray((nodes.size + 7) / 8)
            var hashes = ByteArray(0)
            nodes.forEachIndexed { i, node ->
                if (!wanted(i)) return@forEachIndexed
                mask[i / 8] = (mask[i / 8].toInt() or (0x80 shr i % 8)).toByte()
                hashes += node!!
            }
            return mapOf("hashes" to hashes, "mask" to mask)
        }
        val layer = nodes[3]!! + nodes[4]!! + nodes[5]!!
        assertArrayEquals(layer, PieceLayers.layerOf(mapOf("hashes" to nodes.fold(ByteArray(0)) { all, n -> all + n!! }), leaves, 2, 3, root))
        assertArrayEquals(layer, PieceLayers.layerOf(kept { it >= 7 }, leaves, 2, 3, root))
        assertArrayEquals(layer, PieceLayers.layerOf(kept { it == 0 || it >= 7 && it < 13 }, leaves, 2, 3, root))
        assertArrayEquals(layer, PieceLayers.layerOf(kept { it in 3..6 }, leaves, 2, 3, root))
        assertNull("another file's", PieceLayers.layerOf(kept { it >= 7 }, leaves, 2, 3, ByteArray(32)))
    }
}
