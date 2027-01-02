package com.tailrace.app.engine.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class PictureStartTest {
    private class Memory(var bytes: ByteArray) : PlacedBytes {
        override val size get() = bytes.size.toLong()
        override fun read(at: Long, count: Int): ByteArray =
            if (at < 0 || at + count > bytes.size) throw IOException("outside") else bytes.copyOfRange(at.toInt(), at.toInt() + count)

        override fun write(at: Long, bytes: ByteArray) {
            if (at + bytes.size > this.bytes.size) this.bytes = this.bytes.copyOf(at.toInt() + bytes.size)
            bytes.copyInto(this.bytes, at.toInt())
        }
    }

    private fun n(vararg values: Int) = ByteArray(values.size * 4) { (values[it / 4] shr (24 - it % 4 * 8)).toByte() }
    private fun box(name: String, vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply { parts.forEach(::write) }.toByteArray()
        return n(body.size + 8) + name.toByteArray() + body
    }

    private fun track(kind: String, perSecond: Int, edits: IntArray?, waits: IntArray?, lasts: Int = 40_213) = box(
        "trak",
        box("tkhd", n(0, 0, 0, 1, 0, lasts), ByteArray(60) { 7 }),
        edits?.let { e -> box("edts", box("elst", n(0, e.size / 2), *e.toList().chunked(2).map { n(it[0], it[1], 1 shl 16) }.toTypedArray())) } ?: ByteArray(0),
        box(
            "mdia",
            box("mdhd", n(0, 0, 0, perSecond, 0, 0)),
            box("hdlr", n(0, 0), kind.toByteArray(), ByteArray(13)),
            box("minf", box("stbl", box("stts", n(0, 1, 100, 3600)), waits?.let { w -> box("ctts", n(0, w.size / 2), n(*w)) } ?: ByteArray(0), box("stco", n(0, 1, 32)))),
        ),
    )

    private val sound = track("soun", 48_000, null, null)
    private val soundAfter = track("soun", 48_000, null, null, 361_917)
    private val media = box("mdat", ByteArray(40) { it.toByte() })
    private fun movie(vararg tracks: ByteArray, clock: Int = 10_000, lasts: Int = 40_213) =
        box("moov", box("mvhd", n(0, 0, 0, clock, lasts), ByteArray(80)), box("meta", ByteArray(20) { 9 }), *tracks)

    /** As it is made of [movie]: by the clock of the pictures. */
    private fun movieAfter(vararg tracks: ByteArray) = movie(*tracks, clock = 90_000, lasts = 361_917)
    private fun pictures(vararg edits: Int, waits: IntArray = intArrayOf(1, 10_800, 1, 18_000, 98, 7_200), lasts: Int = 40_213) =
        track("vide", 90_000, edits, waits, lasts)

    private fun picturesAfter(vararg edits: Int, waits: IntArray = intArrayOf(1, 10_800, 1, 18_000, 98, 7_200)) = pictures(*edits, waits = waits, lasts = 361_917)
    private fun fixed(file: ByteArray) = Memory(file).also { m -> PictureStart.plan(m)!!.write(m) }.bytes

    private val start = box("ftyp", ByteArray(16))

    /** The first picture waits 120 ms and shows 21.3 ms after the sound. */
    @Test
    fun aShorterEditBecomesAPauseAndOneFromTheFirstPicture() {
        val file = start + media + movie(pictures(40_213, 8_880), sound)
        assertArrayEquals(start + media + movieAfter(picturesAfter(1_920, -1, 359_997, 10_800), soundAfter), fixed(file))
    }

    @Test
    fun aPauseThatIsThereGetsLonger() {
        val file = start + media + movie(sound, pictures(511, -1, 41_200, 0))
        assertArrayEquals(start + media + movieAfter(soundAfter, picturesAfter(4_599 + 10_800, -1, 370_800 - 10_800, 10_800)), fixed(file))
    }

    @Test
    fun aMovieInFrontTakesTheRoomFromTheEmptyBoxBehindIt() {
        val before = movie(pictures(40_213, 8_880), sound)
        val after = movieAfter(picturesAfter(1_920, -1, 359_997, 10_800), soundAfter)
        assertEquals(12, after.size - before.size)
        // The media stays where the tables say it is.
        assertArrayEquals(start + after + box("free", ByteArray(88)) + media, fixed(start + before + box("free", ByteArray(100)) + media).also { b ->
            // What is left in an empty box is of no interest.
            b.fill(0, start.size + after.size + 8, start.size + after.size + 96)
        })
        assertArrayEquals(start + after + media, fixed(start + before + box("free", ByteArray(4)) + media))
        for (room in listOf(ByteArray(0), box("free"), box("free", ByteArray(6)))) assertNull(PictureStart.plan(Memory(start + before + room + media)))
    }

    @Test
    fun aPictureShownFirstButStoredLaterCounts() {
        val waits = intArrayOf(1, 14_400, 1, 3_600, 98, 10_800)
        assertArrayEquals(
            start + media + movieAfter(picturesAfter(1_800, -1, 360_000, 7_200, waits = waits)),
            fixed(start + media + movie(pictures(40_200, 5_400, waits = waits))),
        )
    }

    /** Seven hours don't fit by the clock of the pictures. */
    @Test
    fun aVeryLongMovieKeepsItsClock() {
        val long = 7 * 3600 * 10_000
        val file = start + media + movie(pictures(long + 213, 8_880, lasts = long), sound, lasts = long)
        assertArrayEquals(start + media + movie(pictures(213, -1, long, 10_800, lasts = long), sound, lasts = long), fixed(file))
    }

    @Test
    fun whatIsRightOrUnknownStaysAsItIs() {
        for (file in listOf(
            movie(pictures(40_000, 10_800), sound),
            movie(pictures(213, -1, 40_000, 10_800), sound),
            // Left out on purpose, or nothing waits, or no edit at all.
            movie(pictures(40_000, 14_400), sound),
            movie(track("vide", 90_000, intArrayOf(213, -1, 40_000, 0), null), sound),
            movie(track("vide", 90_000, null, intArrayOf(100, 7_200)), sound),
            movie(pictures(100, 0, 100, -1), sound),
            movie(pictures(1, 0, 1, 0, 1, 0), sound),
            movie(sound),
            ByteArray(0),
        )) assertNull(PictureStart.plan(Memory(start + media + file)))
    }
}
