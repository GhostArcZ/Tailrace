package com.tailrace.app.engine.torrent

import com.tailrace.app.data.db.of
import com.tailrace.app.domain.model.FilePriority

/** Where one file of a torrent lies: its first and last piece, whether it is padding, its size. */
data class FileSpan(val firstPiece: Int, val lastPiece: Int, val pad: Boolean, val size: Long)

/**
 * What libtorrent should have for a torrent, worked out from the download's row alone (never read
 * back from libtorrent): each file's priority, the piece priorities those give ([derived], as
 * libtorrent works them out itself), and the piece priorities to set ([pieces]: [derived] with each
 * wanted file's first and last pieces raised when that is on). Values are libtorrent's: 0 don't
 * download, 1 low, 4 normal, 7 top.
 */
class PriorityPlan(val files: IntArray, val derived: IntArray, val pieces: IntArray) {
    override fun equals(other: Any?): Boolean =
        other is PriorityPlan && files.contentEquals(other.files) && derived.contentEquals(other.derived) && pieces.contentEquals(other.pieces)

    override fun hashCode(): Int = (files.contentHashCode() * 31 + derived.contentHashCode()) * 31 + pieces.contentHashCode()

    companion object {
        const val SKIP = 0
        const val LOW = 1
        const val NORMAL = 4
        const val TOP = 7

        fun valueOf(priority: FilePriority): Int = when (priority) {
            FilePriority.SKIP -> SKIP
            FilePriority.LOW -> LOW
            FilePriority.NORMAL -> NORMAL
            FilePriority.HIGH -> TOP
        }

        /**
         * The plan for a torrent of [spans] (one per libtorrent file index, padding included) and
         * [numPieces] pieces, from [priorities] (the row's `torrentFilePriorities`: one character per
         * file index, Normal past its end). Padding files are never fetched; a piece takes the
         * highest priority of the real files in it, so one shared with a wanted file is fetched
         * even if the rest of it is a skipped file's (libtorrent keeps that part in its parts file).
         */
        fun of(priorities: String?, spans: List<FileSpan>, numPieces: Int, firstLast: Boolean): PriorityPlan {
            val files = IntArray(spans.size) { i ->
                if (spans[i].pad) SKIP else valueOf(FilePriority.of(priorities?.getOrNull(i)))
            }
            val derived = IntArray(numPieces)
            spans.forEachIndexed { i, span ->
                val prio = files[i]
                if (prio == SKIP || span.size <= 0) return@forEachIndexed
                for (p in span.firstPiece.coerceAtLeast(0)..span.lastPiece.coerceAtMost(numPieces - 1)) {
                    if (prio > derived[p]) derived[p] = prio
                }
            }
            if (!firstLast) return PriorityPlan(files, derived, derived)
            val pieces = derived.copyOf()
            spans.forEachIndexed { i, span ->
                if (files[i] == SKIP || span.size <= 0) return@forEachIndexed
                firstAndLast(span.firstPiece, span.lastPiece).forEach { p -> if (p in pieces.indices) pieces[p] = TOP }
            }
            return PriorityPlan(files, derived, pieces)
        }

        /**
         * Whether [after] asks for a file that [before] left out (both a row's
         * `torrentFilePriorities`): a torrent finished by [before] has more to fetch by [after].
         */
        fun wantsMore(before: String?, after: String?): Boolean {
            val size = maxOf(before?.length ?: 0, after?.length ?: 0)
            return (0 until size).any { i ->
                FilePriority.of(before?.getOrNull(i)) == FilePriority.SKIP && FilePriority.of(after?.getOrNull(i)) != FilePriority.SKIP
            }
        }

        /**
         * The pieces at both ends of a file that runs from piece [first] to [last]: 1% of them at
         * each end, at least one, as qBittorrent does. A player reads a file's start and its index
         * (often at the end) before it can play anything.
         */
        fun firstAndLast(first: Int, last: Int): Set<Int> {
            if (last < first) return emptySet()
            val count = maxOf(1, (last - first + 1) / 100)
            return ((first until first + count) + (last - count + 1..last)).filter { it in first..last }.toSet()
        }
    }
}
