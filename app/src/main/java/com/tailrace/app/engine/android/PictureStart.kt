package com.tailrace.app.engine.android

import android.system.ErrnoException
import android.system.Os
import java.io.FileDescriptor
import java.io.IOException
import kotlin.math.roundToLong

/**
 * Says in an MP4 how much later than the sound its pictures start, in the way more players take.
 * Pictures that are stored in another order than they are shown wait in the file (see [PictureEnd]), and
 * an "edit" takes that wait off. When they start after the sound, the system's writer takes off less
 * instead. That is right by the rules, but many players (all that use FFmpeg, and Chromium) show the
 * first picture where the edit starts, so the sound came late by as much as the pictures wait: up to
 * a quarter of a second at a low frame rate. An empty edit first, then one that starts with the first
 * picture, says the same and is taken by those. Firefox counts that empty edit by the clock of the
 * pictures and not, as it should, by the movie's: so the movie gets the same clock.
 *
 * Still open: VLC shows the pictures one picture's length too early this way (77 ms at 13 a second,
 * 40 ms at 25), and at the right time as the system's writer had it.
 */
internal object PictureStart {
    /** What to write in place of the edits, which are [at] and go to [end]; what is behind them in the movie's box moves. */
    class Change(
        private val at: Long,
        private val end: Long,
        private val edits: ByteArray,
        /** The boxes the edits are in, by where they are, and how big each is now. */
        private val around: Map<Long, Long>,
        private val movieEnd: Long,
        /** How big the empty box behind the movie's is that gives the room; null at the end of the file, which grows. */
        private val spare: Long?,
        /** Numbers to write over others, by where they are now: they say the same by the new clock. */
        private val numbers: Map<Long, Long>,
    ) {
        private val grows = edits.size - (end - at)

        fun write(file: PlacedBytes) {
            // Before anything moves.
            for ((place, value) in numbers) file.write(place, number(value))
            if (grows > 0) {
                var left = movieEnd
                while (left > end) {
                    val n = minOf(left - end, CHUNK_BYTES).toInt()
                    left -= n
                    file.write(left + grows, file.read(left, n))
                }
                // Gone if it was just as big.
                if (spare != null && spare > grows) file.write(movieEnd + grows, number(spare - grows) + "free".toByteArray())
                for ((box, size) in around) file.write(box, number(size + grows))
            }
            file.write(at, edits)
        }
    }

    /** What has to change in [file], which is only read; null for nothing, also when it isn't as the system's writer makes them. */
    fun plan(file: PlacedBytes): Change? {
        val all = boxes(file, 0, file.size)
        val movie = all.singleOrNull { it.name == "moov" } ?: return null
        val inMovie = boxes(file, movie.body, movie.end)
        val header = inMovie.one("mvhd") ?: return null
        val movieClock = perSecond(file, header)
        for (track in inMovie.filter { it.name == "trak" }) {
            val inTrack = boxes(file, track.body, track.end)
            val media = inTrack.one("mdia") ?: continue
            val inMedia = boxes(file, media.body, media.end)
            val kind = inMedia.one("hdlr") ?: continue
            if (String(file.read(kind.body + 8, 4), Charsets.ISO_8859_1) != "vide") continue
            val clock = perSecond(file, inMedia.one("mdhd") ?: return null)
            val info = inMedia.one("minf") ?: return null
            val table = boxes(file, info.body, info.end).one("stbl") ?: return null
            val first = firstShown(file, boxes(file, table.body, table.end)) ?: return null

            val outer = inTrack.one("edts") ?: return null
            val list = boxes(file, outer.body, outer.end).one("elst") ?: return null
            val edits = edits(file, list) ?: return null
            val empty = if (edits.size == 2 && edits[0].from == -1L) edits[0].lasts else 0L
            if (edits.size != if (empty > 0) 2 else 1) return null
            val edit = edits.last()
            // How long after the edit starts the first picture shows. None: it is as it should be.
            val late = first - edit.from
            if (edit.from < 0 || late <= 0) return null
            // A movie of many hours keeps its own clock: the numbers would get too big.
            val numbers = inNewClock(file, header, inMovie, movieClock, clock)
            val newClock = if (numbers != null) clock else movieClock
            val pause = late * newClock / clock
            val start = (empty * newClock / movieClock + pause).roundToLong()
            val lasts = (edit.lasts * newClock / movieClock - pause).roundToLong()
            if (lasts <= 0 || listOf(start, lasts, first).any { it > Int.MAX_VALUE }) return null
            val now = listOfNotNull(Edit(start, -1).takeIf { start > 0 }, Edit(lasts, first))
            val bytes = byteArrayOf(0, 0, 0, 0) + number(now.size.toLong()) + now.map { number(it.lasts) + number(it.from) + number(1L shl 16) }.reduce(ByteArray::plus)
            val grows = bytes.size - (list.end - list.body)
            val around = listOf(movie, track, outer, list)
            if (grows < 0 || around.any { it.body - it.at != HEADER_BYTES }) return null
            val behind = all.firstOrNull { it.at == movie.end }
            val spare = when {
                movie.end == file.size -> null
                behind?.name == "free" && (behind.size == grows || behind.size >= grows + HEADER_BYTES) -> behind.size
                grows == 0L -> null
                else -> return null
            }
            return Change(list.body, list.end, bytes, around.associate { it.at to it.size }, movie.end, spare, numbers.orEmpty())
        }
        return null
    }

