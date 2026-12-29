package com.tailrace.app.engine.android

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.system.Os
import com.tailrace.app.engine.stream.GrowingFile
import com.tailrace.app.engine.stream.PackedAudio
import com.tailrace.app.engine.stream.ParameterSets
import com.tailrace.app.engine.stream.Remuxer
import com.tailrace.app.engine.stream.RunClock
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import javax.inject.Inject

/** [Remuxer] on the platform's `MediaExtractor` and `MediaMuxer`: no re-encoding, only repackaging. */
class AndroidRemuxer internal constructor(
    /** The size the sample buffer starts at, instead of the one the tracks ask for: for tests of samples that don't fit. */
    private val sampleBufferBytes: Int?,
    /** Whether the extractor can say how big a sample is (Android 9 and later); tests turn it off to run the older way. */
    private val knowsSampleSize: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
) : Remuxer {
    @Inject constructor() : this(null)

    /** A file of an input, as an extractor opens it; it can be opened several times. [openToCopy]: by the one whose samples are written. */
    private class Piece(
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
    private class GrowingSource(private val file: GrowingFile, private val copies: Boolean) : MediaDataSource() {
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
    private class Source(val files: List<Piece>, val extractors: MutableList<MediaExtractor>) {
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

        /** Called before this input waits for the picture's to get to the same run. */
        var onWait: (Int) -> Unit = {}

        /** Muxer track to the decoder settings its file begins with, for H.264 and HEVC pictures (see [ParameterSets]). */
        val pictureHeaders = HashMap<Int, PictureHeaders>()

        /** The latest sample time written, with [shift] applied. */
        var high = Long.MIN_VALUE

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
            var from = 0
            for ((n, mime) in mimes.withIndex()) {
                var found = -1
                for (i in from until extractor.trackCount) {
                    if (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) == mime) {
                        found = i
                        break
                    }
                }
                if (found < 0) throw IOException("${files[chunk].name} has no $mime track, which the stream began with")
                // Which settings most of it has can't be told yet: it is combined again once all of it is here (see [mainSound]).
                if (files[chunk].grows && mime == MediaFormat.MIMETYPE_AUDIO_AAC && SoundSettings.of(extractor.getTrackFormat(found)) != SoundSettings.of(formats[n])) {
                    throw IOException("The sound of ${files[chunk].name} has other settings than before")
                }
                extractor.selectTrack(found)
                next[found] = muxerTrackList[n]
                noteHeaders(muxerTrackList[n], extractor.getTrackFormat(found))
                from = found + 1
            }
            muxerTracks = next
        }

        /** Moves the file just opened to follow what was written, however its own clock reads. */
        private fun rebase() {
            val clock = clock
            if (extractor.sampleTrackIndex < 0 || high == Long.MIN_VALUE) {
                if (leads) clock?.set(chunk, null)
                return
            }
            val own = high + FRAME_GAP_US - firstSampleTime()
            shift = when {
                clock == null -> own
                leads -> own.also { clock.set(chunk, it) }
                else -> {
                    if (!clock.knows(chunk)) onWait(chunk)
                    // Far from where this input itself would go on: the two don't share a clock (bare sound starts at zero).
                    clock.shiftOf(chunk)?.takeIf { Math.abs(it - own) < RESET_US } ?: own
                }
            }
        }

        /**
         * When the earliest of the copied tracks starts in the file just opened. Not simply the
         * first sample in the file: a track's first picture can come later than its sound, and
         * every track has to start after where it left off.
         */
        private fun firstSampleTime(): Long {
            if (muxerTracks.size <= 1) return extractor.sampleTime
            var first = Long.MAX_VALUE
            for (index in muxerTracks.keys) {
                val one = MediaExtractor()
                try {
                    files[chunk].openIn(one)
                    one.selectTrack(index)
                    if (one.sampleTrackIndex >= 0) first = minOf(first, one.sampleTime)
                } finally {
                    one.release()
                }
            }
            return if (first == Long.MAX_VALUE) extractor.sampleTime else first
        }
    }

    /** What a decoder has to know of AAC sound before it plays. */
    private data class SoundSettings(val rate: Int, val channels: Int, val config: List<Byte>) {
        companion object {
            fun of(format: MediaFormat) = SoundSettings(
                if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0,
                if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0,
                format.getByteBuffer("csd-0")?.duplicate()?.let { b -> ByteArray(b.remaining()).also(b::get).toList() }.orEmpty(),
            )
        }
    }

    private class PictureHeaders(val bytes: ByteArray, val hevc: Boolean)

    override fun mux(inputs: List<List<File>>, output: FileDescriptor) =
        combine(inputs.map { files -> files.map { file -> Piece(file.name, file::length, { head -> readHead(file, head) }, { it.setDataSource(file.path) }) } }, output)

    private fun readHead(file: File, into: ByteArray): Int = file.inputStream().use { source ->
        var n = 0
        while (n < into.size) n += source.read(into, n, into.size - n).also { if (it < 0) return n }
        n
    }

    private fun readHead(file: GrowingFile, into: ByteArray): Int {
        var n = 0
        while (n < into.size) n += file.readAt(n.toLong(), into, n, into.size - n).also { if (it < 0) return n }
        return n
    }

    override fun muxGrowing(inputs: List<List<GrowingFile>>, output: FileDescriptor): Boolean {
        val all = inputs.flatten()
        val pieces = inputs.map { files ->
            files.map { file ->
                Piece(file.name, { file.size }, { head -> readHead(file, head) }, { it.setDataSource(GrowingSource(file, copies = true)) }, { it.setDataSource(GrowingSource(file, copies = false)) }, grows = true)
            }
        }
        combine(pieces, output) {
            if (all.any { it.isStopped }) throw IOException("Stopped")
        }
        return true
    }

    /** [check] is called before every sample, and throws to stop. */
    private fun combine(inputs: List<List<Piece>>, output: FileDescriptor, check: () -> Unit = {}) {
        // Each input can be read on a thread of its own, which opens and lets go of its files.
        val extractors = java.util.Collections.synchronizedList(mutableListOf<MediaExtractor>())
        var muxer: MediaMuxer? = null
        var started = false
        try {
            // Each input's first file, opened once: the tracks it has decide what is copied from where,
            // and into which file: VP8/VP9 pictures (or Opus/Vorbis sound alone) go in a WebM.
            val opened = inputs.filter { it.isNotEmpty() }.map { files -> Source(files, extractors).also { it.openNext() } }
            val webm = isWebm(opened)
            muxer = MediaMuxer(output, if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            // The picture: the first video track found.
            for (source in opened) {
                val i = source.firstTrack("video/") ?: continue
                val format = source.extractor.getTrackFormat(i)
                // The muxer takes only quarter turns; any other value would fail the whole combine.
                if (!webm && format.containsKey(MediaFormat.KEY_ROTATION)) {
                    format.getInteger(MediaFormat.KEY_ROTATION).takeIf { it in QUARTER_TURNS }?.let(muxer::setOrientationHint)
                }
                if (!source.add(muxer, i)) throw IOException("MP4 can't hold ${format.getString(MediaFormat.KEY_MIME)}")
                break
            }
            // The sound: a separate track (an HLS audio rendition, a DASH audio representation)
            // comes after the video and wins over sound the video file carries. One the MP4 can't
            // hold (E-AC-3, Opus) gives way to the next, so the video's own AAC is kept.
            var refused: String? = null
            var haveAudio = false
            for (source in opened.asReversed()) {
                val i = source.firstTrack("audio/") ?: continue
                if (source.add(muxer, i, source.mainSound(i))) {
                    haveAudio = true
                    break
                }
                refused = source.extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            }
            // Sound there was, and none of it fits: better to fail than save a silent video.
            if (!haveAudio && refused != null) throw IOException("MP4 can't hold $refused")
            val sources = opened.filter { it.muxerTracks.isNotEmpty() }.onEach { it.settle() }
            if (sources.isEmpty()) throw IOException("No video or audio found")
            alignPackedAudio(sources)
            val picture = sources.firstOrNull { s -> s.mimes.any { it.startsWith("video/") } }
            if (picture != null && sources.size > 1 && sources.all { it.files.size == picture.files.size }) {
                val clock = RunClock()
                sources.forEach { it.clock = clock }
                picture.leads = true
            }
            muxer.start()
            started = true
            // Reading the next samples goes on while the ones before are written, on two cores.
            val writer = SampleWriter(muxer)
            try {
                copySamples(writer, sources, check)
            } finally {
                // Lets the writer finish (or, after a failure, stop) before the muxer is touched again.
                writer.close()
            }
            writer.rethrow()
            // Stopping writes the index every player needs. A failure here (the disk filled up)
            // leaves a file nothing opens, so it is a failure of the whole remux, not a detail.
            started = false
            muxer.stop()
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            // The platform's muxer and extractor report a file they can't use in many ways.
            throw failure(output, e)
        } finally {
            extractors.toList().forEach { runCatching { it.release() } }
            if (muxer != null) {
                // Only after a failure: the muxer is still running and has to be let go.
                if (started) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }
        }
    }

    /** The first picture is VP8 or VP9, or there is none and the first sound is Opus or Vorbis: a WebM. */
    private fun isWebm(sources: List<Source>): Boolean {
        fun mimeOf(kind: String) = sources.firstNotNullOfOrNull { s -> s.firstTrack(kind)?.let { s.extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) } }
        val video = mimeOf("video/")
        if (video != null) return video == MediaFormat.MIMETYPE_VIDEO_VP8 || video == MediaFormat.MIMETYPE_VIDEO_VP9
        val audio = mimeOf("audio/")
        return audio == MediaFormat.MIMETYPE_AUDIO_OPUS || audio == MediaFormat.MIMETYPE_AUDIO_VORBIS
    }

    /**
     * The platform's writer doesn't say why it failed. With no room left where [output] is, that is
     * the reason, and it is named so the download fails as "storage full" and not as a stream that
     * can't be saved.
     */
    private fun failure(output: FileDescriptor, e: RuntimeException): IOException {
        val free = runCatching { Os.fstatvfs(output).let { it.f_bavail * it.f_frsize } }.getOrNull()
        return if (free != null && free < LOW_SPACE_BYTES) {
            IOException("No space left on device (ENOSPC)", e)
        } else {
            IOException("Couldn't combine the stream: ${e.message}", e)
        }
    }

    /** Writes every sample, always the one that comes first in time, so audio and video interleave. */
    private fun copySamples(writer: SampleWriter, sources: List<Source>, check: () -> Unit) {
        // Streams often start at a large timestamp (10 s into a transport stream): start at zero.
        val base = sources.filter { it.hasSample }.minOfOrNull { it.extractor.sampleTime + it.shift } ?: 0L
        // What the files say of their biggest sample is theirs to make up; the buffer grows for one that really is.
        val capacity = sources.flatMap { it.formats }.maxOf { f ->
            if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
        }.coerceIn(MIN_SAMPLE_BYTES, MAX_FIRST_BUFFER_BYTES)
        val readers = sources.map { SourceReader(it, sampleBufferBytes ?: capacity, knowsSampleSize) }
        // Picture and sound in files of their own are read side by side: finding the next sample
        // is most of the work, and neither has to wait for the other. One file has one reader anyway.
        val ahead = if (readers.size > 1) readers.map { ReadAhead(it) } else emptyList()
        try {
            interleave(writer, sources, ahead.ifEmpty { readers }, base, check)
        } finally {
            // Their extractors are let go next: nothing may be reading them any more.
            ahead.forEach { it.close() }
        }
        // An input that gave nothing would leave its track out of the video: better to fail than save half a video.
        if (sources.any { it.written == 0 }) throw IOException("An input had no samples to copy")
        // Nor may one that ended early without a word (an extractor stops at what it can't read).
        for (source in sources) {
            val all = source.files.sumOf { it.length() }
            if (source.copiesAll && all > SMALL_INPUT_BYTES && source.bytes < all / LEAST_SHARE) {
                throw IOException("Only ${source.bytes} of the $all bytes of ${source.files.first().name} could be read")
            }
        }
    }

    /**
     * Bare sound beside a picture in a transport stream: read on its own it starts at zero, whatever
     * the picture's clock says. The tag it begins with says when it starts on that clock.
     */
    private fun alignPackedAudio(sources: List<Source>) {
        val picture = sources.firstOrNull { s -> s.mimes.any { it.startsWith("video/") } } ?: return
        for (sound in sources) {
            if (sound === picture || picture.mimes.size > 1) continue
            val start = PackedAudio.startOf(sound.files.first().head(TAG_BYTES)) ?: continue
            val first = PackedAudio.firstPicture(picture.files.first().head(PICTURE_SEARCH_BYTES)) ?: continue
            val apart = PackedAudio.apart(start, first) ?: continue
            sound.shift = picture.extractor.sampleTime + apart - sound.extractor.sampleTime
        }
    }

    private fun interleave(writer: SampleWriter, sources: List<Source>, inputs: List<Samples>, base: Long, check: () -> Unit) {
        val info = MediaCodec.BufferInfo()
        val audioTracks = sources.flatMap { s -> s.mimes.zip(s.muxerTrackList).filter { it.first.startsWith("audio/") }.map { it.second } }.toSet()
        val aacRates = HashMap<Int, Int>().apply { sources.forEach { putAll(it.aacRates) } }
        // Audio track to the start of the last sound written. A badly stitched stream (an ad put in
        // a show) can hand over sound that reaches back over what was already written; the MP4
        // writer refuses sound that goes back in time, so the overlap is left out.
        val lastAudio = HashMap<Int, Long>()
        while (true) {
            check()
            // The input whose sample comes first; a loop, not a filtered list, as it runs for every sample.
            var next: Samples? = null
            var sample: Sample? = null
            for (input in inputs) {
                // None yet, also when it waits for the picture: that then goes on until it isn't.
                val s = input.head() ?: continue
                if (sample == null || s.info.presentationTimeUs < sample.info.presentationTimeUs) {
                    next = input
                    sample = s
                }
            }
            if (next == null || sample == null) {
                if (inputs.any { it.isWaiting }) continue
                break
            }
            val track = sample.track
            val size = sample.info.size
            info.set(0, size, (sample.info.presentationTimeUs - base).coerceAtLeast(0), sample.info.flags)
            val rate = aacRates[track]
            if (rate != null && isAdts(sample.data, size)) {
                writeAdtsFrames(writer, track, sample.data, size, info, rate, lastAudio)
            } else if (track in audioTracks) {
                val last = lastAudio[track]
                if (last == null || info.presentationTimeUs > last) {
                    writer.writeSampleData(track, sample.data, info)
                    lastAudio[track] = info.presentationTimeUs
                }
            } else {
                writer.writeSampleData(track, sample.data, info)
            }
            next.advance()
        }
    }

    /** The samples of one input, in order. */
    private interface Samples {
        /** The next sample, until [advance]; its time is the one in the output, before the start is taken off. Null at the end, and while it [isWaiting]. */
        fun head(): Sample?

        /** There is more to come, once another input has got further. */
        val isWaiting: Boolean get() = false

        fun advance()
    }

    /** Reads [source] on the calling thread, one sample at a time into one buffer. */
    private class SourceReader(val source: Source, bufferBytes: Int, private val knowsSampleSize: Boolean) : Samples {
        private val sample = Sample(ByteBuffer.allocate(bufferBytes))
        private var read = false

        override fun head(): Sample? {
            while (!read) {
                if (!source.hasSample) return null
                read = read()
                source.advance()
            }
            return sample
        }

        override fun advance() {
            read = false
        }

        /** The sample the extractor is on; false when it is none of the copied ones. */
        private fun read(): Boolean {
            val extractor = source.extractor
            var size = readData(extractor)
            if (size < 0) return false
            val raw = extractor.sampleTime
            val time = source.time()
            // A file with both video and audio hands them over one sample at a time, either kind.
            val track = source.muxerTracks[extractor.sampleTrackIndex] ?: return false
            sample.track = track
            sample.info.set(0, size, time, keyFrameFlag(extractor.sampleFlags))
            source.taken(track, raw)
            source.written++
            source.bytes += size
            if (sample.info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) {
                source.pictureHeaders[track]?.let { headers ->
                    size = putHeaders(headers, size)
                    sample.info.set(0, size, time, sample.info.flags)
                }
            }
            // How far past its start this sample reaches: several AAC frames of one packet cover their length.
            val rate = source.aacRates[track]
            val span = if (rate != null && isAdts(sample.data, size)) forEachAdtsFrame(sample.data, size, rate) { _, _, _, _ -> } else 0L
            source.high = maxOf(source.high, time + span)
            return true
        }

        /** Puts [headers] in front of the picture in [sample] unless it has its own; returns how big it is then. */
        private fun putHeaders(headers: PictureHeaders, size: Int): Int {
            val at = ParameterSets.placeIn(sample.data.array(), size, headers.hevc)
            if (at < 0) return size
            val total = size + headers.bytes.size
            val from = sample.data.array()
            if (total > sample.data.capacity()) {
                sample.data = ByteBuffer.allocate(total + SAMPLE_HEADROOM)
                from.copyInto(sample.data.array(), 0, 0, at)
            }
            from.copyInto(sample.data.array(), at + headers.bytes.size, at, size)
            headers.bytes.copyInto(sample.data.array(), at)
            sample.data.position(0).limit(total)
            return total
        }

        /**
         * Room first: the extractor refuses (IllegalArgumentException) a sample that doesn't
         * fit, it doesn't hand over a part of it. A 4K key frame can be more than the tracks said.
         * Android 9 says how big the sample is; before it, a refused read is tried again with
         * twice the room (Android 8 has no sampleSize: calling it there fails every remux).
         */
        private fun readData(extractor: MediaExtractor): Int {
            if (knowsSampleSize && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val needed = extractor.sampleSize
                if (needed > MAX_SAMPLE_BYTES) throw IOException("A sample of $needed bytes is too big to copy")
                if (needed > sample.data.capacity()) sample.data = ByteBuffer.allocate(needed.toInt() + SAMPLE_HEADROOM)
                sample.data.clear()
                return extractor.readSampleData(sample.data, 0)
            }
            while (true) {
                sample.data.clear()
                try {
                    return extractor.readSampleData(sample.data, 0)
                } catch (e: IllegalArgumentException) {
                    if (sample.data.capacity() >= MAX_SAMPLE_BYTES) throw IOException("A sample is too big to copy", e)
                    sample.data = ByteBuffer.allocate(minOf(sample.data.capacity().toLong() * 2, MAX_SAMPLE_BYTES).toInt())
                }
            }
        }
    }

    /**
     * Reads [from] on a thread of its own, some samples ahead of the one that is wanted (see
     * [SampleQueue] for how many). A failure there is thrown by [head] once the samples before it are used.
     */
    private class ReadAhead(from: SourceReader) : Samples, AutoCloseable {
        private val queue = SampleQueue(SLOTS, BUDGET_BYTES)

        @Volatile private var failure: Throwable? = null
        private var head: Sample? = null
        private var ended = false

        /** The run this input waits for the picture to get to; -1 for none. */
        private var waitsFor = -1
        private val clock = from.source.clock
        private val leads = from.source.leads

        override val isWaiting: Boolean get() = waitsFor >= 0

        private val thread = Thread({
            from.source.onWait = { run -> queue.waitFor(run) }
            try {
                while (true) {
                    val sample = from.head() ?: break
                    queue.put(sample.track, sample.data, sample.info)
                    from.advance()
                }
            } catch (e: InterruptedException) {
                // Closed: nobody wants the rest.
            } catch (t: Throwable) {
                failure = t
            }
            if (leads) clock?.end()
            queue.finish()
        }, "Tailrace-demux").apply { start() }

        override fun head(): Sample? {
            while (head == null && !ended) {
                // Taking its next sample would wait for the picture's reader, which may itself be
                // waiting for its samples to be written: it is passed over until it can go on.
                if (waitsFor >= 0) {
                    if (clock?.knows(waitsFor) == false) return null
                    waitsFor = -1
                }
                val next = queue.take()
                if (next == null) {
                    ended = true
                    failure?.let { throw it }
                } else if (next is Wait) {
                    waitsFor = next.run
                } else {
                    head = next
                }
            }
            return head
        }

        override fun advance() {
            head?.let(queue::recycle)
            head = null
        }

        /** Stops reading, wherever it is, and returns once it has stopped. */
        override fun close() {
            thread.interrupt()
            var interrupted = false
            while (true) {
                try {
                    thread.join()
                    break
                } catch (e: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }

        private companion object {
            /** Sound comes in many small samples: enough of them to bridge the reading of a key frame. */
            const val SLOTS = 32
            const val BUDGET_BYTES = 16L shl 20
        }
    }

    /**
     * A transport stream's AAC arrives as the payload of whole packets: several frames in a row,
     * each behind an ADTS header. MP4 wants one bare frame per sample, so each frame is written on
     * its own, without its header, a frame's length (1024 samples) after the one before. Left as it
     * came, ffmpeg still plays it, but other players don't have to. The length comes from each
     * frame's own sample rate: an ad stitched into a show can have another one than the show.
     * A frame that starts more than half a frame before the end of the last one written (pieces
     * whose sound overlaps) is left out.
     */
    private fun writeAdtsFrames(
        writer: SampleWriter,
        track: Int,
        buffer: ByteBuffer,
        size: Int,
        info: MediaCodec.BufferInfo,
        sampleRate: Int,
        lastAudio: HashMap<Int, Long>,
    ) {
        val startUs = info.presentationTimeUs
        val flags = info.flags
        forEachAdtsFrame(buffer, size, sampleRate) { offset, length, elapsed, frameUs ->
            val time = startUs + elapsed
            val last = lastAudio[track]
            if (last == null || time >= last + frameUs / 2) {
                info.set(offset, length, time, flags)
                writer.writeSampleData(track, buffer, info)
                lastAudio[track] = time
            }
        }
    }

    private companion object {
        /** Enough of a file for the tag bare sound starts with, and to find a transport stream's first picture. */
        const val TAG_BYTES = 4 * 1024
        const val PICTURE_SEARCH_BYTES = 256 * 1024

        /** An input's samples are at least a quarter of it, however much its container adds; one under a megabyte isn't judged. */
        const val LEAST_SHARE = 4
        const val SMALL_INPUT_BYTES = 1L shl 20

        const val MIN_SAMPLE_BYTES = 1 shl 20
        const val MAX_FIRST_BUFFER_BYTES = 8 shl 20

        /** The rotations an MP4 can say. */
        val QUARTER_TURNS = setOf(0, 90, 180, 270)

        /** No real sample is near this: a file that claims one is broken, and must not take the memory. */
        const val MAX_SAMPLE_BYTES = 64L shl 20
        const val SAMPLE_HEADROOM = 64

        /** Less free space than this where the MP4 is written, and a failed write is a full disk. */
        const val LOW_SPACE_BYTES = 4L shl 20
        const val ADTS_MIN_HEADER = 7
        const val ADTS_CRC_HEADER = 9
        const val AAC_FRAME_SAMPLES = 1024L
        const val MICROS = 1_000_000L

        fun isAdts(buffer: ByteBuffer, size: Int): Boolean = size >= ADTS_MIN_HEADER && isAdtsHeader(buffer, 0)

        /** 12 bits of ones, then layer 00: the start of an ADTS frame. */
        private fun isAdtsHeader(buffer: ByteBuffer, offset: Int): Boolean =
            buffer.get(offset).toInt() and 0xFF == 0xFF && buffer.get(offset + 1).toInt() and 0xF6 == 0xF0

        /**
         * Each AAC frame in [buffer]: where it is without its header, its length, when it starts
         * after the first one and how long it lasts. Returns the time they cover together.
         */
        inline fun forEachAdtsFrame(buffer: ByteBuffer, size: Int, sampleRate: Int, onFrame: (offset: Int, length: Int, elapsedUs: Long, frameUs: Long) -> Unit): Long {
            var offset = 0
            var elapsed = 0L
            while (offset + ADTS_MIN_HEADER <= size) {
                if (!isAdtsHeader(buffer, offset)) break
                val header = if (buffer.get(offset + 1).toInt() and 1 == 1) ADTS_MIN_HEADER else ADTS_CRC_HEADER
                val length = ((buffer.get(offset + 3).toInt() and 3) shl 11) or
                    ((buffer.get(offset + 4).toInt() and 0xFF) shl 3) or
                    ((buffer.get(offset + 5).toInt() and 0xFF) shr 5)
                if (length < header || offset + length > size) break
                val rate = ADTS_RATES.getOrNull((buffer.get(offset + 2).toInt() shr 2) and 0xF) ?: sampleRate
                val frameUs = AAC_FRAME_SAMPLES * MICROS / rate
                onFrame(offset + header, length - header, elapsed, frameUs)
                offset += length
                elapsed += frameUs
            }
            return elapsed
        }

        private fun keyFrameFlag(sampleFlags: Int): Int =
            if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0

        /** ADTS sampling frequency index to the rate in Hz. */
        val ADTS_RATES = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        /** A later file follows the one before by about a video frame. */
        const val FRAME_GAP_US = 40_000L

        /** A clock that goes back by more than this has started over (B-frames reorder by well under it, an overlapping join by half of it). */
        const val RESET_US = 1_000_000L

        /** Samples closer than this are the same one read twice: not a step of the track's clock. */
        const val MIN_STEP_US = 5_000L
    }
}

/** One sample: [info] says which bytes of [data] it is, when it plays and whether it is a key frame. */
internal open class Sample(var data: ByteBuffer, val info: MediaCodec.BufferInfo = MediaCodec.BufferInfo()) {
    var track = 0
}

/** In place of a sample: the next one comes once the picture has got to run [run]. */
internal class Wait(val run: Int) : Sample(ByteBuffer.allocate(0))

/**
 * Samples on their way from one thread to another, in order. Each is copied into one of [slots]
 * buffers that go round between the two.
 *
 * The memory stays bounded however big the samples are: no more than [budgetBytes] are in it at
 * once (one sample bigger than that still goes, alone), and a buffer that grew past [KEEP_BYTES]
 * for a big sample is let go once it is used. At most slots × [KEEP_BYTES] are kept between samples.
 */
internal class SampleQueue(private val slots: Int, private val budgetBytes: Long) {
    /** Holds no more samples than there are [slots]: each needs a buffer. */
    private val queue = LinkedBlockingQueue<Sample>()
    private val free = ArrayBlockingQueue<Sample>(slots)
    private var made = 0

    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val spaceAvailable = lock.newCondition()

    /** Bytes of the samples put in and not recycled yet. */
    private var queuedBytes = 0L

    /** Copies the sample [info] describes out of [buffer], which can be used again at once. Waits for room. One thread puts. */
    fun put(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        lock.lock()
        try {
            while (queuedBytes > 0 && queuedBytes + info.size > budgetBytes) spaceAvailable.await()
            queuedBytes += info.size
        } finally {
            lock.unlock()
        }
        val sample = free.poll() ?: if (made < slots) Sample(ByteBuffer.allocate(info.size)).also { made++ } else free.take()
        if (sample.data.capacity() < info.size) sample.data = ByteBuffer.allocate(info.size)
        val source = buffer.duplicate()
        source.limit(info.offset + info.size).position(info.offset)
        sample.data.clear()
        sample.data.put(source)
        sample.data.flip()
        sample.track = track
        sample.info.set(0, info.size, info.presentationTimeUs, info.flags)
        queue.put(sample)
    }

    /** No more will be put in. Never waits: there is always room for this one. */
    fun finish() {
        queue.add(END)
    }

    /** The next sample will come only once the picture has got to run [run]. */
    fun waitFor(run: Int) {
        queue.add(Wait(run))
    }

    /** The next sample, waiting for it; null after the last. It is given back with [recycle]. */
    fun take(): Sample? = queue.take().takeIf { it !== END }

    fun recycle(sample: Sample) {
        lock.lock()
        try {
            queuedBytes -= sample.info.size
            spaceAvailable.signalAll()
        } finally {
            lock.unlock()
        }
        if (sample.data.capacity() > KEEP_BYTES) sample.data = ByteBuffer.allocate(0)
        free.add(sample)
    }

    private companion object {
        /** A buffer is kept for the next sample up to this size (HD key frames fit); a bigger one goes once used. */
        const val KEEP_BYTES = 1 shl 20
        val END = Sample(ByteBuffer.allocate(0))
    }
}

/**
 * Hands samples to [muxer] on a thread of its own. `MediaMuxer.writeSampleData` waits for the
 * muxer's own threads to take each sample, and the extractor spends as long again finding the
 * next one (a transport stream most of all), so done in turn on one thread most of each core sat
 * idle; with the writing here, reading and writing overlap. Samples are written in the order they
 * are given, and at most [slots] of them and [budgetBytes] wait (see [SampleQueue]).
 *
 * After a failure of the muxer the rest is let through unwritten, so the reading side never waits
 * for good; [writeSampleData] reports the failure at its next call, [rethrow] after [close].
 */
internal class SampleWriter(
    private val muxer: MediaMuxer,
    slots: Int = SLOTS,
    budgetBytes: Long = BUDGET_BYTES,
) : AutoCloseable {
    private val queue = SampleQueue(slots, budgetBytes)

    @Volatile private var failure: Throwable? = null
    private var closed = false

    private val thread = Thread({
        while (true) {
            val sample = queue.take() ?: break
            if (failure == null) {
                try {
                    muxer.writeSampleData(sample.track, sample.data, sample.info)
                } catch (t: Throwable) {
                    failure = t
                }
            }
            queue.recycle(sample)
        }
    }, "Tailrace-mux").apply { start() }

    /** Copies the sample [info] describes out of [buffer] and queues it: [buffer] can be used again at once. */
    fun writeSampleData(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        rethrow()
        queue.put(track, buffer, info)
    }

    /** Waits until every queued sample is written (or let through after a failure). */
    override fun close() {
        if (closed) return
        closed = true
        queue.finish()
        thread.join()
    }

    /** The muxer's failure, if it had one, as the muxer threw it. */
    fun rethrow() {
        failure?.let { throw it }
    }

    private companion object {
        /** Enough to keep both threads busy. */
        const val SLOTS = 16

        /** At most this much waits to be written: plenty to keep the writer busy. */
        const val BUDGET_BYTES = 32L shl 20
    }
}
