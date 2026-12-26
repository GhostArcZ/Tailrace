package com.tailrace.app.engine.stream

import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile

/**
 * A file read while it is still being written: a read past what is there waits until it is, the
 * file is complete, or nobody wants it any more. The writer only ever adds to its end, says how
 * far it got ([grew]), and may rename it once: [places] are the names it can have.
 */
class GrowingFile(private vararg val places: File) : Closeable {
    private val lock = Object()
    private var file: RandomAccessFile? = null
    private var length = 0L

    /** Nothing more is added. */
    @Volatile var isComplete = false
        private set

    /** Closed, or no longer the file it was: whoever reads it is told it ends here, which needn't be true. */
    @Volatile var isStopped = false
        private set

    /** How far it was read from its start on, but for small bits left out ([read]). */
    private var readUpTo = 0L

    val name: String get() = places.last().name

    /**
     * It was read to its end, and not just until whoever read it had enough: an extractor can stop
     * early without a word. A little may be left at the end (an index, which nobody needs then).
     */
    val isReadThrough: Boolean get() = synchronized(lock) { isComplete && readUpTo >= length - minOf(END_BYTES, length / 10) }

    /** [size] bytes from [position] were used. */
    fun read(position: Long, size: Int) = synchronized(lock) {
        if (position <= readUpTo + GAP_BYTES) readUpTo = maxOf(readUpTo, position + size)
    }

    /** How long it is, or -1 while that isn't known. */
    val size: Long get() = synchronized(lock) { if (isComplete) length else -1L }

    /** The first [length] bytes are there now; [complete]: and that is all of it. */
    fun grew(length: Long, complete: Boolean) = synchronized(lock) {
        this.length = length
        isComplete = complete
        lock.notifyAll()
    }

    /**
     * Reads up to [size] bytes from [position], waiting until there is at least one. -1 at the end
     * of the complete file, and once it was [closed][close].
     */
    fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = synchronized(lock) {
        if (size == 0) return 0
        try {
            while (!isStopped && !isComplete && length <= position) lock.wait()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            isStopped = true
        }
        if (isStopped || length <= position) return -1
        try {
            val source = file ?: open().also { file = it }
            source.seek(position)
            val n = source.read(buffer, offset, minOf(size.toLong(), length - position).toInt())
            // Shorter than the writer said: not the file it was.
            if (n < 0) isStopped = true
            n
        } catch (e: IOException) {
            isStopped = true
            -1
        }
    }

    private fun open(): RandomAccessFile {
        // Renamed between two looks, it is found under its other name on the next round.
        repeat(OPEN_TRIES) {
            for (place in places) {
                try {
                    return RandomAccessFile(place, "r")
                } catch (e: FileNotFoundException) {
                    // Under its other name.
                }
            }
        }
        throw FileNotFoundException(name)
    }

    /** Closes the file until it is read again: a stream in very many pieces has as many files, and only so many can be open. */
    fun rest() = synchronized(lock) {
        file?.let { runCatching { it.close() } }
        file = null
    }

    /** Lets go of it, and of anyone waiting for more. */
    override fun close() = synchronized(lock) {
        isStopped = true
        rest()
        lock.notifyAll()
    }

    private companion object {
        const val OPEN_TRIES = 3

        /** Samples of a track that isn't wanted are jumped over; a big picture is about this. */
        const val GAP_BYTES = 1L shl 20
        const val END_BYTES = 64L shl 10
    }
}
