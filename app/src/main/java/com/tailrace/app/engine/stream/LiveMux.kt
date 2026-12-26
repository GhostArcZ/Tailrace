package com.tailrace.app.engine.stream

import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Semaphore

/**
 * Combines a stream's tracks into its MP4 while they are still being downloaded, so that hardly
 * anything is left to do once the last part is in. It reads the joined tracks as they grow and
 * waits where they end, so it is one pass over whole tracks like the usual one: no picture is lost
 * where two parts meet. It can't go on after a pause (an MP4 is only good once it is finished): the
 * next start reads what is joined by then from the beginning, at the speed of the disk.
 *
 * It only saves time. When it fails, or there is no room for it, its file is thrown away and the
 * tracks, which stay until an MP4 is complete, are combined at the end as before.
 */
internal class LiveMux private constructor(
    private val remuxer: Remuxer,
    private val target: File,
    /** By track, then by run of the same timeline. */
    private val inputs: List<List<GrowingFile>>,
) {
    private val result = CompletableDeferred<Boolean>()

    /** Nothing is written any more. */
    val isOver: Boolean get() = result.isCompleted

    /** The [run]-th file of [track] has [length] bytes now. */
    fun grew(track: Int, run: Int, length: Long, complete: Boolean) = inputs[track][run].grew(length, complete)

    /** True once the MP4 is complete and on disk; false when there is none. Every input has to be complete, or it waits for ever. */
    suspend fun await(): Boolean = result.await()

    /** Gives up, wherever it is, and waits until its file is gone. Without effect once it is over. */
    suspend fun stop() {
        letGo()
        result.await()
    }

    private fun letGo() = inputs.forEach { track -> track.forEach { it.close() } }

    private fun run() {
        var done = false
        try {
            RandomAccessFile(target, "rw").use { out ->
                out.setLength(0)
                done = remuxer.muxGrowing(inputs, out.fd) && inputs.all { track -> track.all { !it.isStopped && it.isReadThrough } }
                if (done) out.fd.sync()
            }
        } catch (e: Throwable) {
            // Out of memory too: on a thread of its own it would take the whole app with it, for
            // something that can still be done at the end.
            done = false
        } finally {
            letGo()
            if (!done) target.delete()
            slots.release()
            result.complete(done)
        }
    }

    companion object {
        /**
         * How many run at once. The system's extractor reads through a call back into the app that
         * waits there for the next part, and only so many calls can wait before others are held up.
         */
        private val slots = Semaphore(2)

        /** Starts one that writes [target], or returns null when enough are running. [names]: by track and run, the names its file can have. */
        fun start(remuxer: Remuxer, target: File, names: List<List<Array<File>>>): LiveMux? {
            if (!slots.tryAcquire()) return null
            val mux = LiveMux(remuxer, target, names.map { track -> track.map { GrowingFile(*it) } })
            Thread(mux::run, "Tailrace-livemux").start()
            return mux
        }
    }
}
