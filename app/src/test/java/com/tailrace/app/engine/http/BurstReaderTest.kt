package com.tailrace.app.engine.http

import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer

class BurstReaderTest {
    private var now = 0L

    /** Gives [pieces] one per read, each after its milliseconds; then fails, or ends. */
    private fun reader(vararg pieces: Pair<Int, Long>, fails: Boolean = false): BurstReader {
        val left = ArrayDeque(pieces.toList())
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val (size, ms) = left.removeFirstOrNull() ?: if (fails) throw IOException("cut") else return -1
                now += ms * 1_000_000
                sink.write(ByteArray(size))
                return size.toLong()
            }

            override fun timeout() = Timeout.NONE

            override fun close() = Unit
        }
        return BurstReader(source.buffer()) { now }
    }

    private fun BurstReader.next(room: Int = 100) = read(ByteBuffer.allocate(room))

    @Test
    fun whatComesQuicklyIsGathered() {
        val reader = reader(30 to 0L, 30 to 1L, 30 to 0L)
        assertEquals(90, reader.next())
        assertEquals(-1, reader.next())
    }

    @Test
    fun aFullBufferIsEnough() {
        val reader = reader(60 to 0L, 60 to 0L)
        assertEquals(100, reader.next())
        assertEquals(20, reader.next())
    }

    @Test
    fun whatHadToBeWaitedForIsReturnedAtOnce() {
        val reader = reader(30 to 50L, 30 to 0L, 30 to 50L, 30 to 0L)
        assertEquals(30, reader.next())
        assertEquals(60, reader.next())
        assertEquals(30, reader.next())
    }

    @Test
    fun bytesBeforeABreakAreNotLost() {
        val reader = reader(30 to 0L, 30 to 0L, fails = true)
        assertEquals(60, reader.next())
        repeat(2) {
            try {
                reader.next()
                fail("the connection is gone")
            } catch (e: IOException) {
                assertEquals("cut", e.message)
            }
        }
    }
}
