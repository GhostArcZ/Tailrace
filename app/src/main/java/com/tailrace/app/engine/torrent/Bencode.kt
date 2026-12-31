package com.tailrace.app.engine.torrent

import java.io.ByteArrayOutputStream

/**
 * Just enough bencoding (BitTorrent's format) to read a torrent's resume data and write a
 * `.torrent` file from it: libtorrent4j can't hand out a torrent's metadata as a file.
 *
 * Decoded values are [Long], [ByteArray] (strings), [List] and [Map] (keys as Latin-1 strings, so
 * any bytes survive); [rawValues] gives a dictionary's values as the exact bytes they were.
 */
object Bencode {
    class FormatException(message: String) : Exception(message)

    fun decode(bytes: ByteArray): Any = Reader(bytes).run { value().also { if (pos != bytes.size) throw FormatException("trailing data") } }

    /** The top-level dictionary's values, each as its own bencoded bytes (an `info` dictionary kept byte for byte). */
    fun rawValues(bytes: ByteArray): Map<String, ByteArray> {
        val reader = Reader(bytes)
        if (reader.peek() != 'd'.code) throw FormatException("not a dictionary")
        reader.pos++
        val out = LinkedHashMap<String, ByteArray>()
        while (reader.peek() != 'e'.code) {
            val key = String(reader.string(), Charsets.ISO_8859_1)
            val start = reader.pos
            reader.skip()
            out[key] = bytes.copyOfRange(start, reader.pos)
        }
        return out
    }

    /** Encodes [value]: [Long]/[Int], [ByteArray], [String] (UTF-8), [List], [Map] (keys sorted), or [Raw] as is. */
    fun encode(value: Any): ByteArray = ByteArrayOutputStream().also { write(it, value) }.toByteArray()

    /** Bytes that are bencoded already, written unchanged. */
    class Raw(val bytes: ByteArray)

    private fun write(out: ByteArrayOutputStream, value: Any) {
        when (value) {
            is Raw -> out.write(value.bytes)
            is Int -> out.write("i${value}e".toByteArray())
            is Long -> out.write("i${value}e".toByteArray())
            is String -> write(out, value.toByteArray(Charsets.UTF_8))
            is ByteArray -> {
                out.write("${value.size}:".toByteArray())
                out.write(value)
            }
            is List<*> -> {
                out.write('l'.code)
                value.forEach { write(out, it ?: throw FormatException("null in list")) }
                out.write('e'.code)
            }
            is Map<*, *> -> {
                out.write('d'.code)
                // Keys in raw byte order, as the format wants.
                value.entries.map { (k, v) -> (k as String).toByteArray(Charsets.ISO_8859_1) to v }
                    .sortedWith { a, b -> compareBytes(a.first, b.first) }
                    .forEach { (k, v) ->
                        write(out, k)
                        write(out, v ?: throw FormatException("null value"))
                    }
                out.write('e'.code)
            }
            else -> throw FormatException("can't encode ${value::class.java.simpleName}")
        }
    }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val c = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (c != 0) return c
        }
        return a.size - b.size
    }

    /** Lists and dictionaries within each other: libtorrent reads no torrent deeper than 100. More would run out of stack. */
    private const val MAX_DEPTH = 200

    private class Reader(val bytes: ByteArray) {
        var pos = 0
        private var depth = 0

        private fun enter() {
            pos++
            if (++depth > MAX_DEPTH) throw FormatException("nested too deeply")
        }

        private fun leave() {
            pos++
            depth--
        }

        fun peek(): Int = if (pos < bytes.size) bytes[pos].toInt() and 0xff else throw FormatException("unexpected end")

        fun value(): Any = when (val c = peek()) {
            'i'.code -> integer()
            'l'.code -> {
                enter()
                val list = ArrayList<Any>()
                while (peek() != 'e'.code) list += value()
                leave()
                list
            }
            'd'.code -> {
                enter()
                val map = LinkedHashMap<String, Any>()
                while (peek() != 'e'.code) map[String(string(), Charsets.ISO_8859_1)] = value()
                leave()
                map
            }
            in '0'.code..'9'.code -> string()
            else -> throw FormatException("unexpected '${c.toChar()}'")
        }

        fun string(): ByteArray {
            val length = stringLength()
            return bytes.copyOfRange(pos, pos + length).also { pos += length }
        }

        /** Reads a string's length and stands at its first byte; it is all there. */
        private fun stringLength(): Int {
            val colon = indexOf(':'.code, pos)
            if (colon == pos || (pos until colon).any { bytes[it] !in '0'.code.toByte()..'9'.code.toByte() }) throw FormatException("bad length")
            val length = String(bytes, pos, colon - pos, Charsets.US_ASCII).toIntOrNull() ?: throw FormatException("bad length")
            if (length > bytes.size - colon - 1) throw FormatException("string too long")
            pos = colon + 1
            return length
        }

        /** [value], without making anything of it. */
        fun skip() {
            when (peek()) {
                'i'.code -> integer()
                'l'.code -> {
                    enter()
                    while (peek() != 'e'.code) skip()
                    leave()
                }
                'd'.code -> {
                    enter()
                    while (peek() != 'e'.code) {
                        skipString()
                        skip()
                    }
                    leave()
                }
                else -> skipString()
            }
        }

        private fun skipString() {
            pos = stringLength() + pos
        }

        private fun integer(): Long {
            val end = indexOf('e'.code, pos + 1)
            // Zeros in front are let through, as libtorrent does; a plus isn't bencoding.
            if (bytes[pos + 1] == '+'.code.toByte()) throw FormatException("bad integer")
            val number = String(bytes, pos + 1, end - pos - 1, Charsets.US_ASCII).toLongOrNull() ?: throw FormatException("bad integer")
            pos = end + 1
            return number
        }

        private fun indexOf(c: Int, from: Int): Int {
            for (i in from until bytes.size) if ((bytes[i].toInt() and 0xff) == c) return i
            throw FormatException("unexpected end")
        }
    }
}

