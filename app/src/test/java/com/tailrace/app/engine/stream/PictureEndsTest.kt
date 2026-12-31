package com.tailrace.app.engine.stream

import com.tailrace.app.engine.stream.TransportTail.PACKET
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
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
        }.let { all -> ByteArrayOutputStream().also { out -> all.forEach(out::write) }.toByteArray() }
    }

    /** [unit] with [empty] zeros behind it; it says how long it is if it [says], as far as it can. */
    private fun with(unit: ByteArray, empty: Int, says: Boolean): ByteArray = (unit + ByteArray(empty)).also {
        val length = if (says && it.size - 6 <= 0xffff) it.size - 6 else 0
        it[4] = (length shr 8).toByte()
        it[5] = length.toByte()
    }

    private fun trimmed(b: ByteArray) = b.copyOf().also { assertEquals(it.size, PictureEnds().trim(it, it.size) { false }) }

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
            val pictures = PictureEnds()
            var held = ByteArray(0)
            var out = ByteArray(0)
            for (at in dirty.indices step step) {
                val end = minOf(at + step, dirty.size)
                held += dirty.copyOfRange(at, end)
                val ready = pictures.trim(held, held.size, { _: Int -> false }.takeIf { end == dirty.size })
                out += held.copyOf(ready)
                held = held.copyOfRange(ready, held.size)
            }
            assertArrayEquals(trimmed(dirty), out)
        }
    }

    private fun join(parts: List<ByteArray>): ByteArray {
        val dir = folder.newFolder()
        parts.forEachIndexed { i, b -> partFile(dir, 0, i).writeBytes(b) }
        val joined = JoinedTrack(File(dir, "done"), listOf(File(dir, "joined")))
        runBlocking { TrackJoiner(dir, 0, TrackLayout(StreamContainer.TRANSPORT_STREAM, false, listOf(parts.size)), joined) { null }.finish() }
        return joined.files.single().readBytes()
    }

    @Test
    fun aJoinedStreamHasNothingEmptyInIt() {
        val dirty = listOf("ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts").map { remade(HlsFixtures.bytes(it)) { _, unit -> with(unit, 1, true) } }
        assertArrayEquals(HlsFixtures.saved(dirty.map(::trimmed)), join(dirty))
        // They don't say how long they are: whether the last of a part is over is seen in the next part.
        val silent = listOf("ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts").map { remade(HlsFixtures.bytes(it)) { _, unit -> with(unit, 1, false) } }
        assertArrayEquals(HlsFixtures.saved(silent.map(::trimmed)), join(silent))
        // More than is read at once, all of it one picture.
        val big = remade(part) { i, unit -> with(if (i == 1) unit + ByteArray(700_000) { 0x55 } else unit, 1, true) }
        assertArrayEquals(HlsFixtures.saved(listOf(trimmed(big))), join(listOf(big)))
    }

    /** Where [b] can be cut in the middle of a picture, behind the first sound. */
    private fun cutsInPictures(b: ByteArray): List<Int> {
        val pictures = b.indices.step(PACKET).filter { TransportTail.pidOf(b, it) == picturePid && b.u(it + 3) and 0x10 != 0 }
        val head = TransportHead.of(b)!!
        return pictures.zipWithNext().filter { (_, next) -> b.u(next + 1) and 0x40 == 0 }.map { (at, _) -> at + PACKET }
            .filter { TransportHead.of(b.copyOf(it)).contentEquals(head) }
    }

    @Test
    fun aPictureCutInTwoByThePartsKeepsAZeroThere() {
        val cuts = cutsInPictures(part)
        assertTrue("cut somewhere", cuts.size > 10)
        for (cut in cuts) for (zeros in 1..2) {
            val b = part.copyOf().also { it.fill(0, cut - zeros, cut) }
            assertArrayEquals("cut at $cut", join(listOf(b)), join(listOf(b.copyOf(cut), b.copyOfRange(cut, b.size))))
        }
    }

    @Test
    fun aPictureCutInTwoByThePartsIsTrimmedWhereItEnds() {
        val dirty = remade(part) { i, unit -> with(unit, 1 + i % 3, false) }
        val whole = join(listOf(dirty))
        for (cut in cutsInPictures(dirty)) {
            val joined = join(listOf(dirty.copyOf(cut), dirty.copyOfRange(cut, dirty.size)))
            // Only where the last packet has nothing but empty bytes, and the one before it was in the other part, they stay.
            val next = (cut until dirty.size step PACKET).first { TransportTail.pidOf(dirty, it) == picturePid }
            if (payloadOf(dirty.copyOfRange(next, next + PACKET)).all { it.toInt() == 0 }) continue
            assertArrayEquals("cut at $cut", whole, joined)
        }
    }

    @Test
    fun aPartThatMayEndEmptyWaitsForTheOneBehindIt() {
        val clean = listOf("ts/seg0.ts", "ts/seg1.ts").map(HlsFixtures::bytes)
        assertFalse(PictureEnds.mayEndEmpty(clean[0]))
        joinedOneByOne(clean, waits = false)
        joinedOneByOne(clean.map { remade(it) { _, unit -> with(unit, 1, false) } }, waits = true)
    }

    private fun joinedOneByOne(parts: List<ByteArray>, waits: Boolean) {
        val dir = folder.newFolder()
        val joined = JoinedTrack(File(dir, "done"), listOf(File(dir, "joined")))
        val joiner = TrackJoiner(dir, 0, TrackLayout(StreamContainer.TRANSPORT_STREAM, false, listOf(2)), joined) { null }
        partFile(dir, 0, 0).writeBytes(parts[0])
        runBlocking { joiner.drain() }
        assertEquals(!waits, joiner.isJoined(0))
        assertEquals(waits, partFile(dir, 0, 0).exists())
        partFile(dir, 0, 1).writeBytes(parts[1])
        runBlocking { joiner.drain() }
        assertTrue(joiner.done)
        assertArrayEquals(HlsFixtures.saved(parts.map(::trimmed)), joined.files.single().readBytes())
    }

    @Test
    fun bigPicturesKeepTheirZeros() {
        val at = units(part).size - 6
        // Full of zeros that count, at the end of most packets: wherever it is cut while it is read, it has to stay whole.
        fun zeros(bytes: Int) = ByteArray(bytes) { if (it % 5 == 1) 0x55 else 0 }
        // The first ones make the joiner read more at once than its longest picture; the last is longer than that itself.
        for (sizes in listOf(listOf(2_500_000, 3_900_000, 3_900_000, 3_900_000, 3_900_000), listOf(13_000_000, 400_000))) {
            val clean = { i: Int, unit: ByteArray -> with(if (i - at in sizes.indices) unit + zeros(sizes[i - at]) + 0x55 else unit, 0, false) }
            val b = remade(part, clean)
            assertArrayEquals(HlsFixtures.saved(listOf(b)), join(listOf(b)))
            val now = join(listOf(remade(part) { i, unit -> with(clean(i, unit), 1, false) }))
            val wanted = pictureHash(b)
            assertEquals(wanted, pictureHash(now).take(wanted.size))
        }
    }

    /** The size and a sum of every picture in [b], quicker than [units] for big ones. */
    private fun pictureHash(b: ByteArray): List<Pair<Int, Int>> {
        val sums = ArrayList<Pair<Int, Int>>()
        for (at in b.indices step PACKET) {
            if (TransportTail.pidOf(b, at) != picturePid || b.u(at + 3) and 0x10 == 0) continue
            if (b.u(at + 1) and 0x40 != 0) sums += 0 to 0
            var (size, sum) = sums.last()
            for (i in at + 4 + (if (b.u(at + 3) and 0x20 != 0) 1 + b.u(at + 4) else 0) until at + PACKET) {
                sum = sum * 31 + b[i]
                size++
            }
            sums[sums.lastIndex] = size to sum
        }
        return sums
    }

    @Test
    fun brokenPacketsAreNotReadPastTheirEnd() {
        val dirty = remade(part) { _, unit -> with(unit, 3, true) }.copyOf(PACKET * 40)
        for (at in dirty.indices) for (value in listOf(0, 1, 0xff)) dirty.copyOf().let {
            it[at] = value.toByte()
            PictureEnds().trim(it, it.size) { false }
            PictureEnds().run {
                trim(it, it.size) { true }
                trim(it, it.size)
            }
            PictureEnds.startsWithPicture(it, picturePid)
        }
    }
}
