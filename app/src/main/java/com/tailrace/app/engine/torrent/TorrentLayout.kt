package com.tailrace.app.engine.torrent

import org.libtorrent4j.TorrentInfo

/**
 * Where a torrent's pieces lie in its files: the web sources fetch a piece's bytes from the files
 * it covers. Pad files (zeros some torrents put after a file so the next starts on a piece) are
 * never fetched: their bytes are zeros.
 */
internal class TorrentLayout(info: TorrentInfo) {
    val pieceLength: Long = info.pieceLength().toLong()
    val numPieces: Int = info.numPieces()
    private val total: Long
    private val offsets: LongArray
    private val sizes: LongArray
    private val pad: BooleanArray

    init {
        val storage = info.files()
        val n = storage.numFiles()
        offsets = LongArray(n) { storage.fileOffset(it) }
        sizes = LongArray(n) { storage.fileSize(it) }
        pad = BooleanArray(n) { storage.padFileAt(it) }
        total = storage.totalSize()
    }

    val numFiles: Int get() = sizes.size

    fun fileSize(file: Int): Long = sizes[file]

    fun pieceSize(piece: Int): Long = if (piece == numPieces - 1) total - piece * pieceLength else pieceLength

    /** A run of a piece's bytes in one file: [fileOffset] into it, [length] long; zeros for a pad file. */
    data class Segment(val file: Int, val fileOffset: Long, val length: Long, val pad: Boolean)

    /** The piece's bytes, file by file, in order. */
    fun segments(piece: Int): List<Segment> {
        val start = piece * pieceLength
        val end = start + pieceSize(piece)
        val out = ArrayList<Segment>(2)
        var i = fileAt(start)
        while (i < sizes.size && offsets[i] < end) {
            if (sizes[i] > 0) {
                val from = maxOf(start, offsets[i])
                val to = minOf(end, offsets[i] + sizes[i])
                if (to > from) out += Segment(i, from - offsets[i], to - from, pad[i])
            }
            i++
        }
        return out
    }

    /** The first and last piece holding any of [file]'s bytes. */
    fun pieceRange(file: Int): IntRange =
        (offsets[file] / pieceLength).toInt()..((offsets[file] + maxOf(sizes[file], 1) - 1) / pieceLength).toInt()

    /** The files whose own bytes (not padding) are in the piece. */
    fun filesIn(piece: Int): Set<Int> = segments(piece).filter { !it.pad }.mapTo(LinkedHashSet()) { it.file }

    /** Pieces made of [file]'s bytes alone (and padding): a link to that file can serve them. Last first. */
    fun ownPieces(file: Int): List<Int> {
        if (file !in sizes.indices || sizes[file] == 0L || pad[file]) return emptyList()
        val first = (offsets[file] / pieceLength).toInt()
        val last = ((offsets[file] + sizes[file] - 1) / pieceLength).toInt()
        // Files are contiguous in byte order, so only the first and last piece can overlap another file.
        val firstOwn = isOnlyFile(first, file)
        if (first == last) return if (firstOwn) listOf(first) else emptyList()
        val lastOwn = isOnlyFile(last, file)
        val from = if (firstOwn) first else first + 1
        val to = if (lastOwn) last else last - 1
        if (from > to) return emptyList()
        return ArrayList<Int>(to - from + 1).apply {
            for (piece in to downTo from) add(piece)
        }
    }

    private fun isOnlyFile(piece: Int, file: Int): Boolean {
        val segs = segments(piece)
        var found = false
        for (seg in segs) {
            if (seg.pad) continue
            if (seg.file != file) return false
            found = true
        }
        return found
    }

    /** Pieces shared by two or more files: links to all of them together can serve these. */
    fun sharedPieces(): List<Int> {
        val out = ArrayList<Int>()
        for (file in sizes.indices) {
            if (sizes[file] == 0L || pad[file]) continue
            val last = ((offsets[file] + sizes[file] - 1) / pieceLength).toInt()
            // A shared piece holds a file's end: looking at each file's last piece finds them all.
            if (filesIn(last).size > 1 && (out.isEmpty() || out.last() != last)) out += last
        }
        return out.distinct()
    }

    /** The first file (by position) holding byte [offset] of the torrent. */
    private fun fileAt(offset: Long): Int {
        var lo = 0
        var hi = offsets.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (offsets[mid] <= offset) lo = mid else hi = mid - 1
        }
        // Empty files share an offset with the next one: step back to the first at it.
        while (lo > 0 && offsets[lo - 1] == offsets[lo]) lo--
        return lo
    }
}
