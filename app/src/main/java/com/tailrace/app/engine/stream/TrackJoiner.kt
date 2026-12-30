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
 * gap before it is appended, so little is left to do once the last part is here. A fragmented
 * MP4 gets its init part at the start of every file.
 *
 * A run being written is `t<k>-g<n>.join.tmp`, renamed to its [JoinedTrack.files] entry once
 * complete. How far the joining got is kept in `t<k>.joined` ("next part, bytes of the run
 * being written"), written only once those bytes are on disk; a part is deleted only after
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
        val saved = runCatching { record.readText().trim().split(' ').map { it.toLong() } }.getOrNull()
        if (saved == null || saved.size != 2 || saved[0] < first || saved[0] > end || saved[1] < 0) return startOver()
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
        }
        next = savedNext.toInt()
        kept = savedLength
        // Joined before the app stopped, and not deleted yet.
        for (j in first until next) partFile(dir, k, j).delete()
    }

    private fun startOver() {
        record.delete()
        joined.files.indices.forEach { tmpOf(it).delete() }
        joined.files.forEach { it.delete() }
        next = first
        kept = 0L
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
                val part = partFile(dir, k, next)
                val run = runsBefore(next)
                // A run's first part comes after the init part, which every run starts with.
                val runStart = track.hasInit && next == starts[run]
                if (!part.exists() || runStart && !partFile(dir, k, 0).exists()) break
                val channel = out ?: RandomAccessFile(tmpOf(run), "rw").channel.also {
                    it.truncate(kept)
                    it.position(kept)
                    out = it
                }
                if (runStart) written += append(partFile(dir, k, 0), channel)
                // Bare sound: the tag each part starts with would end the sound for whoever reads it (see [PackedAudio]).
                written += append(part, channel, skip = if (track.hasInit || next == starts[run]) 0 else tagLength(part))
                appended += next
                next++
                if (next == starts[run + 1]) {
                    if (track.container == StreamContainer.TRANSPORT_STREAM) endLastPicture(run, channel)
                    // The run is complete: it becomes a joined file, and the next run starts empty.
                    channel.force(false)
                    channel.close()
                    out = null
                    save(next, 0L)
                    kept = 0L
                    written = 0L
                    if (!tmpOf(run).renameTo(joined.files[run])) throw IOException("Couldn't rename ${tmpOf(run).name}")
                    appended.forEach { partFile(dir, k, it).delete() }
                    appended.clear()
                }
            }
            out?.let { channel ->
                if (appended.isNotEmpty()) {
                    channel.force(false)
                    save(next, written)
                    kept = written
                    appended.forEach { partFile(dir, k, it).delete() }
                }
            }
        } catch (e: IOException) {
            throw diskErrorOf(e) ?: e
        } finally {
            out?.close()
        }
        if (next == end) {
            if (!joined.done.createNewFile() && !joined.done.exists()) throw IOException("Couldn't mark ${joined.done.name}")
            if (track.hasInit) partFile(dir, k, 0).delete()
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

    /** So that the last picture isn't lost: see [TransportTail]. */
    private fun endLastPicture(run: Int, out: FileChannel) {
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

    /** Appends [part] but for its first [skip] bytes. Returns how much that was. */
    private fun append(part: File, out: FileChannel, skip: Long = 0): Long = FileInputStream(part).channel.use { source ->
        val size = source.size()
        var copied = minOf(skip, size)
        while (copied < size) {
            val n = source.transferTo(copied, size - copied, out)
            if (n <= 0) throw IOException("Couldn't copy ${part.name}")
            copied += n
        }
        size - minOf(skip, size)
    }

    private fun save(nextPart: Int, length: Long) {
        val tmp = File(dir, "t$k.joined.tmp")
        FileOutputStream(tmp).use { out ->
            out.write("$nextPart $length".toByteArray())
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
    }
}

/** Where part [index] of [track] is kept until it is joined. */
internal fun partFile(dir: File, track: Int, index: Int) = File(dir, "t$track-$index.seg")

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
