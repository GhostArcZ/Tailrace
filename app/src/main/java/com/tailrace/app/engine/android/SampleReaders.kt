package com.tailrace.app.engine.android

import android.media.MediaCodec
import android.media.MediaExtractor
import android.os.Build
import com.tailrace.app.engine.stream.ParameterSets
import java.io.IOException
import java.nio.ByteBuffer

/** The samples of one input, in order. */
internal interface Samples {
    /** The next sample, until [advance]; its time is the one in the output, before the start is taken off. Null at the end, and while it [isWaiting]. */
    fun head(): Sample?

    /** There is more to come, once another input has got further. */
    val isWaiting: Boolean get() = false

    fun advance()
}

/** Reads [source] on the calling thread, one sample at a time into one buffer. */
internal class SourceReader(val source: RemuxSource, bufferBytes: Int, private val knowsSampleSize: Boolean) : Samples {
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
        sample.isWrapped = rate != null && source.isWrapped(track, sample.data, size)
        val span = if (rate != null && sample.isWrapped) forEachAdtsFrame(sample.data, size, rate) { _, _, _, _ -> } else 0L
        source.ends.getOrPut(track) { TrackEnd() }.add(time, span)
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
internal class ReadAhead(from: SourceReader) : Samples, AutoCloseable {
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
                queue.put(sample.track, sample.data, sample.info, sample.isWrapped)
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

private fun keyFrameFlag(sampleFlags: Int): Int =
    if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0

/** No real sample is near this: a file that claims one is broken, and must not take the memory. */
private const val MAX_SAMPLE_BYTES = 64L shl 20
private const val SAMPLE_HEADROOM = 64
