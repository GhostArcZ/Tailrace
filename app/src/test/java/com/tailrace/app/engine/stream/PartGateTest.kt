package com.tailrace.app.engine.stream

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartGateTest {
    private var now = 0L
    private val gate = PartGate(8) { now }

    /** Eight are asked for, the server serves [served] and turns the rest away. */
    private suspend fun crowd(served: Int) {
        repeat(8) { gate.enter(it) }
        repeat(served) { gate.accepted() }
        repeat(8 - served) {
            gate.leave(false)
            assertTrue(gate.refused())
        }
    }

    private suspend fun serve(count: Int) = repeat(count) {
        gate.enter(0)
        gate.accepted()
        gate.leave(true)
    }

    @Test
    fun `all may go until the server turns some away, then as many as it serves`() = runBlocking {
        crowd(served = 3)
        assertEquals(3, gate.currentLimit)
        assertTrue(gate.isLimited)
    }

    @Test
    fun `a refusal while nobody is served has another reason`() = runBlocking {
        gate.enter(0)
        gate.leave(false)
        assertFalse(gate.refused())
        assertEquals(8, gate.currentLimit)

        serve(1)
        gate.enter(0)
        gate.leave(false)
        assertTrue("one was served a moment ago", gate.refused())
        now += 2_000_000_000
        assertFalse(gate.refused())
    }

    @Test
    fun `one more is tried after a while, and less often once that failed`() = runBlocking {
        crowd(served = 3)
        repeat(3) { gate.leave(true) }
        serve(5)
        assertEquals(4, gate.currentLimit)

        gate.enter(0)
        gate.accepted()
        gate.enter(1)
        gate.leave(false)
        assertTrue(gate.refused())
        assertEquals(3, gate.currentLimit)
        gate.leave(true)
        serve(8)
        assertEquals("twice as many are served first", 3, gate.currentLimit)
        serve(7)
        assertEquals(4, gate.currentLimit)
    }

    @Test
    fun `the earliest part goes first, and one that gives up its place holds nobody back`() = runBlocking {
        val one = PartGate(1) { now }
        one.enter(0)
        val order = ArrayList<Int>()
        val waiting = listOf(9, 4, 6).associateWith { n ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                one.enter(n)
                order += n
                one.leave(false)
            }
        }
        waiting.getValue(6).cancelAndJoin()

        one.leave(false)
        waiting.values.forEach { it.join() }

        assertEquals(listOf(4, 9), order)
    }

    @Test
    fun `a part knows whether it has the server to itself`() = runBlocking {
        assertTrue(gate.enter(0))
        assertFalse(PartGate(1).enter(0))
    }

    @Test
    fun `a turn that comes as its part is given up is passed on`() = runBlocking {
        val one = PartGate(1) { now }
        one.enter(0)
        val first = launch(start = CoroutineStart.UNDISPATCHED) { one.enter(1) }
        var second = false
        val next = launch(start = CoroutineStart.UNDISPATCHED) {
            one.enter(2)
            second = true
        }
        // Both before the first one runs again.
        one.leave(false)
        first.cancel()
        yield()
        next.join()
        assertTrue(second)
    }
}
