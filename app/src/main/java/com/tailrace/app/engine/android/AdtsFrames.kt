package com.tailrace.app.engine.android

import android.media.MediaCodec
import java.nio.ByteBuffer

internal fun isAdts(buffer: ByteBuffer, size: Int): Boolean = size >= ADTS_MIN_HEADER && isAdtsHeader(buffer, 0)

/**
 * [isAdts], and sure of it: one frame of bare AAC in some ten thousand begins like a header too, and
 * must not be cut up. In a wrapper, a header's length leads to the next one or to the very end.
 */
internal fun isSurelyAdts(buffer: ByteBuffer, size: Int): Boolean {
    if (!isAdts(buffer, size)) return false
    var end = 0
    var frames = 0
    forEachAdtsFrame(buffer, size, sampleRate = 1) { offset, length, _, _ ->
        end = offset + length
        frames++
    }
    return frames > 1 || frames == 1 && end == size
}

/** 12 bits of ones, then layer 00: the start of an ADTS frame. */
private fun isAdtsHeader(buffer: ByteBuffer, offset: Int): Boolean =
    buffer.get(offset).toInt() and 0xFF == 0xFF && buffer.get(offset + 1).toInt() and 0xF6 == 0xF0

/**
 * Each AAC frame in [buffer]: where it is without its header, its length, when it starts
 * after the first one and how long it lasts. Returns the time they cover together.
 */
internal inline fun forEachAdtsFrame(buffer: ByteBuffer, size: Int, sampleRate: Int, onFrame: (offset: Int, length: Int, elapsedUs: Long, frameUs: Long) -> Unit): Long {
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

/**
 * A transport stream's AAC arrives as the payload of whole packets: several frames in a row,
 * each behind an ADTS header. MP4 wants one bare frame per sample, so each frame is written on
 * its own, without its header, a frame's length (1024 samples) after the one before. Left as it
 * came, ffmpeg still plays it, but other players don't have to. The length comes from each
 * frame's own sample rate: an ad stitched into a show can have another one than the show.
 * A frame that starts more than half a frame before the end of the last one written (pieces
 * whose sound overlaps) is left out.
 */
internal fun writeAdtsFrames(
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

private const val ADTS_MIN_HEADER = 7
private const val ADTS_CRC_HEADER = 9
private const val AAC_FRAME_SAMPLES = 1024L
private const val MICROS = 1_000_000L

/** ADTS sampling frequency index to the rate in Hz. */
private val ADTS_RATES = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
