package com.tailrace.app.engine.stream

import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.engine.DiskErrors
import com.tailrace.app.engine.TransferException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

/** A track's parts joined, one file per run of the same timeline; [done] says all of them are complete. */
internal class JoinedTrack(val done: File, val files: List<File>)

/**
 * Joins one track's parts, in order, into one file per run of the same timeline (one, unless
 * the stream has discontinuities), while the download goes on: whatever has come in without a
 * gap before it is appended, so little is left to do once the last part is here (a part
 * that may end with something empty waits for the one behind it: see [PictureEnds]). A fragmented
 * MP4 gets its init part at the start of every file, and a transport stream's packets are numbered
 * on from part to part ([PacketNumbers]) and its pictures lose what is empty behind them ([PictureEnds]).
 *
 * A run being written is `t<k>-g<n>.join.tmp`, renamed to its [JoinedTrack.files] entry once
 * complete. How far the joining got is kept in `t<k>.joined` ("next part, bytes of the run
 * being written", and the packet numbers there), written only once those bytes are on disk; a part is deleted only after
 * that. So a start after a crash cuts the run being written back to what the record says and
 * goes on from there, and a part counts as downloaded if it is on disk or before the next one
 * to join. One that finds the record and the files disagree joins the track from the start
 * again, and the parts it has lost are fetched again. Used by one coroutine at a time.
 */
