package com.tailrace.app.engine.segment

import com.tailrace.app.data.db.SegmentEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilePartsTest {
    private var now = 0L

    private fun partsOf(vararg sizes: Long): FileParts {
        var start = 0L
        return FileParts(
            sizes.mapIndexed { i, size -> SegmentEntity(1, i, start, start + size - 1).also { start += size } },
            clock = { now },
        )
    }

    private fun seconds(n: Double) {
        now += (n * 1e9).toLong()
    }

    private fun FileParts.start(part: FilePart) {
        begin(part, resumable = true)
        receiving(part, wholeFile = false)
    }

    private fun FileParts.get(part: FilePart, bytes: Long) {
        var left = bytes
        while (left > 0) {
            val n = claim(part, minOf(left, 64 * 1024).toInt())
            wrote(part, n)
            left -= 64 * 1024
        }
    }

    /** Every byte of the file is in exactly one range. */
    private fun FileParts.assertCovers(total: Long) {
        var at = 0L
        progress().forEach {
            assertEquals(at, it.start)
            assertTrue(it.length > 0)
            at = it.endInclusive + 1
        }
        assertEquals(total, at)
    }

    @Test
    fun `ranges nobody has begun come first, in order`() {
        val parts = partsOf(10 * MB, 10 * MB)
        assertEquals(0L, parts.next(split = true, speed = 0)!!.start)
        assertEquals(10 * MB, parts.next(split = true, speed = 0)!!.start)
        assertNull("nothing is received yet, so there is nothing to split", parts.next(split = true, speed = 0))
    }

    @Test
    fun `the slowest range is shared so that both are done together`() {
        val parts = partsOf(10 * MB, 10 * MB)
        val fast = parts.next(true, 0)!!.also { parts.start(it) }
        val slow = parts.next(true, 0)!!.also { parts.start(it) }
        seconds(2.0)
        parts.get(fast, 10 * MB)
        parts.get(slow, 1 * MB)
        val speed = parts.ended(fast)
        parts.finish(fast)
        assertEquals(5 * MB, speed)

        val piece = parts.next(true, speed)!!
        // 9 MB left at 0.5 and 5 MB/s: the slow one keeps an eleventh.
        assertEquals(9.0 / 11, (slow.endInclusive + 1 - slow.start - MB) / MB.toDouble(), 0.01)
        assertEquals(slow.endInclusive + 1, piece.start)
        assertEquals(20 * MB - 1, piece.endInclusive)
        parts.assertCovers(20 * MB)
    }

    @Test
    fun `a range that brought nothing is given away whole, but never the first`() {
        val parts = partsOf(10 * MB, 10 * MB)
        val first = parts.next(true, 0)!!.also { parts.start(it) }
        val second = parts.next(true, 0)!!.also { parts.start(it) }
        seconds(6.0)

        val piece = parts.next(true, 0)!!
        assertEquals(second.start, piece.start)
        assertTrue(parts.isWhole(second))
        parts.assertCovers(20 * MB)
        assertNull("it would end before the file begins, which means: of unknown length", parts.next(true, 0))
        assertEquals(10 * MB - 1, first.endInclusive)
    }

    @Test
    fun `starting over asks for nothing that was given away`() {
        val saved = listOf(SegmentEntity(1, 0, 0, MB - 1, MB), SegmentEntity(1, 1, MB, MB - 1, 0), SegmentEntity(1, 2, MB, 2 * MB - 1, 5))
        val parts = FileParts(saved, clock = { now })
        parts.startOver()
        assertEquals(0L, parts.next(true, 0)!!.start)
        assertEquals(2 * MB - 1, parts.next(true, 0)!!.endInclusive)
        assertNull(parts.next(true, 0))
    }

    @Test
    fun `a range that is nearly done is left alone`() {
        val parts = partsOf(10 * MB, 10 * MB)
        val a = parts.next(true, 0)!!.also { parts.start(it) }
        val b = parts.next(true, 0)!!.also { parts.start(it) }
        seconds(2.0)
        parts.get(a, 10 * MB)
        parts.get(b, 7 * MB)
        parts.finish(a)
        assertNull("1 s to go", parts.next(true, 5 * MB))
    }

    @Test
    fun `nothing is split when it isn't wanted, too early, or once the whole file came`() {
        val parts = partsOf(10 * MB)
        val a = parts.next(true, 0)!!.also { parts.start(it) }
        seconds(0.5)
        parts.get(a, 64 * 1024)
        assertNull("too early to tell its speed", parts.next(true, 5 * MB))
        seconds(2.0)
        parts.get(a, 64 * 1024)
        assertNull(parts.next(split = false, speed = 5 * MB))
        parts.receiving(a, wholeFile = true)
        seconds(2.0)
        parts.get(a, 64 * 1024)
        assertNull("the server sends no ranges", parts.next(true, 5 * MB))
    }

    @Test
    fun `a stalled range is taken over whole, and not for ever`() {
        val parts = partsOf(10 * MB)
        val first = parts.next(true, 0)!!.also { parts.start(it) }
        parts.get(first, 4 * MB)
        seconds(6.0)
        var piece = parts.next(true, 0)!!
        assertEquals(4 * MB, piece.start)
        assertTrue("the first has all that is left of it", parts.isWhole(first))
        parts.finish(first)
        // The next ones get nothing either: after a few, the last keeps it and its own retries decide.
        var handovers = 0
        while (true) {
            parts.start(piece)
            seconds(6.0)
            val next = parts.next(true, 0) ?: break
            parts.finish(piece)
            piece = next
            handovers++
            assertTrue(handovers < 5)
        }
        assertEquals(1, handovers)
        assertFalse(parts.isWhole(piece))
    }

    @Test
    fun `bytes beyond a moved end aren't the range's own`() {
        val parts = partsOf(4 * MB, 4 * MB)
        val a = parts.next(true, 0)!!.also { parts.start(it) }
        val b = parts.next(true, 0)!!.also { parts.start(it) }
        seconds(2.0)
        parts.get(b, 4 * MB)
        parts.finish(b)
        parts.get(a, 128 * 1024)
        assertNotNull(parts.next(true, 2 * MB))
        parts.get(a, 4 * MB)
        assertTrue(parts.isWhole(a))
        assertEquals(a.endInclusive + 1 - a.start, a.written)
        parts.assertCovers(8 * MB)
    }

    @Test
    fun `a split is saved as a new layout, once`() {
        val parts = partsOf(4 * MB, 4 * MB)
        val a = parts.next(true, 0)!!.also { parts.start(it) }
        val b = parts.next(true, 0)!!.also { parts.start(it) }
        assertFalse(parts.snapshot(1).second)
        seconds(2.0)
        parts.get(a, 256 * 1024)
        parts.get(b, 4 * MB)
        parts.finish(b)
        assertNotNull(parts.next(true, 2 * MB))
        val (list, changed) = parts.snapshot(1)
        assertTrue(changed)
        assertEquals(listOf(0, 1, 2), list.map { it.idx })
        assertFalse(parts.snapshot(1).second)
        // Read back, it goes on from there.
        val again = FileParts(list, clock = { now })
        assertEquals(parts.written, again.written)
        again.assertCovers(8 * MB)
        assertEquals(256L * 1024, again.next(true, 0)!!.written)
    }

    private companion object {
        const val MB = 1L shl 20
    }
}
