package com.tailrace.app.engine.android

import android.system.ErrnoException
import android.system.Os
import java.io.FileDescriptor
import java.io.IOException
import kotlin.math.roundToLong

/**
 * Says in an MP4 how far apart its pictures and its sound start, in a way that FFmpeg, Chromium, Firefox,
 * VLC and Android all take.
 * Pictures that are stored in another order than they are shown wait in the file (see [PictureEnd]). The
 * system's writer says both that wait and a later start with "edits" of the track. That is right by the
 * rules, but players differ in what they make of it: FFmpeg and Chromium show the first picture where the
 * edit starts, Firefox counts an empty edit by another clock, and VLC shows all pictures one too early
 * after an empty edit, or after one that takes off all of the wait.
 *
 * So the pictures get no edits: each has its own time. What they start later than they wait is added to
 * those times. When they wait longer than that, the sound starts later instead, with an empty edit: sound
 * doesn't wait, and all players take it there.
 */
internal object PictureStart {
    /** What to write: [added] goes in at [at], and what is behind it in the movie's box moves. */
    class Change(
        private val at: Long,
        private val added: ByteArray,
        /** The boxes [added] is in, by where they are, and how big each is now. */
        private val around: Map<Long, Long>,
        private val movieEnd: Long,
        /** How big the empty box behind the movie's is that gives the room; null at the end of the file, which grows. */
        private val spare: Long?,
        /** Numbers to write over others, by where they are now. */
        private val numbers: Map<Long, Long>,
        /** The table of how long pictures wait, when all wait [longer]. */
        private val waits: Waits?,
        private val longer: Long,
    ) {
        fun write(file: PlacedBytes) {
            // Before anything moves.
            for ((place, value) in numbers) file.write(place, number(value))
            if (waits != null) addToAll(file, waits)
            if (added.isEmpty()) return
            var left = movieEnd
            while (left > at) {
                val n = minOf(left - at, CHUNK_BYTES).toInt()
                left -= n
                file.write(left + added.size, file.read(left, n))
            }
            // Gone if it was just as big.
            if (spare != null && spare > added.size) file.write(movieEnd + added.size, number(spare - added.size) + "free".toByteArray())
            for ((box, size) in around) file.write(box, number(size + added.size))
            file.write(at, added)
        }

        private fun addToAll(file: PlacedBytes, waits: Waits) {
            var done = 0L
            while (done < waits.entries) {
                val n = minOf(waits.entries - done, CHUNK_BYTES / 8).toInt()
                val from = waits.at + done * 8
                val bytes = file.read(from, n * 8)
                for (i in 0 until n) number(number(bytes, i * 8 + 4) + longer).copyInto(bytes, i * 8 + 4)
                file.write(from, bytes)
                done += n
            }
        }
    }

    /** Where the entries of the table are, and how many: how many pictures, and how long they wait. */
    class Waits(val at: Long, val entries: Long)