/** Builds a `.torrent` file from a torrent's resume data: its `info` dictionary as it was, its trackers and web seeds. */
object TorrentFileWriter {
    /** Whether the torrent in this resume data is v2 or hybrid (its info says "meta version" 2). */
    fun isV2(resume: ByteArray): Boolean = runCatching { Bencode.rawValues(resume)["info"]?.let(::isV2Info) }.getOrNull() ?: false

    private fun isV2Info(info: ByteArray): Boolean =
        runCatching { Bencode.rawValues(info)["meta version"]?.contentEquals("i2e".toByteArray()) }.getOrNull() ?: false

    /**
     * Null when the resume data has no `info` dictionary (a magnet link whose file list isn't
     * known), or (v2) when its hash trees don't give every file's piece hashes.
     */
    fun fromResume(resume: ByteArray, trackers: List<List<String>>, urlSeeds: List<String>, comment: String?, createdBy: String?, creationDate: Long?): ByteArray? {
        val raw = runCatching { Bencode.rawValues(resume) }.getOrNull() ?: return null
        val info = raw["info"] ?: return null
        val tiers = trackers.map { tier -> tier.filter { it.isNotBlank() } }.filter { it.isNotEmpty() }
        val torrent = LinkedHashMap<String, Any>()
        tiers.firstOrNull()?.firstOrNull()?.let { torrent["announce"] = it }
        if (tiers.isNotEmpty()) torrent["announce-list"] = tiers
        comment?.takeIf { it.isNotBlank() }?.let { torrent["comment"] = it }
        createdBy?.takeIf { it.isNotBlank() }?.let { torrent["created by"] = it }
        creationDate?.takeIf { it > 0 }?.let { torrent["creation date"] = it }
        if (urlSeeds.isNotEmpty()) torrent["url-list"] = urlSeeds
        torrent["info"] = Bencode.Raw(info)
        if (isV2Info(info)) {
            // A v2 file also carries each file's piece hashes ("piece layers"), outside its info.
            val decoded = runCatching {
                mapOf("info" to Bencode.decode(info), "trees" to raw["trees"]?.let(Bencode::decode))
            }.getOrNull() ?: return null
            val layers = PieceLayers.fromResume(decoded) ?: return null
            if (layers.isNotEmpty()) torrent["piece layers"] = layers
        }
        return Bencode.encode(torrent)
    }
}

/**
 * A v2 torrent's "piece layers", rebuilt from the hash trees libtorrent keeps in resume data
 * (`trees`: per file, the tree's nodes that are known, mostly its 16 KiB blocks' hashes, and a
 * mask saying which). libtorrent's own `write_torrent_file` refuses those trees ("a piece layer
 * is invalid"), so each file's tree is built up here to its pieces' level, and only kept when it
 * adds up to the file's own `pieces root`.
 */
internal object PieceLayers {
    private const val BLOCK = 16 * 1024L
    private const val HASH = 32