    /**
     * Everything in the movie's box that counts by the movie's clock, which goes from [old] to [new] ticks a
     * second; null when it can't be said that way.
     */
    private fun inNewClock(file: PlacedBytes, header: Box, inMovie: List<Box>, old: Double, new: Double): Map<Long, Long>? {
        val numbers = HashMap<Long, Long>()
        fun isShort(box: Box) = file.read(box.body, 1)[0].toInt() == 0
        fun convert(at: Long) {
            numbers[at] = (number(file.read(at, 4), 0) * new / old).roundToLong()
        }
        if (!isShort(header)) return null
        convert(header.body + 16)
        for (track in inMovie.filter { it.name == "trak" }) {
            val inTrack = boxes(file, track.body, track.end)
            val about = inTrack.one("tkhd")?.takeIf(::isShort) ?: return null
            convert(about.body + 20)
            val outer = inTrack.one("edts") ?: continue
            val list = boxes(file, outer.body, outer.end).one("elst") ?: continue
            if (!isShort(list)) return null
            for (i in 0 until number(file.read(list.body + 4, 4), 0)) convert(list.body + 8 + i * 12)
        }
        if (numbers.values.any { it > Int.MAX_VALUE }) return null
        numbers[header.body + 12] = new.toLong()
        return numbers
    }

    /** When the picture that is shown first is, by the clock of its track: it is among the first ones stored. Null when none waits. */
    private fun firstShown(file: PlacedBytes, tables: List<Box>): Long? {
        val lengths = entries(file, tables.one("stts") ?: return null)
        val waits = entries(file, tables.one("ctts") ?: return null)
        return lengths.runningFold(0L, Long::plus).zip(waits) { stored, wait -> stored + wait }.minOrNull()
    }

    /** What a table of "so many pictures with this number" says of the first [PICTURES] pictures. */
    private fun entries(file: PlacedBytes, table: Box): List<Long> {
        val count = minOf(number(file.read(table.body + 4, 4), 0), PICTURES.toLong()).toInt()
        val bytes = file.read(table.body + 8, count * 8)
        return (0 until count).asSequence()
            .flatMap { i -> generateSequence { number(bytes, i * 8 + 4).toInt().toLong() }.take(number(bytes, i * 8).coerceAtMost(PICTURES.toLong()).toInt()) }
            .take(PICTURES).toList()
    }

    private class Edit(val lasts: Long, val from: Long)

    private fun edits(file: PlacedBytes, list: Box): List<Edit>? {
        val head = file.read(list.body, 8)
        val count = number(head, 4)
        // The short form is the one the system writes.
        if (head[0].toInt() != 0 || count !in 1..2 || list.end - list.body != 8 + count * 12) return null
        val bytes = file.read(list.body + 8, count.toInt() * 12)
        return (0 until count.toInt()).map { i -> Edit(number(bytes, i * 12), number(bytes, i * 12 + 4).toInt().toLong()) }
    }

    /** The ticks in a second that a movie's or a track's header counts in. */
    private fun perSecond(file: PlacedBytes, header: Box): Double {
        val long = file.read(header.body, 1)[0].toInt() == 1
        return number(file.read(header.body + if (long) 20 else 12, 4), 0).toDouble().also { if (it <= 0) throw IOException("No clock") }
    }

    private class Box(val name: String, val at: Long, val body: Long, val end: Long) {
        val size: Long get() = end - at
    }

    private fun List<Box>.one(name: String) = singleOrNull { it.name == name }

    private fun boxes(file: PlacedBytes, from: Long, to: Long): List<Box> {
        val found = mutableListOf<Box>()
        var at = from
        while (at + HEADER_BYTES <= to) {
            val head = file.read(at, HEADER_BYTES.toInt())
            val short = number(head, 0)
            val long = short == 1L
            val size = when (short) {
                0L -> to - at
                1L -> file.read(at + 8, 8).let { (number(it, 0) shl 32) or number(it, 4) }
                else -> short
            }
            val body = at + if (long) 16 else 8
            if (size < body - at || size > to - at) throw IOException("A box doesn't fit")
            found += Box(String(head, 4, 4, Charsets.ISO_8859_1), at, body, at + size)
            at += size
        }
        return found
    }

    private fun number(bytes: ByteArray, at: Int): Long = (0..3).fold(0L) { n, i -> n shl 8 or (bytes[at + i].toLong() and 0xff) }

    private fun number(value: Long) = ByteArray(4) { (value shr (24 - it * 8)).toByte() }

    private const val HEADER_BYTES = 8L
    private const val CHUNK_BYTES = 256L * 1024

    /** More than any picture waits for. */
    private const val PICTURES = 64
}

/** A file that is read and written anywhere in it. */
internal interface PlacedBytes {
    val size: Long

    /** All [count] bytes, or an [IOException]. */
    fun read(at: Long, count: Int): ByteArray
    fun write(at: Long, bytes: ByteArray)
}

/** The file [fd] is open on, for reading and writing; where it stands in it stays. */
internal class OpenFile(private val fd: FileDescriptor) : PlacedBytes {
    override val size: Long get() = named { Os.fstat(fd).st_size }

    override fun read(at: Long, count: Int): ByteArray {
        val bytes = ByteArray(count)
        var n = 0
        while (n < count) {
            val got = named { Os.pread(fd, bytes, n, count - n, at + n) }
            if (got <= 0) throw IOException("The file ends early")
            n += got
        }
        return bytes
    }

    override fun write(at: Long, bytes: ByteArray) {
        var n = 0
        while (n < bytes.size) n += named { Os.pwrite(fd, bytes, n, bytes.size - n, at + n) }
    }

    /** The system's errors as the app expects them: a full disk is told by its name. */
    private inline fun <T> named(block: () -> T): T = try {
        block()
    } catch (e: ErrnoException) {
        throw IOException(e.message, e)
    }
}
