package com.tailrace.app.engine.android

import android.media.MediaCodec
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue

/** One sample: [info] says which bytes of [data] it is, when it plays and whether it is a key frame. */
internal open class Sample(var data: ByteBuffer, val info: MediaCodec.BufferInfo = MediaCodec.BufferInfo()) {
    var track = 0

    /** Its AAC frames are in ADTS wrappers. */
    var isWrapped = false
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
    fun put(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo, isWrapped: Boolean = false) {
        lock.lock()
        try {
            while (queuedBytes > 0 && queuedBytes + info.size > budgetBytes) spaceAvailable.await()
            queuedBytes += info.size
        } finally {
            lock.unlock()
        }
        val sample = free.poll() ?: if (made < slots) Sample(ByteBuffer.allocate(roomFor(info.size))).also { made++ } else free.take()
        if (sample.data.capacity() < info.size) sample.data = ByteBuffer.allocate(roomFor(info.size))
        val source = buffer.duplicate()
        source.limit(info.offset + info.size).position(info.offset)
        sample.data.clear()
        sample.data.put(source)
        sample.data.flip()
        sample.track = track
        sample.isWrapped = isWrapped
        sample.info.set(0, info.size, info.presentationTimeUs, info.flags)
        queue.put(sample)
    }

    /** In steps, so that a sample a little bigger than the ones before fits as well. */
    private fun roomFor(size: Int) = if (size > KEEP_BYTES) size else (size + ROOM_STEP - 1) / ROOM_STEP * ROOM_STEP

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
        const val ROOM_STEP = 16 * 1024
        val END = Sample(ByteBuffer.allocate(0))
    }
}
