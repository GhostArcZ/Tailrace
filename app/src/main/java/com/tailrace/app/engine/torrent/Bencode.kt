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
            reader.value()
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
            'i'.code -> {
                val end = indexOf('e'.code, pos + 1)
                String(bytes, pos + 1, end - pos - 1, Charsets.US_ASCII).toLongOrNull()?.also { pos = end + 1 } ?: throw FormatException("bad integer")
            }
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
            val colon = indexOf(':'.code, pos)
            val length = String(bytes, pos, colon - pos, Charsets.US_ASCII).toIntOrNull() ?: throw FormatException("bad length")
            if (length < 0 || colon + 1 + length > bytes.size) throw FormatException("string too long")
            return bytes.copyOfRange(colon + 1, colon + 1 + length).also { pos = colon + 1 + length }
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
    fun isV2(resume: ByteArray): Boolean = runCatching {
        val info = Bencode.rawValues(resume)["info"] ?: return false
        (Bencode.decode(info) as? Map<*, *>)?.get("meta version") == 2L
    }.getOrDefault(false)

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
        if (isV2(resume)) {
            // A v2 file also carries each file's piece hashes ("piece layers"), outside its info.
            val decoded = runCatching { Bencode.decode(resume) as? Map<*, *> }.getOrNull() ?: return null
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
            val blocks = (length + BLOCK - 1) / BLOCK
            if (blocks > Int.MAX_VALUE / 4) return null
            val leaves = Integer.highestOneBit(blocks.toInt()).let { if (it < blocks) it shl 1 else it }
            val pieces = ((length + pieceLength - 1) / pieceLength).toInt()
            val layer = trees.firstNotNullOfOrNull { layerOf(it, leaves, (pieceLength / BLOCK).toInt(), pieces, root) } ?: return null
            out[String(root, Charsets.ISO_8859_1)] = layer
        }
        return out
    }

    /** The first [pieces] hashes of the pieces' level of [tree], when its root is [root]; null for another file's tree. */
    fun layerOf(tree: Map<*, *>, leaves: Int, blocksPerPiece: Int, pieces: Int, root: ByteArray): ByteArray? {
        val hashes = tree["hashes"] as? ByteArray ?: return null
        if (hashes.isEmpty() || hashes.size % HASH != 0) return null
        val total = 2 * leaves - 1
        val mask = tree["mask"] as? ByteArray
        // Checked before anything as big as the file says it is gets made.
        val fits = if (mask == null || mask.isEmpty()) hashes.size / HASH == total else mask.size == (total + 7) / 8
        if (!fits) return null
        val known = arrayOfNulls<ByteArray>(total)
        if (mask == null || mask.isEmpty()) {
            // No mask: the whole tree, every node in order.
            for (i in 0 until total) known[i] = hashes.copyOfRange(i * HASH, (i + 1) * HASH)
        } else {
            var n = 0
            for (i in 0 until total) {
                if ((mask[i / 8].toInt() shr (7 - i % 8)) and 1 == 0) continue
                if ((n + 1) * HASH > hashes.size) return null
                known[i] = hashes.copyOfRange(n * HASH, (n + 1) * HASH)
                n++
            }
            if (n * HASH != hashes.size) return null
        }
        // Up from the blocks (those past the file's end are zeros, as BEP 52 says), level by level;
        // a node libtorrent kept is taken as it is. Level of width w starts at node w - 1.
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        val zero = ByteArray(HASH)
        var level = Array(leaves) { known[leaves - 1 + it] ?: zero }
        var span = 1
        var pieceLevel: Array<ByteArray>? = if (blocksPerPiece == 1) level else null
        while (level.size > 1) {
            val width = level.size / 2
            val below = level
            level = Array(width) { j ->
                known[width - 1 + j] ?: sha.run {
                    reset()
                    update(below[2 * j])
                    update(below[2 * j + 1])
                    digest()
                }
            }
            span *= 2
            if (span == blocksPerPiece) pieceLevel = level
        }
        if (!level[0].contentEquals(root)) return null
        val layer = pieceLevel ?: return null
        if (pieces > layer.size) return null
        return ByteArray(pieces * HASH).also { out -> for (i in 0 until pieces) layer[i].copyInto(out, i * HASH) }
    }
}
