package com.tailrace.app.engine.android

import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.tailrace.app.engine.stream.GrowingFile
import com.tailrace.app.engine.stream.ParameterSets
import com.tailrace.app.engine.stream.RunClock
import java.io.IOException
import java.nio.ByteBuffer

/** A file of an input, as an extractor opens it; it can be opened several times. [openToCopy]: by the one whose samples are written. */
internal class RemuxPiece(
    val name: String,
    /** How long it is; -1 when that isn't known. */
    val length: () -> Long,
    /** Reads from its start into the array, as much as there is; returns how much. */
    val head: (ByteArray) -> Int,
    val openToCopy: (MediaExtractor) -> Unit,
    val openIn: (MediaExtractor) -> Unit = openToCopy,
    /** Still being written: nothing can be looked up in it without waiting for it. */
    val grows: Boolean = false,
) {
    fun head(bytes: Int): ByteArray = ByteArray(bytes).let { it.copyOf(head(it).coerceAtLeast(0)) }
}

/** [file] for an extractor, which waits here for what isn't written yet. */
internal class GrowingSource(private val file: GrowingFile, private val copies: Boolean) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        val n = file.readAt(position, buffer, offset, size)
        if (copies && n > 0) file.read(position, n)
        return n
    }

    /** -1 (not known) while it grows: the extractor then doesn't look for anything at its end. */
    override fun getSize(): Long = file.size

    /** Other extractors may be reading it: they open it again, and whoever made it closes it for good. */
    override fun close() = file.rest()
}

/**
 * One input: the files it is made of, played in order. The first file decides which tracks are
 * copied; each later one must have the same kinds of tracks. Its samples are moved in time so
 * that it starts where the one before ended.
 */
internal class RemuxSource(val files: List<RemuxPiece>, val extractors: MutableList<MediaExtractor>) {
    lateinit var extractor: MediaExtractor
    private var chunk = -1

    /** Extractor track index (of the file being read) to the muxer track it is written to. */
    var muxerTracks = HashMap<Int, Int>()

    /** The copied tracks' types in the first file, in order: what every later file has to match. */
    val mimes = mutableListOf<String>()
    val muxerTrackList = mutableListOf<Int>()
    val formats = mutableListOf<MediaFormat>()

    /** Muxer track to sample rate, for AAC tracks: a transport stream hands these over in ADTS wrappers. */
    val aacRates = HashMap<Int, Int>()

    /** The muxer tracks whose AAC is known to come in ADTS wrappers in the file being read. */
    private val wrapped = HashSet<Int>()

    /** Whether the AAC sample of [track] in [data] is in wrappers: once one surely was, those that only begin like it are too. */
    fun isWrapped(track: Int, data: ByteBuffer, size: Int): Boolean = when {
        track in wrapped -> isAdts(data, size)
        isSurelyAdts(data, size) -> wrapped.add(track)
        else -> false
    }

    private fun noteWrapped(track: Int, format: MediaFormat) {
        if (format.containsKey(MediaFormat.KEY_IS_ADTS) && format.getInteger(MediaFormat.KEY_IS_ADTS) == 1) wrapped += track else wrapped -= track
    }

    /** How many samples were written from this input: none means it was skipped, which must not pass silently. */
    var written = 0

    /** What they weighed, and whether all the tracks its first file has are copied: then that is most of what the files weigh. */
    var bytes = 0L
    var copiesAll = false

    /** Added to every sample time of the file being read, so it follows the one before. */
    var shift = 0L

    /** Shared with the inputs of the same stream when their files are the same runs of it: see [RunClock]. */
    var clock: RunClock? = null

    /** It has the picture, which the others go by. */
    var leads = false

    /** How long after the picture's file of the same run this one's starts, by the clock their packets have; null when that isn't known. */
    var behind: (Int) -> Long? = { null }

    /** Called before this input waits for the picture's to get to the same run. */
    var onWait: (Int) -> Unit = {}

    /** Muxer track to the decoder settings its file begins with, for H.264 and HEVC pictures (see [ParameterSets]). */
    val pictureHeaders = HashMap<Int, PictureHeaders>()

