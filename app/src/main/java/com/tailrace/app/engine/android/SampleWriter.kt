package com.tailrace.app.engine.android

import android.media.MediaCodec
import android.media.MediaMuxer
import java.nio.ByteBuffer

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
