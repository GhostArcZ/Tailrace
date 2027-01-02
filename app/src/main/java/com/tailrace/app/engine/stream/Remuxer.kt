package com.tailrace.app.engine.stream

import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Turns the pieces of a stream, once they are joined into files, into one MP4 that any player
 * opens. Android's own `MediaExtractor` and `MediaMuxer` do it, so a fake stands in for tests that
 * don't run on a device.
 */
fun interface Remuxer {
    /**
     * Writes one MP4 into [output] (an empty file open for reading and writing) holding the video and audio of [inputs]. Each input is one track
     * (or a file with both) given as the files it is made of, which are played one after the other:
     * a new file starts where the one before it ended, whatever its own timestamps say (a stream's
     * discontinuities). The video is the first video track found; the sound is that of the last
     * input with any, so a separate audio track wins over sound the video file carries. Throws [IOException] when the streams can't be combined (a codec MP4
     * doesn't take, a broken file, a later file whose tracks differ from the first's).
     */
    fun mux(inputs: List<List<File>>, output: FileDescriptor)

    /** [mux] that can be stopped on the way: [check] is called again and again, and throws to stop it. */
    fun mux(inputs: List<List<File>>, output: FileDescriptor, check: () -> Unit) {
        check()
        mux(inputs, output)
        check()
    }

    /**
     * [mux] with files that are still being written: it waits for what isn't there yet. False when
     * it can't do that; then nothing was written.
     */
    fun muxGrowing(inputs: List<List<GrowingFile>>, output: FileDescriptor): Boolean = false
}

/** [Remuxer.mux] into the file at [output], made empty first. */
fun Remuxer.mux(inputs: List<List<File>>, output: File) {
    output.parentFile?.mkdirs()
    RandomAccessFile(output, "rw").use { raf ->
        raf.setLength(0)
        mux(inputs, raf.fd)
    }
}

/** Each of [files] is a whole track (or a file with both), played as one piece. */
fun Remuxer.muxFiles(files: List<File>, output: File) = mux(files.map { listOf(it) }, output)
