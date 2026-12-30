package com.tailrace.app.engine.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PacketNumbersTest {
    @get:Rule val folder = TemporaryFolder()

    private val whole = listOf("ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts").map(HlsFixtures::bytes)
    private val restarted = whole.map(HlsFixtures::restarted)

    private fun joined(parts: List<ByteArray>, numbers: PacketNumbers = PacketNumbers()) =
        parts.map { it.copyOf().also { b -> numbers.carryOn(b, b.size) } }.reduce(ByteArray::plus)

    /** The packets with a payload whose number doesn't follow the one before of the same stream. */
    private fun jumps(b: ByteArray): Int {
        val last = HashMap<Int, Int>()
        return (b.indices step 188).count { at ->
            val pid = (b[at + 1].toInt() and 0x1f shl 8) or (b[at + 2].toInt() and 0xff)
            if (b[at + 3].toInt() and 0x10 == 0) return@count false
            val number = b[at + 3].toInt() and 0xf
            val before = last.put(pid, number)
            before != null && before + 1 and 0xf != number
        }
    }

    /** A packet of the stream [pid]; [unit]: one of that length starts in it (0: it doesn't say). */
    private fun packet(pid: Int, number: Int, unit: Int? = null, payload: Boolean = true) = ByteArray(188).also {
        it[0] = 0x47
        it[1] = ((if (unit != null) 0x40 else 0) or (pid shr 8)).toByte()
        it[2] = pid.toByte()
        it[3] = ((if (payload) 0x10 else 0x20) or number).toByte()
        if (unit != null) byteArrayOf(0, 0, 1, 0xc0.toByte(), (unit shr 8).toByte(), unit.toByte()).copyInto(it, 4)
    }

    private fun numbersOf(vararg packets: ByteArray): List<Int> = joined(packets.toList()).let { b -> (b.indices step 188).map { b[it + 3].toInt() and 0xf } }

    @Test
    fun partsThatEachStartAgainAreNumberedAsOne() {
        assertEquals("one that was made in one go", 0, jumps(whole.reduce(ByteArray::plus)))
        assert(jumps(restarted.reduce(ByteArray::plus)) > 0)
        val b = joined(restarted)
        assertEquals(0, jumps(b))
        // Nothing but the numbers is changed.
        val plain = restarted.reduce(ByteArray::plus)
        assertEquals(emptyList<Int>(), b.indices.filter { b[it] != plain[it] && (it % 188 != 3 || (b[it].toInt() xor plain[it].toInt()) and 0xf0 != 0) })
    }

    @Test
    fun aStreamMadeInOneGoIsLeftAsItIs() = assertArrayEquals(whole.reduce(ByteArray::plus), joined(whole))

    @Test
    fun itGoesOnFromWhatWasWrittenDown() {
        val numbers = PacketNumbers()
        val start = joined(restarted.take(1), numbers)
        val rest = joined(restarted.drop(1), PacketNumbers.of(numbers.toString().split(' ')))
        assertArrayEquals(joined(restarted), start + rest)
    }

    @Test
    fun itGoesOnFromAFileWhoseNumbersWereNotWrittenDown() {
        // Its parts were joined as they came: what counts is the number it really ends with.
        val file = folder.newFile().also { it.writeBytes(restarted.take(2).reduce(ByteArray::plus)) }
        val rest = joined(restarted.drop(2), PacketNumbers().apply { follow(file) })
        assertArrayEquals(HlsFixtures.numberedAfter(file.readBytes(), restarted[2]), rest)
        assertEquals("only where its own parts meet", jumps(file.readBytes()), jumps(file.readBytes() + rest))
    }

    @Test
    fun packetsLostInsideAPartStayMissing() {
        // The end of a picture is gone and the next one starts: it can't be told by the picture, but parts only start again at their start.
        val part = packet(256, 5, 0) + packet(256, 6) + packet(256, 9, 0) + packet(256, 10)
        assertEquals(listOf(5, 6, 9, 10), numbersOf(part))
        assertEquals("the next part goes on", listOf(5, 6, 9, 10, 11, 12), numbersOf(part, packet(256, 0, 0) + packet(256, 1)))
    }

    @Test
    fun packetsThatAreMissingStayMissing() {
        // 400 bytes of sound take three packets; the third never came.
        assertEquals("cut short", listOf(5, 6, 0), numbersOf(packet(256, 5, 400), packet(256, 6), packet(256, 0, 400)))
        assertEquals("all there", listOf(5, 6, 7, 8), numbersOf(packet(256, 5, 400), packet(256, 6), packet(256, 7), packet(256, 0, 400)))
        // The end of something whose start is elsewhere.
        assertEquals("starts in the middle", listOf(5, 8, 9), numbersOf(packet(256, 5, 0), packet(256, 8), packet(256, 9)))
        // A picture needn't say how long it is.
        assertEquals("a picture", listOf(5, 6, 7), numbersOf(packet(256, 5, 0), packet(256, 6), packet(256, 0, 0)))
    }

    @Test
    fun aPacketSentTwiceIsTakenOnce() {
        val twice = whole.map { part -> part.indices.step(188).map { part.copyOfRange(it, it + 188) }.flatMap { listOf(it, it) }.reduce(ByteArray::plus) }
        val b = joined(twice)
        val kept = b.indices.step(188).filter { TransportTail.pidOf(b, it) in 0x100..0x101 }.map { b.copyOfRange(it, it + 188) }.reduce(ByteArray::plus)
        val once = joined(whole)
        val expected = once.indices.step(188).filter { TransportTail.pidOf(once, it) in 0x100..0x101 }.map { once.copyOfRange(it, it + 188) }.reduce(ByteArray::plus)
        assertArrayEquals(expected, kept)
        assertEquals(0, jumps(kept))
        // The same number, but something else: a part whose numbers happen to start where the last one's ended.
        assertEquals(listOf(5, 6), numbersOf(packet(256, 5, 0), packet(256, 5, 0).also { it[20] = 1 }))
    }

    @Test
    fun eachStreamHasItsOwnNumbers() =
        assertEquals(listOf(5, 9, 6, 10), numbersOf(packet(256, 5, 0), packet(257, 9, 0), packet(256, 0, 0), packet(257, 0, 0)))

    @Test
    fun aPacketWithoutPayloadRepeatsTheLastNumber() =
        assertEquals(listOf(5, 6, 6, 7), numbersOf(packet(256, 5, 0), packet(256, 0, 0), packet(256, 0, payload = false), packet(256, 1)))

    @Test
    fun aRecordThatIsSomethingElseIsRefused() {
        assertThrows(RuntimeException::class.java) { PacketNumbers.of(listOf("256:1")) }
        assertThrows(RuntimeException::class.java) { PacketNumbers.of(listOf("a:b:c:d")) }
    }

    @Test
    fun brokenPacketsAreNotReadPastTheirEnd() {
        for (at in 0 until 188 * 4) joined(listOf(whole[0].copyOf().also { it[at] = -1 }))
    }
}
