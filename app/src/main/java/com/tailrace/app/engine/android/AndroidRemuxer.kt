package com.tailrace.app.engine.android

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.system.Os
import com.tailrace.app.engine.stream.GrowingFile
import com.tailrace.app.engine.stream.PackedAudio
import com.tailrace.app.engine.stream.Remuxer
import com.tailrace.app.engine.stream.RunClock
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import javax.inject.Inject

/** [Remuxer] on the platform's `MediaExtractor` and `MediaMuxer`: no re-encoding, only repackaging. */
class AndroidRemuxer internal constructor(
    /** The size the sample buffer starts at, instead of the one the tracks ask for: for tests of samples that don't fit. */
    private val sampleBufferBytes: Int?,
    /** Whether the extractor can say how big a sample is (Android 9 and later); tests turn it off to run the older way. */
    private val knowsSampleSize: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
) : Remuxer {
    @Inject constructor() : this(null)

    override fun mux(inputs: List<List<File>>, output: FileDescriptor) = mux(inputs, output) {}

    override fun mux(inputs: List<List<File>>, output: FileDescriptor, check: () -> Unit) =
        combine(inputs.map { files -> files.map { file -> RemuxPiece(file.name, file::length, { head -> readHead(file, head) }, { it.setDataSource(file.path) }) } }, output, check = check)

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
                RemuxPiece(file.name, { file.size }, { head -> readHead(file, head) }, { it.setDataSource(GrowingSource(file, copies = true)) }, { it.setDataSource(GrowingSource(file, copies = false)) }, grows = true)
            }
        }
        // Once it failed nobody waits for more of them, least of all the threads that read ahead: stopping those can't end a read of the system's.
        combine(pieces, output, letGo = { all.forEach { it.close() } }) {
            if (all.any { it.isStopped }) throw IOException("Stopped")
        }
        return true
    }

    /** [check] is called before every sample, and throws to stop; [letGo] after a failure, before the reading of the files is waited for. */
    private fun combine(inputs: List<List<RemuxPiece>>, output: FileDescriptor, letGo: () -> Unit = {}, check: () -> Unit) {
        // Each input can be read on a thread of its own, which opens and lets go of its files.
        val extractors = java.util.Collections.synchronizedList(mutableListOf<MediaExtractor>())
        var muxer: MediaMuxer? = null
        var started = false
        try {
            // Each input's first file, opened once: the tracks it has decide what is copied from where,
            // and into which file: VP8/VP9 pictures (or Opus/Vorbis sound alone) go in a WebM.
            val opened = inputs.filter { it.isNotEmpty() }.map { files -> RemuxSource(files, extractors).also { it.openNext() } }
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
            val picture = sources.firstOrNull { s -> s.mimes.any { it.startsWith("video/") } }
            if (picture != null && sources.size > 1 && sources.all { it.files.size == picture.files.size }) {
                val clock = RunClock()
                sources.forEach { it.clock = clock }
                picture.leads = true
            }
            if (picture != null) alignSound(picture, sources - picture)
            muxer.start()
            started = true
            // Reading the next samples goes on while the ones before are written, on two cores.
            val writer = SampleWriter(muxer)
            try {
                copySamples(writer, sources, webm, letGo, check)
            } finally {
                // Lets the writer finish (or, after a failure, stop) before the muxer is touched again.
                writer.close()
            }
            writer.rethrow()
            // Stopping writes the index every player needs. A failure here (the disk filled up)
            // leaves a file nothing opens, so it is a failure of the whole remux, not a detail.
            started = false
            muxer.stop()
            // Planned first: a file that isn't as expected stays as it is.
            if (!webm) OpenFile(output).let { file -> runCatching { PictureStart.plan(file) }.getOrNull()?.write(file) }
        } catch (e: IOException) {
            throw e
        } catch (e: CancellationException) {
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
    private fun isWebm(sources: List<RemuxSource>): Boolean {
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
    private fun copySamples(writer: SampleWriter, sources: List<RemuxSource>, webm: Boolean, letGo: () -> Unit, check: () -> Unit) {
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
        var complete = false
        try {
            interleave(writer, sources, ahead.ifEmpty { readers }, base, webm, check)
            complete = true
        } finally {
            if (!complete) letGo()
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
     * Sound beside a picture in a transport stream: read on its own each starts at zero, whatever
     * the clock they share says. That clock is in the sound's own packets, or for bare sound in the
     * tag it begins with.
     */
    private fun alignSound(picture: RemuxSource, others: List<RemuxSource>) {
        if (picture.mimes.size > 1) return
        for (sound in others) {
            sound.behind = { run -> picture.files.getOrNull(run)?.let { apart(it, sound.files[run]) } }
            val apart = apart(picture.files.first(), sound.files.first()) ?: continue
            sound.shift = picture.extractor.sampleTime + apart - sound.extractor.sampleTime
        }
    }

    /** How long after [picture] [sound] starts by the clock they share; null when they don't say. */
    private fun apart(picture: RemuxPiece, sound: RemuxPiece): Long? {
        val start = PackedAudio.startOf(sound.head(TAG_BYTES)) ?: PackedAudio.firstSound(sound.head(SOUND_SEARCH_BYTES)) ?: return null
        val first = PackedAudio.firstPicture(picture.head(PICTURE_SEARCH_BYTES)) ?: return null
        return PackedAudio.apart(start, first)
    }

    private fun interleave(writer: SampleWriter, sources: List<RemuxSource>, inputs: List<Samples>, base: Long, webm: Boolean, check: () -> Unit) {
        val info = MediaCodec.BufferInfo()
        val audioTracks = sources.flatMap { s -> s.mimes.zip(s.muxerTrackList).filter { it.first.startsWith("audio/") }.map { it.second } }.toSet()
        val aacRates = HashMap<Int, Int>().apply { sources.forEach { putAll(it.aacRates) } }
        // Audio track to the start of the last sound written. A badly stitched stream (an ad put in
        // a show) can hand over sound that reaches back over what was already written; the MP4
        // writer refuses sound that goes back in time, so the overlap is left out.
        val lastAudio = HashMap<Int, Long>()
        var pictures = -1
        val end = PictureEnd()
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
            if (rate != null && sample.isWrapped) {
                writeAdtsFrames(writer, track, sample.data, size, info, rate, lastAudio)
            } else if (track in audioTracks) {
                val last = lastAudio[track]
                if (last == null || info.presentationTimeUs > last) {
                    writer.writeSampleData(track, sample.data, info)
                    lastAudio[track] = info.presentationTimeUs
                }
            } else {
                writer.writeSampleData(track, sample.data, info)
                pictures = track
                end.add(info.presentationTimeUs)
            }
            next.advance()
        }
        // An empty sample at the end says when the one before it is over; Android before 11 doesn't take
        // it for that, and a WebM would get an empty picture.
        val over = end.time()
        if (over != null && !webm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            info.set(0, 0, over, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            writer.writeSampleData(pictures, ByteBuffer.allocate(0), info)
        }
    }

    private companion object {
        /** Enough of a file for the tag bare sound starts with, and to find a transport stream's first sound or picture. */
        const val TAG_BYTES = 4 * 1024
        const val SOUND_SEARCH_BYTES = 16 * 1024
        const val PICTURE_SEARCH_BYTES = 256 * 1024

        /** An input's samples are at least a quarter of it, however much its container adds; one under a megabyte isn't judged. */
        const val LEAST_SHARE = 4
        const val SMALL_INPUT_BYTES = 1L shl 20

        const val MIN_SAMPLE_BYTES = 1 shl 20
        const val MAX_FIRST_BUFFER_BYTES = 8 shl 20

        /** The rotations an MP4 can say. */
        val QUARTER_TURNS = setOf(0, 90, 180, 270)

        /** Less free space than this where the MP4 is written, and a failed write is a full disk. */
        const val LOW_SPACE_BYTES = 4L shl 20
    }
}
