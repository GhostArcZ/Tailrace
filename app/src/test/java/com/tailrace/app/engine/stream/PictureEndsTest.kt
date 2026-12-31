package com.tailrace.app.engine.stream

import com.tailrace.app.engine.stream.TransportTail.PACKET
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PictureEndsTest {
    @get:Rule val folder = TemporaryFolder()

    private val part = HlsFixtures.bytes("ts/seg0.ts")
    private val picturePid = 256

    private fun ByteArray.u(i: Int) = this[i].toInt() and 0xff
    private fun packets(b: ByteArray) = b.indices.step(PACKET).map { b.copyOfRange(it, it + PACKET) }
    private fun payloadOf(p: ByteArray) = p.copyOfRange(4 + if (p.u(3) and 0x20 != 0) 1 + p.u(4) else 0, PACKET)
    private fun starts(p: ByteArray) = p.u(1) and 0x40 != 0

    /** What is in the packets of the picture stream, from one start to the next. */
    private fun units(b: ByteArray): List<ByteArray> {
        val units = ArrayList<ByteArray>()
        for (p in packets(b)) {
            if (TransportTail.pidOf(p, 0) != picturePid) continue
            if (starts(p)) units += payloadOf(p) else units[units.lastIndex] += payloadOf(p)
        }
        return units
    }

    private fun lengthOf(unit: ByteArray) = unit.u(4) shl 8 or unit.u(5)

    /** [b] with every picture replaced by what [change] makes of it, in packets of its own. */
    private fun remade(b: ByteArray, change: (Int, ByteArray) -> ByteArray): ByteArray {
        val units = units(b)
        var number = 0
        var i = 0
        return packets(b).flatMap { p ->
            if (TransportTail.pidOf(p, 0) != picturePid) return@flatMap listOf(p)
            if (!starts(p)) return@flatMap emptyList()
            val unit = change(i, units[i])
            i++
            unit.indices.step(PACKET - 4).map { from ->
                val payload = unit.copyOfRange(from, minOf(from + PACKET - 4, unit.size))
                val filling = PACKET - 4 - payload.size
                val extra = when (filling) {
                    0 -> ByteArray(0)
                    1 -> byteArrayOf(0)
                    else -> byteArrayOf((filling - 1).toByte(), 0) + ByteArray(filling - 2) { -1 }
                }
                byteArrayOf(0x47, ((if (from == 0) 0x40 else 0) or (picturePid shr 8)).toByte(), picturePid.toByte(), ((if (filling > 0) 0x30 else 0x10) or (number++ and 0xf)).toByte()) + extra + payload
            }
        }.reduce(ByteArray::plus)
    }

    /** [unit] with [empty] zeros behind it; it says how long it is if it [says], as far as it can. */
    private fun with(unit: ByteArray, empty: Int, says: Boolean): ByteArray = (unit + ByteArray(empty)).also {
        val length = if (says && it.size - 6 <= 0xffff) it.size - 6 else 0
        it[4] = (length shr 8).toByte()
        it[5] = length.toByte()
    }

    private fun trimmed(b: ByteArray) = b.copyOf().also { assertEquals(it.size, PictureEnds.trim(it, it.size, isEnd = true)) }

    @Test
    fun whatIsEmptyBehindAPictureIsGone() {
        for (says in listOf(true, false)) {
            // Up to a whole packet of it, so that it begins anywhere in one.
            val dirty = remade(part) { i, unit -> with(unit, i * 5 % (PACKET - 4), says) }
            val clean = remade(part) { _, unit -> with(unit, 0, says) }
            val b = trimmed(dirty)
            assertEquals("no packet more or less", dirty.size, b.size)
            for ((i, pair) in units(clean).zip(units(b)).withIndex()) assertArrayEquals("picture $i, says: $says", pair.first, pair.second)
            assertEquals(units(clean).size, units(b).size)
            // The packets of everything else, and the numbers of all of them, are as they were.
            for ((was, now) in packets(dirty).zip(packets(b))) {
                assertArrayEquals(was.copyOf(3), now.copyOf(3))
                assertEquals(was.u(3) and 0xf, now.u(3) and 0xf)
                if (TransportTail.pidOf(was, 0) != picturePid) assertArrayEquals(was, now)
            }
        }
    }

    @Test
    fun aPictureThatFillsItsPacketsToTheLastByteIsTrimmedToo() {
        // The last packet would hold nothing but the empty byte, or only that and a few more.
        for (left in 0..3) {
            val clean = { unit: ByteArray -> with(unit + ByteArray((PACKET - 4 + left - unit.size % (PACKET - 4)) % (PACKET - 4)) { 0x55 }, 0, true) }
            val b = trimmed(remade(part) { _, unit -> with(clean(unit), 1, true) })
            for ((unit, now) in units(part).zip(units(b))) assertArrayEquals(clean(unit), now)
        }
    }

    @Test
    fun aStreamWithNothingEmptyIsLeftAsItIs() {
        for (path in listOf("ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts", "sound/ad.ts", "sound/show.ts")) {
            HlsFixtures.bytes(path).let { assertArrayEquals(path, it, trimmed(it)) }
        }
    }

    @Test
    fun aZeroInTheMiddleOfAPictureStays() {
        // Cut in two where its data has a zero: the second half doesn't begin with a unit of its own.
        val unit = units(part).first { u -> (40 until u.size - 1).any { u[it].toInt() == 0 && u[it + 1].toInt() != 0 && u[it - 1].toInt() != 0 } }
        val cut = (40 until unit.size - 1).first { unit[it].toInt() == 0 && unit[it + 1].toInt() != 0 && unit[it - 1].toInt() != 0 } + 1
        val header = byteArrayOf(0, 0, 1, 0xe0.toByte(), 0, 0, 0x80.toByte(), 0, 0)
        val b = remade(part) { i, u -> if (i == 0) unit.copyOf(cut) else if (i == 1) header + unit.copyOfRange(cut, unit.size) else u }
        assertArrayEquals(b, trimmed(b))
    }

    @Test
    fun itIsTheSameHoweverMuchIsReadAtOnce() {
        val dirty = remade(part) { i, unit -> with(unit, 1 + i % 2, false) }
        for (step in listOf(PACKET, PACKET * 7, PACKET * 100)) {
            var held = ByteArray(0)
            var out = ByteArray(0)
            for (at in dirty.indices step step) {
                val end = minOf(at + step, dirty.size)
                held += dirty.copyOfRange(at, end)
                val ready = PictureEnds.trim(held, held.size, isEnd = end == dirty.size)
                out += held.copyOf(ready)
                held = held.copyOfRange(ready, held.size)
            }
            assertArrayEquals(trimmed(dirty), out)
        }
    }

    @Test
    fun aJoinedStreamHasNothingEmptyInIt() {
        val dirty = listOf("ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts").map { remade(HlsFixtures.bytes(it)) { _, unit -> with(unit, 1, true) } }
        val clean = dirty.map(::trimmed)
        fun join(parts: List<ByteArray>): ByteArray {
            val dir = folder.newFolder()
            parts.forEachIndexed { i, b -> partFile(dir, 0, i).writeBytes(b) }
            val joined = JoinedTrack(File(dir, "done"), listOf(File(dir, "joined")))
            runBlocking { TrackJoiner(dir, 0, TrackLayout(StreamContainer.TRANSPORT_STREAM, false, listOf(parts.size)), joined) { null }.finish() }
            return joined.files.single().readBytes()
        }
        assertArrayEquals(HlsFixtures.saved(clean), join(dirty))
        // More than is read at once, all of it one picture.
        val big = remade(part) { i, unit -> with(if (i == 1) unit + ByteArray(700_000) { 0x55 } else unit, 1, true) }
        assertArrayEquals(HlsFixtures.saved(listOf(trimmed(big))), join(listOf(big)))
    }

    @Test
    fun brokenPacketsAreNotReadPastTheirEnd() {
        val dirty = remade(part) { _, unit -> with(unit, 3, true) }.copyOf(PACKET * 40)
        for (at in dirty.indices) for (value in listOf(0, 1, 0xff)) dirty.copyOf().let {
            it[at] = value.toByte()
            PictureEnds.trim(it, it.size, isEnd = true)
        }
    }
}