    /** Each file longer than a piece: its pieces root (as a Latin-1 key) to its pieces' hashes. Null when one can't be rebuilt. */
    fun fromResume(resume: Map<*, *>): Map<String, ByteArray>? {
        val info = resume["info"] as? Map<*, *> ?: return null
        val pieceLength = info["piece length"] as? Long ?: return null
        if (pieceLength < BLOCK || pieceLength % BLOCK != 0L) return null
        val files = ArrayList<Pair<Long, ByteArray>>()
        fun walk(tree: Map<*, *>) {
            for ((name, node) in tree) {
                val entry = node as? Map<*, *> ?: continue
                if (name == "") {
                    val length = entry["length"] as? Long ?: 0
                    val root = entry["pieces root"] as? ByteArray
                    // A file of one piece has no layer: its root is its piece's hash.
                    if (root != null && root.size == HASH && length > pieceLength) files += length to root
                } else {
                    walk(entry)
                }
            }
        }
        walk(info["file tree"] as? Map<*, *> ?: return null)
        if (files.isEmpty()) return emptyMap()
        val trees = (resume["trees"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        val out = LinkedHashMap<String, ByteArray>()
        for ((length, root) in files) {
            // More than any tree in memory could be for; adding to it can't go past the largest number either.
            if (length > BLOCK * (Int.MAX_VALUE / 8)) return null
            val blocks = (length + BLOCK - 1) / BLOCK
            val leaves = Integer.highestOneBit(blocks.toInt()).let { if (it < blocks) it shl 1 else it }
            val pieces = ((length + pieceLength - 1) / pieceLength).toInt()
            // Told apart by their roots alone, mostly: no tree is built up for a file it isn't of.
            val layer = trees.filter { mayBe(it, root) }.firstNotNullOfOrNull { layerOf(it, leaves, (pieceLength / BLOCK).toInt(), pieces, root) } ?: return null
            out[String(root, Charsets.ISO_8859_1)] = layer
        }
        return out
    }

    /** False when [tree] says its root, and it isn't [root]. */
    private fun mayBe(tree: Map<*, *>, root: ByteArray): Boolean {
        val hashes = tree["hashes"] as? ByteArray ?: return false
        val mask = tree["mask"] as? ByteArray
        val saysRoot = mask == null || mask.isEmpty() || mask[0].toInt() and 0x80 != 0
        return !saysRoot || hashes.size >= HASH && root.indices.all { hashes[it] == root[it] }
    }

    /** The first [pieces] hashes of the pieces' level of [tree], when its root is [root]; null for another file's tree. */
    fun layerOf(tree: Map<*, *>, leaves: Int, blocksPerPiece: Int, pieces: Int, root: ByteArray): ByteArray? {
        val hashes = tree["hashes"] as? ByteArray ?: return null
        if (hashes.isEmpty() || hashes.size % HASH != 0) return null
        val total = 2 * leaves - 1
        val mask = (tree["mask"] as? ByteArray)?.takeIf { it.isNotEmpty() }
        // Checked before anything as big as the file says it is gets made.
        val fits = if (mask == null) hashes.size / HASH == total else mask.size == (total + 7) / 8
        if (!fits || blocksPerPiece > leaves) return null
        val known = KnownNodes(hashes, mask)
        if (known.count(total) * HASH != hashes.size.toLong()) return null
        val width = leaves / blocksPerPiece
        if (pieces > width) return null
        // The pieces' level, each worked out by itself from its own blocks: a big file's whole tree
        // would take hundreds of megabytes. Level of width w starts at node w - 1.
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        val layer = ByteArray(width * HASH)
        for (i in 0 until width) known.node(width - 1 + i, leaves, sha, layer, i * HASH)
        // Up from there to the root, level by level; a node libtorrent kept is taken as it is.
        var level = layer.copyOf()
        var w = width
        while (w > 1) {
            w /= 2
            for (j in 0 until w) {
                if (known.copyTo(w - 1 + j, level, j * HASH)) continue
                sha.update(level, 2 * j * HASH, 2 * HASH)
                sha.digest(level, j * HASH, HASH)
            }
        }
        if (!root.indices.all { level[it] == root[it] }) return null
        return layer.copyOf(pieces * HASH)
    }

    /** The nodes of a tree that libtorrent kept: all of them, or those [mask] has a bit set for, one after another in [hashes]. */
    private class KnownNodes(private val hashes: ByteArray, private val mask: ByteArray?) {
        /** How many are known before each byte of the mask. */
        private val before: IntArray? = mask?.let { m ->
            var n = 0
            IntArray(m.size) { i -> n.also { n += Integer.bitCount(m[i].toInt() and 0xff) } }
        }

        /** How many of the first [total] nodes are known. */
        fun count(total: Int): Long {
            if (mask == null || before == null) return total.toLong()
            // Bits past the last node mean nothing.
            val used = if (total % 8 == 0) 0xff else 0xff shl (8 - total % 8) and 0xff
            return before.last() + Integer.bitCount(mask.last().toInt() and used).toLong()
        }

        /** Puts node [i] into [out] at [at]; false when it isn't known. */
        fun copyTo(i: Int, out: ByteArray, at: Int): Boolean {
            val place = if (mask == null || before == null) {
                i
            } else {
                val byte = mask[i / 8].toInt() and 0xff
                val bit = 7 - i % 8
                if (byte shr bit and 1 == 0) return false
                before[i / 8] + Integer.bitCount(byte shr (bit + 1))
            }
            hashes.copyInto(out, at, place * HASH, (place + 1) * HASH)
            return true
        }

        /** Puts node [i] into [out], from the two below it when it isn't known; a block past the file's end is zeros, as BEP 52 says. */
        fun node(i: Int, leaves: Int, sha: java.security.MessageDigest, out: ByteArray, at: Int) {
            if (copyTo(i, out, at)) return
            if (i >= leaves - 1) {
                out.fill(0, at, at + HASH)
                return
            }
            val pair = ByteArray(2 * HASH)
            node(2 * i + 1, leaves, sha, pair, 0)
            node(2 * i + 2, leaves, sha, pair, HASH)
            sha.update(pair)
            sha.digest(out, at, HASH)
        }
    }
}
