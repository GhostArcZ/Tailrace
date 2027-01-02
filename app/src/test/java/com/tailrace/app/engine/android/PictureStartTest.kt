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

    private val free = "free".toByteArray()
    private fun edits(vararg e: Int) = box("edts", box("elst", n(0, e.size / 2), *e.toList().chunked(2).map { n(it[0], it[1], 1 shl 16) }.toTypedArray()))

    /** What is left of edits that count no more. */
    private fun ByteArray.freed() = also { free.copyInto(it, 4) }

    private fun track(kind: String, perSecond: Int, edits: ByteArray, waits: ByteArray, lasts: Int) = box(
        "trak",
        box("tkhd", n(0, 0, 0, 1, 0, lasts), ByteArray(60) { 7 }),
        edits,
        box(
            "mdia",
            box("mdhd", n(0, 0, 0, perSecond, 0, 0)),
            box("hdlr", n(0, 0), kind.toByteArray(), ByteArray(13)),
            box("minf", box("stbl", waits, box("stts", n(0, 1, 100, 3600)), box("stsz", n(0, 500, 100)), box("stco", n(0, 1, 32)))),
        ),
    )

    private val none = ByteArray(0)
    private fun waits(vararg w: Int) = box("ctts", n(0, w.size / 2), n(*w))
    private fun pictures(edits: ByteArray, waits: ByteArray = waits(1, 10_800, 1, 18_000, 98, 7_200), lasts: Int = 40_213) = track("vide", 90_000, edits, waits, lasts)
    private fun sound(edits: ByteArray = none, lasts: Int = 40_000) = track("soun", 48_000, edits, none, lasts)
    private val media = box("mdat", ByteArray(40) { it.toByte() })
    private fun movie(vararg tracks: ByteArray, clock: Int = 10_000, lasts: Int = 40_213) =
        box("moov", box("mvhd", n(0, 0, 0, clock, lasts), ByteArray(80)), box("meta", ByteArray(20) { 9 }), *tracks)

    private fun fixed(file: ByteArray) = Memory(file).also { m -> PictureStart.plan(m)!!.write(m) }.bytes
    private val start = box("ftyp", ByteArray(16))

    /** The first picture waits 120 ms and shows 20 ms after the sound: the sound starts at 100 ms. */
    private val waiting = movie(pictures(edits(40_200, 9_000)), sound())
    private val soundWaits = movie(
        pictures(edits(40_200, 9_000).freed(), lasts = 197_760),
        sound(edits(4_800, -1, 192_000, 0), lasts = 196_800),
        clock = 48_000, lasts = 197_760,
    )

    @Test
    fun theSoundStartsLaterWhenPicturesWaitLonger() = assertArrayEquals(start + media + soundWaits, fixed(start + media + waiting))

    /** They start together: the sound waits as long as the first picture, 120 ms. */
    @Test
    fun theSoundWaitsForPicturesThatStartWithIt() = assertArrayEquals(
        start + media + movie(
            pictures(edits(40_000, 10_800).freed(), lasts = 197_760), sound(edits(5_760, -1, 192_000, 0), lasts = 197_760), clock = 48_000, lasts = 197_760,
        ),
        fixed(start + media + movie(pictures(edits(40_000, 10_800)), sound())),
    )

    /** The sound starts 150 ms after the pictures; what was said of that is said anew by its own clock. */
    @Test
    fun soundThatStartsLaterStaysThatMuchLater() {
        val before = { edits(1_500, -1, 40_000, 0) }
        fun after(pause: Int) = edits(pause, -1, 192_000, 0) + before().freed()
        assertArrayEquals(
            start + media + movie(pictures(edits(40_000, 10_800).freed(), lasts = 197_760), sound(after(12_960), lasts = 204_960), clock = 48_000, lasts = 204_960),
            fixed(start + media + movie(pictures(edits(40_000, 10_800)), sound(before(), lasts = 41_500))),
        )
        // Nor does it matter whether the pictures wait.
        assertArrayEquals(
            start + media + movie(pictures(none, none, lasts = 192_000), sound(after(7_200), lasts = 199_200), clock = 48_000, lasts = 199_200),
            fixed(start + media + movie(pictures(none, none, lasts = 40_000), sound(before(), lasts = 41_500))),
        )
    }

    @Test
    fun aLaterStartIsAddedToTheTimesOfThePictures() {
        val edits = { edits(3_000, -1, 40_000, 9_000) }
        // 300 ms of pause and 20 ms in the edit: 320 ms, of which they wait 120.
        assertArrayEquals(
            start + media + movie(sound(), pictures(edits().freed(), waits(1, 28_800, 1, 36_000, 98, 25_200), lasts = 43_000), lasts = 43_000),
            fixed(start + media + movie(sound(), pictures(edits()))),
        )
    }

    @Test
    fun aLongTableOfWaitsIsChangedToItsEnd() {
        val long = { later: Int -> waits(*IntArray(200_000) { if (it % 2 == 0) 1 else 10_800 + it + later }) }
        assertArrayEquals(
            start + media + movie(pictures(edits(1_200, -1, 40_000, 0).freed(), long(10_800), lasts = 41_200), sound(), lasts = 41_200),
            fixed(start + media + movie(pictures(edits(1_200, -1, 40_000, 0), long(0)), sound())),
        )
    }

    @Test
    fun picturesThatDontWaitGetATimeToo() {
        val edits = { edits(2_000, -1, 40_000, 0) }
        assertArrayEquals(
            start + media + movie(pictures(edits().freed(), waits(100, 18_000), lasts = 42_000), sound(), lasts = 42_000),
            fixed(start + media + movie(pictures(edits(), none), sound())),
        )
    }

    @Test
    fun aMovieInFrontTakesTheRoomFromTheEmptyBoxBehindIt() {
        val grows = soundWaits.size - waiting.size
        assertEquals(48, grows)
        // The media stays where the tables say it is; what is left in an empty box is of no interest.
        val made = fixed(start + waiting + box("free", ByteArray(100)) + media)
        made.fill(0, start.size + soundWaits.size + 8, start.size + soundWaits.size + 60)
        assertArrayEquals(start + soundWaits + box("free", ByteArray(100 - grows)) + media, made)
        assertArrayEquals(start + soundWaits + media, fixed(start + waiting + box("free", ByteArray(grows - 8)) + media))
        for (room in listOf(none, box("free"), box("free", ByteArray(grows - 4)))) assertNull(PictureStart.plan(Memory(start + waiting + room + media)))
    }

    @Test
    fun aPictureShownFirstButStoredLaterCounts() {
        // The second one shows first, at 80 ms, and 180 ms after the sound.
        assertArrayEquals(
            start + media + movie(pictures(edits(1_500, -1, 40_000, 4_500).freed(), waits(1, 23_400, 1, 12_600, 98, 19_800), lasts = 41_500), sound(), lasts = 41_500),
            fixed(start + media + movie(pictures(edits(1_500, -1, 40_000, 4_500), waits(1, 14_400, 1, 3_600, 98, 10_800)), sound())),
        )
    }

    /** Very long: thirteen hours don't fit by the clock of the sound. */
    @Test
    fun whatIsRightOrUnknownStaysAsItIs() {
        val long = 13 * 3600 * 10_000
        for ((what, file) in mapOf(
            "nothing waits" to movie(pictures(edits(40_000, 0), none), sound()),
            "left out on purpose" to movie(pictures(edits(40_000, 14_400)), sound()),
            "no edit" to movie(pictures(none), sound()),
            "a pause behind" to movie(pictures(edits(100, 0, 100, -1)), sound()),
            "three" to movie(pictures(edits(1, 0, 1, 0, 1, 0)), sound()),
            "sound left out on purpose" to movie(pictures(edits(40_200, 9_000)), sound(edits(40_000, 1_024))),
            "only sound" to movie(sound()),
            "only pictures" to movie(pictures(edits(40_200, 9_000))),
            "very long" to movie(pictures(edits(long, 9_000), lasts = long), sound(lasts = long), lasts = long),
            "already done" to soundWaits,
            "nothing" to none,
        )) assertNull(what, PictureStart.plan(Memory(start + media + file)))
    }
}