internal class TrackJoiner(
    private val dir: File,
    private val k: Int,
    private val track: TrackLayout,
    private val joined: JoinedTrack,
    /** Makes the MP4 meanwhile; null while nothing does. */
    private val liveMux: () -> LiveMux?,
) {
    private val first = if (track.hasInit) 1 else 0
    private val end = track.fetchCount

    /** Where each run's parts start, then the end of the last one. */
    private val starts = track.groupSizes.runningFold(first) { at, count -> at + count }
    private val record = File(dir, "t$k.joined")

    /** The next part to append. */
    private var next = first

    /** Bytes of the run being written that are known to be on disk. */
    private var kept = 0L

    /** Of the run being written. */
    private var numbers = PacketNumbers()
    private var pictures = PictureEnds()

    /** A part that waits for the one behind it: looked at once, not each time others come in. */
    private var waiting = -1

    /** For [appendPackets], from part to part. */
    private var room = ByteArray(0)

    val done: Boolean get() = joined.done.exists()

    /** Counted in [joinedBytes]: the init part too, once a run holds a copy of it. */
    fun isCounted(index: Int) = isJoined(index) || track.hasInit && index == 0 && joinedBytes > 0

    /** Joined, and no longer kept as a part of its own. The init part never is: every run starts with it. */
    fun isJoined(index: Int) = done && index >= first || index in first until next

    /** What the joined runs weigh, the one being written included. */
    val joinedBytes: Long
        get() = if (done) joined.files.sumOf { it.length() } else (0 until runsBefore(next)).sumOf { joined.files[it].length() } + kept

    init {
        if (!done) recover()
    }

    /** The names each run's file has while it is written, and after. */
    fun names(): List<Array<File>> = joined.files.mapIndexed { run, file -> arrayOf(tmpOf(run), file) }

    /** Tells the [LiveMux] how far this track is. */
    fun report() {
        val mux = liveMux() ?: return
        val current = if (done) joined.files.size else runsBefore(next)
        joined.files.forEachIndexed { run, file ->
            if (run < current) mux.grew(k, run, file.length(), complete = true) else if (run == current && kept > 0) mux.grew(k, run, kept, complete = false)
        }
    }

    /** The run [index] belongs to; the number of runs for the end. */
    private fun runsBefore(index: Int) = if (index >= end) track.groupSizes.size else starts.indexOfLast { it <= index }

    private fun tmpOf(run: Int) = File(dir, "t$k-g$run.join.tmp")

    private fun recover() {
        val words = runCatching { record.readText().trim().split(' ') }.getOrDefault(emptyList())
        val saved = runCatching { words.take(2).map { it.toLong() } }.getOrDefault(emptyList())
        val savedNumbers = runCatching { PacketNumbers.of(words.drop(2)) }.getOrNull()
        if (savedNumbers == null || saved.size != 2 || saved[0] < first || saved[0] > end || saved[1] < 0) return startOver()
        val (savedNext, savedLength) = saved
        val run = runsBefore(savedNext.toInt())
        // Every run before is complete; the last one may not have been renamed yet.
        for (r in 0 until run) {
            val tmp = tmpOf(r)
            // One that can't be renamed (or is missing) is joined again, its parts fetched again.
            if (tmp.exists() && !tmp.renameTo(joined.files[r])) return startOver()
            if (!joined.files[r].exists()) return startOver()
        }
        if (run < track.groupSizes.size) {
            val tmp = tmpOf(run)
            val size = if (tmp.exists()) tmp.length() else 0L
            if (size < savedLength) return startOver()
            if (size > savedLength) RandomAccessFile(tmp, "rw").use { it.setLength(savedLength) }
            // A record from before the numbers were kept.
            if (words.size == 2 && savedLength > 0 && holdsPackets(tmp, 0 until savedLength)) savedNumbers.follow(tmp)
        }
        next = savedNext.toInt()
        kept = savedLength
        numbers = savedNumbers
        // Joined before the app stopped, and not deleted yet.
        for (j in first until next) deletePart(j)
    }

    private fun startOver() {
        record.delete()
        joined.files.indices.forEach { tmpOf(it).delete() }
        joined.files.forEach { it.delete() }
        next = first
        kept = 0L
        numbers = PacketNumbers()
        pictures = PictureEnds()
    }

    /** Appends every part that is here and has none missing before it. */
    suspend fun drain() {
        if (done) return
        var out: FileChannel? = null
        var written = kept
        val appended = ArrayList<Int>()
        try {
            while (next < end) {
                currentCoroutineContext().ensureActive()
                val part = arrived(dir, k, next)
                val run = runsBefore(next)
                val isLast = next + 1 == starts[run + 1]
                val behind = if (isLast) null else arrived(dir, k, next + 1)
                if (behind == null && next == waiting) break
                // A run's first part comes after the init part, which every run starts with.
                val runStart = track.hasInit && next == starts[run]
                val init = if (runStart) arrived(dir, k, 0) else null
                if (part == null || runStart && init == null) break
                val wanted = wanted(part, startsRun = next == starts[run])
                val packets = holdsPackets(part, wanted)
                // Whether what is empty at its end is behind a picture or in one is seen in the part behind it.
                if (!isLast && behind == null && packets && PictureEnds.mayEndEmpty(readEnd(part, wanted))) {
                    waiting = next
                    break
                }
                val channel = out ?: RandomAccessFile(tmpOf(run), "rw").channel.also {
                    it.truncate(kept)
                    it.position(kept)
                    out = it
                }
                if (next == starts[run] && packets) written += beginRun(init, part, wanted, channel)
                if (init != null) written += append(init, channel)
                val start by lazy(LazyThreadSafetyMode.NONE) { behind?.let { read(it, wanted(it, startsRun = false)) } }
                written += append(part, channel, wanted, packets) { pid -> !isLast && start?.let { PictureEnds.startsWithPicture(it, pid) } != true }
                appended += next
                next++
                if (next == starts[run + 1]) {
                    if (track.container == StreamContainer.TRANSPORT_STREAM) endLastUnits(run, channel)
                    // The run is complete: it becomes a joined file, and the next run starts empty.
                    channel.force(false)
                    channel.close()
                    out = null
                    numbers = PacketNumbers()
                    pictures = PictureEnds()
                    save(next, 0L)
                    kept = 0L
                    written = 0L
                    if (!tmpOf(run).renameTo(joined.files[run])) throw IOException("Couldn't rename ${tmpOf(run).name}")
                    appended.forEach(::deletePart)
                    appended.clear()
                }
            }
            out?.let { channel ->
                if (appended.isNotEmpty()) {
                    channel.force(false)
                    save(next, written)
                    kept = written
                    appended.forEach(::deletePart)
                }
            }
        } catch (e: IOException) {
            throw diskErrorOf(e) ?: e
        } finally {
            out?.close()
        }
        if (next == end) {
            if (!joined.done.createNewFile() && !joined.done.exists()) throw IOException("Couldn't mark ${joined.done.name}")
            if (track.hasInit) deletePart(0)
            record.delete()
        }
        report()
    }

    /** Joins what is left; every part has to be here. */
    suspend fun finish() {
        drain()
        if (!done) {
            // Lost from the stream's folder: the next start fetches what is missing.
            StreamLayout.forgetComplete(dir)
            throw IOException("Part ${next - first + 1} of track ${k + 1} is missing")
        }
    }

    /** So that all of the run keeps its time: see [TransportHead]. Returns how much that took. */
    private fun beginRun(init: File?, part: File, wanted: LongRange, out: FileChannel): Long {
        val start = (init?.let { read(it, 0 until it.length()) } ?: ByteArray(0)) + read(part, wanted)
        val head = TransportHead.of(start) ?: return 0
        numbers.carryOn(head, head.size)
        val bytes = ByteBuffer.wrap(head)
        while (bytes.hasRemaining()) out.write(bytes)
        return head.size.toLong()
    }

    /** The [wanted] bytes of [file], but for what is more than a start is looked for in. */
    private fun read(file: File, wanted: LongRange): ByteArray = RandomAccessFile(file, "r").use { source ->
        source.seek(wanted.first)
        ByteArray(minOf(wanted.last + 1 - wanted.first, TransportHead.SEARCH_BYTES.toLong()).toInt()).also(source::readFully)
    }

    /** The end of the [wanted] bytes of [part], as much of it as a start is looked for in. */
    private fun readEnd(part: File, wanted: LongRange) = read(part, maxOf(wanted.first, wanted.last + 1 - TransportHead.SEARCH_BYTES)..wanted.last)

    /** So that the last picture and sound aren't lost: see [TransportTail]. */
    private fun endLastUnits(run: Int, out: FileChannel) {
        val size = out.position()
        RandomAccessFile(tmpOf(run), "r").use { file ->
            fun read(from: Long, bytes: Long) = ByteArray(minOf(bytes, size - from).toInt()).also {
                file.seek(from)
                file.readFully(it)
            }
            val end = minOf(size, TransportTail.END_BYTES.toLong())
            TransportTail.of(read(0, TransportTail.HEAD_BYTES.toLong()), read(size - end, end))
        }?.let { tail ->
            val bytes = ByteBuffer.wrap(tail)
            while (bytes.hasRemaining()) out.write(bytes)
        }
    }

    private fun tagLength(part: File): Long = FileInputStream(part).use { source ->
        val head = ByteArray(TAG_HEADER_BYTES)
        var n = 0
        while (n < head.size) n += source.read(head, n, head.size - n).also { if (it < 0) return 0 }
        PackedAudio.tagLength(head)
    }

    /** Which bytes of [part] are joined. */
    private fun wanted(part: File, startsRun: Boolean): LongRange {
        if (track.container == StreamContainer.TRANSPORT_STREAM && !track.hasInit) {
            val packets = PartContent.packets(part)
            if (startsRun || packets.first > 0) return packets
            // Bare sound: the tag each part starts with would end the sound for whoever reads it (see [PackedAudio]).
            val tag = tagLength(part)
            return if (tag > 0) tag until part.length() else packets
        }
        return 0 until part.length()
    }

    /** The [wanted] bytes of [file] are a transport stream's packets, and not bare sound under the same name. */
    private fun holdsPackets(file: File, wanted: LongRange): Boolean {
        val size = wanted.last + 1 - wanted.first
        if (track.container != StreamContainer.TRANSPORT_STREAM || size <= 0 || size % TransportTail.PACKET != 0L) return false
        return RandomAccessFile(file, "r").use {
            it.seek(wanted.first)
            it.read() == TransportTail.SYNC
        }
    }

    /** Appends the [wanted] bytes of [part]; for [goesOn] see [PictureEnds.trim]. Returns how much that was. */
    private fun append(
        part: File,
        out: FileChannel,
        wanted: LongRange = 0 until part.length(),
        packets: Boolean = holdsPackets(part, wanted),
        goesOn: (Int) -> Boolean = { true },
    ): Long = FileInputStream(part).channel.use { source ->
        val from = wanted.first
        val end = wanted.last + 1
        if (packets) {
            appendPackets(source, from, end, out, goesOn)
            return end - from
        }
        var at = from
        while (at < end) {
            val n = source.transferTo(at, end - at, out)
            if (n <= 0) throw IOException("Couldn't copy ${part.name}")
            at += n
        }
        maxOf(0, end - from)
    }

    private fun appendPackets(source: FileChannel, from: Long, end: Long, out: FileChannel, goesOn: (Int) -> Boolean) {
        if (room.isEmpty()) room = ByteArray(PacketNumbers.BUFFER_BYTES)
        var bytes = room
        var at = from
        // At the start of [bytes]: a picture whose end hasn't been read yet.
        var held = 0
        while (at < end) {
            if (held > bytes.size / 2) bytes = bytes.copyOf(bytes.size * 2)
            val size = minOf((bytes.size - held).toLong(), end - at).toInt()
            val read = ByteBuffer.wrap(bytes, held, size)
            while (read.hasRemaining()) if (source.read(read, at + read.position() - held) < 0) throw IOException("A part became shorter while it was joined")
            numbers.carryOn(bytes, held + size, startsPart = at == from, from = held)
            at += size
            val all = held + size
            var ready = pictures.trim(bytes, all, goesOn.takeIf { at == end })
            // Hardly a picture is that big: what is broken isn't collected for ever.
            if (all - ready >= LONGEST_PICTURE_BYTES) ready = pictures.trim(bytes, all) { true }
            val write = ByteBuffer.wrap(bytes, 0, ready)
            while (write.hasRemaining()) out.write(write)
            held = all - ready
            bytes.copyInto(bytes, 0, ready, all)
        }
    }

    private fun deletePart(index: Int) {
        partFile(dir, k, index).delete()
        freshFile(dir, k, index).delete()
    }

    private fun save(nextPart: Int, length: Long) {
        val tmp = File(dir, "t$k.joined.tmp")
        FileOutputStream(tmp).use { out ->
            out.write("$nextPart $length $numbers".trim().toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(record)) throw IOException("Couldn't rename ${tmp.name}")
        // The rename itself on disk before any part is deleted (a power cut could otherwise
        // keep an older record with the parts gone, and the track would be fetched again).
        syncFolder(dir)
    }

    private companion object {
        /** Enough of a part to see whether it begins with a tag. */
        const val TAG_HEADER_BYTES = 10

        const val LONGEST_PICTURE_BYTES = 8 shl 20
    }
}

/** Where part [index] of [track] is kept until it is joined. */
internal fun partFile(dir: File, track: Int, index: Int) = File(dir, "t$track-$index.seg")

/**
 * ...and where it is until it is known to be on disk. A phone that loses its power can leave such a
 * file with its name and its size but not its bytes, so a start doesn't trust one: see [deleteFresh].
 */
internal fun freshFile(dir: File, track: Int, index: Int) = File(dir, "t$track-$index.new")

/** Part [index] of [track], under either name; null while it isn't here. */
internal fun arrived(dir: File, track: Int, index: Int): File? =
    partFile(dir, track, index).takeIf { it.exists() } ?: freshFile(dir, track, index).takeIf { it.exists() }

/** Makes sure that a part that came in is on disk, if it hasn't been joined yet. */
internal fun keepFresh(dir: File, track: Int, index: Int) {
    val fresh = freshFile(dir, track, index)
    if (!fresh.exists()) return
    FileChannel.open(fresh.toPath(), StandardOpenOption.READ).use { it.force(true) }
    if (!fresh.renameTo(partFile(dir, track, index))) throw IOException("Couldn't rename ${fresh.name}")
}

/** The parts an app that was closed hadn't made sure of: a second's worth, fetched again. */
internal fun deleteFresh(dir: File) {
    dir.listFiles { _, name -> name.endsWith(".new") }?.forEach { it.delete() }
}

/**
 * Puts the renames and deletes in [dir] on disk. Not every file system lets a folder be opened
 * for this; then it is left to the system, as before.
 */
internal fun syncFolder(dir: File) {
    runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
}

/** [e] as the download's failure when the disk is full; null for anything else. */
internal fun diskErrorOf(e: IOException): TransferException? {
    val full = DiskErrors.isOutOfSpace(e)
    return if (full) TransferException(DownloadError.STORAGE_FULL, retryable = false, message = e.message, cause = e) else null
}