    /** Muxer track to where what was read of it ends, with [shift] applied. */
    val ends = HashMap<Int, TrackEnd>()

    /**
     * Offsets added on top of [shift] to the file being read: [0] is none, and each later one
     * starts where the track that saw its clock go back left off (see [time]).
     */
    private val offsets = arrayListOf(0L)

    /** Muxer track to the offset it is on, to the latest time its clock read, and to the smallest step between two of its samples. */
    private val trackEpoch = HashMap<Int, Int>()
    private val latest = HashMap<Int, Long>()
    private val step = HashMap<Int, Long>()
    private val previous = HashMap<Int, Long>()

    private var inspected = false
    private var current = 0L
    private var scanned = false

    /**
     * Reads the file once more, with only the picture (or, with none, the first track)
     * selected, and puts down where its clock starts over and where it has to continue
     * instead. The picture decides because it is what shows a wrong time; the sound
     * of a piece is a little shorter or longer than it, and that is left to the overlap
     * trimming and to a small gap, which nobody sees. It can't be learned while copying: the
     * extractor hands out the tracks by their times, so the sound can be several pieces
     * ahead of the picture. Done the first time a clock is seen to start over (see [time]):
     * the scan reads the file on its own, so it finds the same moves whenever it runs.
     */
    private fun scan() {
        scanned = true
        val index = muxerTracks.keys.sorted().let { all ->
            all.firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") } ?: all.firstOrNull()
        } ?: return
        val one = MediaExtractor()
        try {
            files[chunk].openIn(one)
            one.selectTrack(index)
            var top: Long? = null
            var previousTime: Long? = null
            var smallest = Long.MAX_VALUE
            while (one.sampleTrackIndex >= 0) {
                val raw = one.sampleTime
                if (top != null && raw < top - RESET_US) {
                    val gap = if (smallest == Long.MAX_VALUE) FRAME_GAP_US else smallest
                    offsets += top + gap + offsets.last() - raw
                    top = null
                    previousTime = null
                    smallest = Long.MAX_VALUE
                }
                val before = previousTime
                if (before != null) {
                    val d = Math.abs(raw - before)
                    if (d >= MIN_STEP_US && d < smallest) smallest = d
                }
                previousTime = raw
                if (top == null || raw > top) top = raw
                one.advance()
            }
        } catch (e: RuntimeException) {
            // A file that can't be scanned is copied as it is, as it was before the scan.
        } finally {
            one.release()
        }
    }

    /**
     * The time of the sample the extractor is on in the output, with every move applied. A
     * server that cuts a stream into pieces whose clocks each start over, without saying so with
     * a discontinuity tag, makes the file's clock go back at each piece. Written as it came,
     * the pictures of one piece land on those of the one before and the video stutters at a
     * fraction of its frame rate, so a clock that goes back by more than [RESET_US] is moved
     * to continue from where it left off ([scan] works out by how much). The n-th time a
     * track's clock starts over, it takes the n-th move, which keeps sound and picture in step.
     */
    fun time(): Long {
        if (inspected) return current
        val track = muxerTracks[extractor.sampleTrackIndex]
        val raw = extractor.sampleTime
        var offset = 0L
        if (track != null) {
            var epoch = trackEpoch[track] ?: 0
            val top = latest[track]
            if (top != null && raw < top - RESET_US) {
                // Read only now: until a clock first starts over, every sample takes the first
                // move, which is none, so a clean file (most of them) is read once, not twice.
                if (!scanned) scan()
                epoch++
                if (epoch > offsets.lastIndex) {
                    // More restarts than the picture had: this track continues from its own end.
                    offsets += top + (step[track] ?: FRAME_GAP_US) + offsets[epoch - 1] - raw
                }
                trackEpoch[track] = epoch
                latest.remove(track)
                previous.remove(track)
            }
            offset = offsets[epoch]
        }
        current = raw + shift + offset
        inspected = true
        return current
    }

    /** Records that the sample of [track] read at [raw] (the file's own clock) was taken. */
    fun taken(track: Int, raw: Long) {
        val before = previous[track]
        if (before != null) {
            val d = Math.abs(raw - before)
            if (d >= MIN_STEP_US && d < (step[track] ?: Long.MAX_VALUE)) step[track] = d
        }
        previous[track] = raw
        val top = latest[track]
        if (top == null || raw > top) latest[track] = raw
    }

