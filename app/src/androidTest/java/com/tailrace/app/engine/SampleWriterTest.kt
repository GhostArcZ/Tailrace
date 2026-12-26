package com.tailrace.app.engine

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.engine.android.SampleWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** The remuxer's writing thread: what goes wrong there reaches the reading side, which never waits for good. */
@RunWith(AndroidJUnit4::class)
class SampleWriterTest {
    private val out = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "writer.mp4")

    private fun aac(): MediaFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44_100, 2).apply {
        // AAC-LC, 44.1 kHz, stereo.
        setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0x12, 0x10)))
    }

    private fun frame(time: Long) = MediaCodec.BufferInfo().apply { set(2, 4, time, 0) }

    @Test
    fun aFailureOfTheMuxerReachesTheReadingSide() {
        RandomAccessFile(out, "rw").use { file ->
            val muxer = MediaMuxer(file.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val track = muxer.addTrack(aac())
            muxer.start()
            val writer = SampleWriter(muxer, slots = 2)
            val data = ByteBuffer.wrap(ByteArray(8) { it.toByte() })
            // A track the muxer doesn't have: it throws on the writing thread.
            writer.writeSampleData(track + 5, data, frame(0))
            // Far more samples than there are buffers: none of these may hang once the writer has failed.
            val failed = try {
                repeat(100) { writer.writeSampleData(track, data, frame(it * 23_000L)) }
                writer.close()
                writer.rethrow()
                null
            } catch (e: RuntimeException) {
                e
            }
            writer.close()
            assertTrue("the muxer's own exception", failed != null)
            runCatching { muxer.stop() }
            muxer.release()
        }
    }

    @Test
    fun samplesAreWrittenInOrderFromCopies() = writeAndCheck(budget = null)

    /** Each sample over the memory budget: they still go, one at a time. */
    @Test
    fun samplesBiggerThanTheBudgetStillGo() = writeAndCheck(budget = 2L)

    private fun writeAndCheck(budget: Long?) {
        RandomAccessFile(out, "rw").use { file ->
            file.setLength(0)
            val muxer = MediaMuxer(file.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val track = muxer.addTrack(aac())
            muxer.start()
            val writer = if (budget == null) SampleWriter(muxer, slots = 2) else SampleWriter(muxer, slots = 2, budgetBytes = budget)
            val data = ByteBuffer.allocate(8)
            for (i in 0 until 50) {
                // The same buffer every time, changed at once: what is written has to be the copy.
                data.clear()
                repeat(8) { data.put(i.toByte()) }
                writer.writeSampleData(track, data, frame(i * 23_000L))
            }
            writer.close()
            writer.rethrow()
            muxer.stop()
            muxer.release()
        }
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(out.path)
            extractor.selectTrack(0)
            val buffer = ByteBuffer.allocate(16)
            var n = 0
            while (extractor.sampleTrackIndex >= 0) {
                val size = extractor.readSampleData(buffer, 0)
                assertEquals(4, size)
                assertEquals("sample $n", n.toByte(), buffer.get(0))
                // The MP4 keeps times in the sound's own clock (44.1 kHz), a few microseconds off per sample.
                assertEquals(n * 23_000.0, extractor.sampleTime.toDouble(), 1_000.0)
                extractor.advance()
                n++
            }
            assertEquals(50, n)
        } finally {
            extractor.release()
        }
    }
}
