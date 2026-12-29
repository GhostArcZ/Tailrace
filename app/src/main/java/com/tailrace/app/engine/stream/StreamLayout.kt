package com.tailrace.app.engine.stream

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.flow.first

/**
 * What joining and remuxing need to know of the plan: per track, how its parts are packed,
 * whether an init part comes first, and how many parts each run of one timeline has. Written
 * on the first start (a different one later means the stream changed) and marked complete
 * once every part is on disk, so that the rest can be done again without the playlists.
 */
internal data class StreamLayout(val tracks: List<TrackLayout>) {
    fun write(dir: File) {
        val tmp = File(dir, "$FILE.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(tracks.joinToString("\n") { t -> "${t.container.name} ${if (t.hasInit) 1 else 0} ${t.groupSizes.joinToString(",")}" }.toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(File(dir, FILE))) throw IOException("Couldn't rename ${tmp.name}")
    }

    companion object {
        const val FILE = "layout"
        private const val COMPLETE = "complete"

        /** Early versions wrote the part counts here on the first start, and the layout only once every part was in. */
        const val LEGACY_PLAN = "plan"

        fun of(plan: StreamPlan) = StreamLayout(plan.tracks.map { t -> TrackLayout(t.container, t.init != null, t.groups().map { it.size }) })

        /** Every part is on disk. */
        fun isComplete(dir: File): Boolean =
            File(dir, COMPLETE).exists() || (File(dir, LEGACY_PLAN).exists() && File(dir, FILE).exists())

        /** The parts on disk aren't all there after all: the next start fetches them. */
        fun forgetComplete(dir: File) {
            File(dir, COMPLETE).delete()
            File(dir, LEGACY_PLAN).delete()
        }

        fun markComplete(dir: File) {
            val marker = File(dir, COMPLETE)
            if (!marker.createNewFile() && !marker.exists()) throw IOException("Couldn't mark the parts complete")
        }

        /** Null when not every part is here yet, or the layout can't be read. */
        fun read(dir: File): StreamLayout? = if (isComplete(dir)) load(dir) else null

        /** The layout written on the first start, complete or not; null when there is none or it can't be read. */
        fun load(dir: File): StreamLayout? {
            val file = File(dir, FILE)
            if (!file.exists()) return null
            val tracks = file.readLines().filter { it.isNotBlank() }.map { line ->
                val (container, init, groups) = line.split(' ').takeIf { it.size == 3 } ?: return null
                TrackLayout(
                    container = StreamContainer.entries.firstOrNull { it.name == container } ?: return null,
                    hasInit = init == "1",
                    groupSizes = groups.split(',').map { it.toIntOrNull()?.takeIf { n -> n > 0 } ?: return null },
                )
            }
            return StreamLayout(tracks).takeIf { tracks.isNotEmpty() }
        }
    }
}

internal data class TrackLayout(val container: StreamContainer, val hasInit: Boolean, val groupSizes: List<Int>) {
    val fetchCount: Int get() = (if (hasInit) 1 else 0) + groupSizes.sum()
}

/** The sizes of files fetched in pieces, on disk: a line for each file, with its track, its place there and its size. */
internal object PieceSizes {
    private const val FILE = "sizes"

    fun read(dir: File): Map<Pair<Int, Int>, Long>? {
        val file = File(dir, FILE).takeIf { it.exists() } ?: return null
        return file.readLines().mapNotNull { line ->
            val n = line.split(' ').mapNotNull { it.toLongOrNull() }
            if (n.size == 3) (n[0].toInt() to n[1].toInt()) to n[2] else null
        }.toMap()
    }

    fun write(dir: File, sizes: Map<Pair<Int, Int>, Long>) {
        val tmp = File(dir, "$FILE.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(sizes.entries.joinToString("\n") { (at, size) -> "${at.first} ${at.second} $size" }.toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(File(dir, FILE))) throw IOException("Couldn't rename ${tmp.name}")
    }
}