    fun advance() {
        extractor.advance()
        inspected = false
    }

    val hasSample: Boolean
        get() {
            // A file that has run out hands over to the next one.
            while (extractor.sampleTrackIndex < 0 && chunk + 1 < files.size) openNext()
            return extractor.sampleTrackIndex >= 0
        }

    /** The first track of [kind] ("video/", "audio/") in the file just opened. */
    fun firstTrack(kind: String): Int? =
        (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(kind) }

    /** Copies track [i] of the first file into [muxer]; false when the MP4 can't hold it. */
    fun add(muxer: MediaMuxer, i: Int, format: MediaFormat = extractor.getTrackFormat(i)): Boolean {
        val track = try {
            muxer.addTrack(format)
        } catch (e: IllegalArgumentException) {
            return false
        } catch (e: IllegalStateException) {
            return false
        }
        extractor.selectTrack(i)
        muxerTracks[i] = track
        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC && format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            aacRates[track] = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        }
        return true
    }

    /**
     * The settings for the sound, track [i] of the first file. An MP4 holds one set of them for
     * all of it, but an advert can have another sample rate or other channels than the show, and
     * then plays at the wrong pitch. Those of most of the stream are taken: the first file is
     * often an advert, and the whole show would sound wrong for it.
     */
    fun mainSound(i: Int): MediaFormat {
        val first = extractor.getTrackFormat(i)
        if (files.size < 2 || files.any { it.grows } || first.getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_AUDIO_AAC) return first
        val formats = files.mapIndexed { n, file ->
            if (n == 0) return@mapIndexed first
            val one = MediaExtractor()
            try {
                file.openIn(one)
                (0 until one.trackCount).map(one::getTrackFormat).firstOrNull { it.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC }
            } catch (e: IOException) {
                // Said when it is that file's turn to be copied.
                null
            } finally {
                one.release()
            }
        }
        val weights = files.indices.filter { formats[it] != null }.groupBy { SoundSettings.of(formats[it]!!) }
            .mapValues { (_, of) -> of.sumOf { files[it].length() } to formats[of.first()]!! }
        return weights.values.maxBy { it.first }.second
    }

    /** The copied tracks in file order: how every later file is matched to them. */
    fun settle() {
        copiesAll = muxerTracks.size == extractor.trackCount
        for ((i, track) in muxerTracks.toSortedMap()) {
            val format = extractor.getTrackFormat(i)
            mimes += format.getString(MediaFormat.KEY_MIME).orEmpty()
            muxerTrackList += track
            formats += format
            noteHeaders(track, format)
            noteWrapped(track, format)
        }
    }

    /** Only a stream of several runs can change its settings on the way. */
    private fun noteHeaders(track: Int, format: MediaFormat) {
        val hevc = when (format.getString(MediaFormat.KEY_MIME)) {
            MediaFormat.MIMETYPE_VIDEO_AVC -> false
            MediaFormat.MIMETYPE_VIDEO_HEVC -> true
            else -> return
        }
        pictureHeaders.remove(track)
        if (files.size < 2) return
        val sets = listOf("csd-0", "csd-1").mapNotNull { key -> format.getByteBuffer(key)?.duplicate()?.let { b -> ByteArray(b.remaining()).also(b::get) } }
        if (sets.isNotEmpty()) pictureHeaders[track] = PictureHeaders(sets.reduce(ByteArray::plus), hevc)
    }

    /** Opens the next file. The first one is read by the caller, which decides the tracks; a later one is set up here. */
    fun openNext() {
        // Release the finished chunk's extractor right away so long multi-chunk streams don't hold N open FDs.
        if (chunk >= 0) {
            val previous = extractor
            extractors.remove(previous)
            runCatching { previous.release() }
        }
        chunk++
        val file = files[chunk]
        val e = MediaExtractor().also { extractors += it }
        try {
            file.openToCopy(e)
        } catch (ex: IOException) {
            throw IOException("Couldn't read ${file.name}: ${ex.message}", ex)
        }
        extractor = e
        inspected = false
        scanned = false
        offsets.clear()
        offsets += 0L
        trackEpoch.clear()
        latest.clear()
        step.clear()
        previous.clear()
        if (chunk > 0) {
            selectLikeFirst()
            rebase()
        }
    }

    /** Selects, in the file just opened, the tracks the first file had, and points them at the same muxer tracks. */
    private fun selectLikeFirst() {
        val next = HashMap<Int, Int>()
        for ((n, mime) in mimes.withIndex()) {
            // They needn't come in the same order: an advert can have its sound first.
            val found = (0 until extractor.trackCount).firstOrNull { it !in next && extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == mime } ?: -1
            if (found < 0) throw IOException("${files[chunk].name} has no $mime track, which the stream began with")
            // Which settings most of it has can't be told yet: it is combined again once all of it is here (see [mainSound]).
            if (files[chunk].grows && mime == MediaFormat.MIMETYPE_AUDIO_AAC && SoundSettings.of(extractor.getTrackFormat(found)) != SoundSettings.of(formats[n])) {
                throw IOException("The sound of ${files[chunk].name} has other settings than before")
            }
            extractor.selectTrack(found)
            next[found] = muxerTrackList[n]
            noteHeaders(muxerTrackList[n], extractor.getTrackFormat(found))
            noteWrapped(muxerTrackList[n], extractor.getTrackFormat(found))
        }
        muxerTracks = next
    }

    /** Moves the file just opened to follow what was written, however its own clock reads. */
    private fun rebase() {
        val clock = clock
        if (extractor.sampleTrackIndex < 0 || ends.isEmpty()) {
            if (leads) clock?.set(chunk, null)
            return
        }
        val own = ownShift()
        shift = when {
            clock == null -> own
            leads -> own.also { clock.set(chunk, RunClock.Move(it, it + extractor.sampleTime)) }
            else -> {
                if (!clock.knows(chunk)) onWait(chunk)
                // Each file of a transport stream is read from a zero of its own: what counts is when the picture starts, and how far from that this does.
                val beside = clock.moveOf(chunk)?.let { move -> behind(chunk)?.let { move.start + it - extractor.sampleTime } ?: move.shift }
                // Far from where this input itself would go on: the two don't share a clock (bare sound starts at zero).
                beside?.takeIf { Math.abs(it - own) < RESET_US } ?: own
            }
        }
    }

    /**
     * The smallest move that starts none of the copied tracks of the file just opened before it left
     * off: one of them goes on without a gap. Each is looked at by itself, as a track's first picture
     * can come later than its sound.
     */
    private fun ownShift(): Long {
        val moves = muxerTracks.mapNotNull { (index, track) ->
            val end = ends[track]?.time() ?: return@mapNotNull null
            if (muxerTracks.size == 1) return@mapNotNull end - extractor.sampleTime
            val one = MediaExtractor()
            try {
                files[chunk].openIn(one)
                one.selectTrack(index)
                if (one.sampleTrackIndex >= 0) end - one.sampleTime else null
            } finally {
                one.release()
            }
        }
        return moves.maxOrNull() ?: (ends.values.mapNotNull { it.time() }.max() - extractor.sampleTime)
    }
}

/** What a decoder has to know of AAC sound before it plays. */
internal data class SoundSettings(val rate: Int, val channels: Int, val config: List<Byte>) {
    companion object {
        fun of(format: MediaFormat) = SoundSettings(
            if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0,
            if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0,
            format.getByteBuffer("csd-0")?.duplicate()?.let { b -> ByteArray(b.remaining()).also(b::get).toList() }.orEmpty(),
        )
    }
}

internal class PictureHeaders(val bytes: ByteArray, val hevc: Boolean)

/** How long a picture shows when there is nothing to go by. */
private const val FRAME_GAP_US = 40_000L

/** A clock that goes back by more than this has started over (B-frames reorder by well under it, an overlapping join by half of it). */
private const val RESET_US = 1_000_000L

/** Samples closer than this are the same one read twice: not a step of the track's clock. */
private const val MIN_STEP_US = 5_000L