    /** What has to change in [file], which is only read; null for nothing, also when it isn't as the system's writer makes them. */
    fun plan(file: PlacedBytes): Change? {
        val all = boxes(file, 0, file.size)
        val movie = all.singleOrNull { it.name == "moov" } ?: return null
        val inMovie = boxes(file, movie.body, movie.end)
        val header = inMovie.one("mvhd")?.takeIf { isShort(file, it) } ?: return null
        val tracks = inMovie.filter { it.name == "trak" }.map { Track(file, it) }
        val picture = tracks.singleOrNull { it.kind == "vide" } ?: return null
        val sound = tracks.singleOrNull { it.kind == "soun" } ?: return null
        val movieClock = clock(file, header)
        val table = picture.table.one("ctts")
        if (table != null && !isShort(file, table)) return null
        val first = firstShown(file, picture.table) ?: return null
        val shown = placed(file, picture, movieClock) ?: return null
        val heard = placed(file, sound, movieClock) ?: return null
        // Something is left out on purpose.
        if (first < shown.from || heard.from > 0) return null
        val soundIsRight = heard.pause == 0.0 || movieClock == sound.clock
        if (shown.pause == 0.0 && shown.from == 0L && soundIsRight) return null

        val waits = (first - shown.from) / picture.clock
        val lasts = shown.lasts - waits
        if (lasts <= 0) return null
        // How much later than it waits the first picture has to show; less than nothing is the sound's to wait.
        val later = ((shown.pause + waits - heard.pause) * picture.clock).roundToLong() - first
        val pictureStarts = (first + maxOf(later, 0)) / picture.clock
        val soundStarts = maxOf(-later, 0) / picture.clock
        if (later >= 0 && heard.pause > 0) return null

        val numbers = HashMap<Long, Long>()
        // What they said is said elsewhere.
        fun empty(box: Box?) = box?.let { numbers[it.at + 4] = number("free".toByteArray(), 0) }
        empty(shown.edits)
        // Firefox counts an empty edit by the track's clock and not, as it should, by the movie's: so they are the same.
        val newClock = if (later < 0) sound.clock else movieClock
        fun ticks(seconds: Double) = (seconds * newClock).roundToLong()
        numbers[header.body + 12] = newClock.toLong()
        numbers[header.body + 16] = ticks(maxOf(pictureStarts + lasts, soundStarts + heard.lasts))
        numbers[picture.header.body + 20] = ticks(pictureStarts + lasts)
        numbers[sound.header.body + 20] = ticks(soundStarts + heard.lasts)
        if (numbers.values.any { it > Int.MAX_VALUE }) return null

        if (later >= 0 && (table != null || later == 0L)) {
            val all = table?.let { Waits(it.body + 8, number(file.read(it.body + 4, 4), 0)) }
            return Change(0, ByteArray(0), emptyMap(), movie.end, null, numbers, all, later)
        }
        // The pictures don't wait and have no table of it: they get one that says the same of all.
        val (at, added, inside) = if (later > 0) {
            val sizes = picture.table.one("stsz") ?: return null
            val pictures = number(file.read(sizes.body + 8, 4), 0)
            Triple(picture.tableBox.body, box("ctts", number(0) + number(1) + number(pictures) + number(later)), picture.path)
        } else {
            empty(heard.edits)
            val list = number(0) + number(2) + edit(ticks(soundStarts), -1) + edit(ticks(heard.lasts), 0)
            Triple(sound.header.end, box("edts", box("elst", list)), listOf(sound.box))
        }
        val around = inside + movie
        if (around.any { it.body - it.at != HEADER_BYTES }) return null
        val behind = all.firstOrNull { it.at == movie.end }
        val spare = when {
            movie.end == file.size -> null
            behind?.name == "free" && (behind.size == added.size.toLong() || behind.size >= added.size + HEADER_BYTES) -> behind.size
            else -> return null
        }
        return Change(at, added, around.associate { it.at to it.size }, movie.end, spare, numbers, null, 0)
    }

    /** A track's boxes, as far as they matter here. */
    private class Track(file: PlacedBytes, val box: Box) {
        val boxes = boxes(file, box.body, box.end)
        val header = boxes.first { it.name == "tkhd" && isShort(file, it) }
        private val media = boxes.first { it.name == "mdia" }
        private val inMedia = boxes(file, media.body, media.end)
        val kind = String(file.read(inMedia.first { it.name == "hdlr" }.body + 8, 4), Charsets.ISO_8859_1)
        val clock = clock(file, inMedia.first { it.name == "mdhd" })
        private val info = inMedia.first { it.name == "minf" }
        val tableBox = boxes(file, info.body, info.end).first { it.name == "stbl" }
        val table = boxes(file, tableBox.body, tableBox.end)
        val path = listOf(box, media, info, tableBox)
    }

    /** Where a track is in the movie: it starts after [pause] seconds with what is at [from] by its own clock, and [lasts] seconds. */
    private class Placed(val pause: Double, val from: Long, val lasts: Double, val edits: Box?)

    /** Null when its edits are others than the system writes. */
    private fun placed(file: PlacedBytes, track: Track, movieClock: Double): Placed? {
        val outer = track.boxes.one("edts") ?: return Placed(0.0, 0, number(file.read(track.header.body + 20, 4), 0) / movieClock, null)
        val edits = edits(file, boxes(file, outer.body, outer.end).one("elst") ?: return null) ?: return null
        val edit = edits.last()
        if (edit.from < 0 || edits.size == 2 && edits[0].from != -1L) return null
        return Placed(if (edits.size == 2) edits[0].lasts / movieClock else 0.0, edit.from, edit.lasts / movieClock, outer)
    }

    /** When the picture that is shown first is, by the clock of its track: it is among the first ones stored. */
    private fun firstShown(file: PlacedBytes, tables: List<Box>): Long? {
        val lengths = entries(file, tables.one("stts") ?: return null)
        val waits = tables.one("ctts")?.let { entries(file, it) } ?: return 0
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

    private fun isShort(file: PlacedBytes, box: Box) = file.read(box.body, 1)[0].toInt() == 0

    private fun edit(lasts: Long, from: Long) = number(lasts) + number(from) + number(1L shl 16)

    private fun box(name: String, body: ByteArray) = number(HEADER_BYTES + body.size) + name.toByteArray() + body

    /** The ticks in a second that a movie's or a track's header counts in. */
    private fun clock(file: PlacedBytes, header: Box): Double {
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
