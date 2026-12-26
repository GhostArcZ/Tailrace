package com.tailrace.app.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionGateTest {
    @Test(timeout = 15_000)
    fun connectionsStartOneAfterAnother() = runBlocking {
        val gate = ConnectionGate(initialLimit = 8)
        gate.enter()
        // The second one waits until the first is accepted.
        val second = async { gate.enter() }
        delay(100)
        assertFalse(second.isCompleted)
        gate.accepted()
        withTimeout(2_000) { second.await() }
    }

    @Test(timeout = 15_000)
    fun aConnectionThatNeverAnswersDoesNotBlockTheOthersForever() = runBlocking {
        val gate = ConnectionGate(initialLimit = 8, startGateMs = 150)
        gate.enter()
        withTimeout(3_000) { gate.enter() }
    }

    @Test(timeout = 15_000)
    fun noMoreThanTheLimitAtOnce() = runBlocking {
        val gate = ConnectionGate(initialLimit = 2)
        gate.enter(); gate.accepted()
        gate.enter(); gate.accepted()
        assertNull("a third has to wait", withTimeoutOrNull(150) { gate.enter() })
    }

    @Test(timeout = 15_000)
    fun aFreedSlotIsTakenAtOnce() = runBlocking {
        val gate = ConnectionGate(initialLimit = 1)
        gate.enter(); gate.accepted()
        val waiting = async { gate.enter() }
        delay(100)
        assertFalse(waiting.isCompleted)
        gate.leave(wasAccepted = true)
        withTimeout(1_000) { waiting.await() }
    }

    @Test(timeout = 15_000)
    fun beingTurnedAwayWithCompanyLowersTheLimitToWhatWasAccepted() = runBlocking {
        val lowered = mutableListOf<Int>()
        val gate = ConnectionGate(initialLimit = 8, onLimitLowered = { lowered += it })
        gate.enter(); gate.accepted()
        gate.enter(); gate.accepted()
        gate.enter()                       // the third one is turned away
        gate.leave(wasAccepted = false)
        assertTrue(gate.serverRefused())
        assertEquals(2, gate.currentLimit)
        assertEquals(listOf(2), lowered)
    }

    @Test(timeout = 15_000)
    fun beingTurnedAwayAloneSaysNothingAboutRoom() = runBlocking {
        val gate = ConnectionGate(initialLimit = 8)
        gate.enter()
        gate.leave(wasAccepted = false)
        assertFalse(gate.serverRefused())
        assertEquals(8, gate.currentLimit)
    }

    @Test(timeout = 15_000)
    fun theLimitNeverGoesBelowOneOrUp() = runBlocking {
        assertEquals("at least one connection", 1, ConnectionGate(initialLimit = 0).currentLimit)

        val gate = ConnectionGate(initialLimit = 2)
        gate.enter(); gate.accepted()
        gate.enter()
        gate.leave(wasAccepted = false)
        assertTrue(gate.serverRefused())
        assertEquals(1, gate.currentLimit)
        // Turned away again with the one being served: nothing left to lower.
        assertTrue(gate.serverRefused())
        assertEquals(1, gate.currentLimit)
    }

    @Test(timeout = 15_000)
    fun aRefusalRightAfterAConnectionEndedDoesNotLowerTheLimit() = runBlocking {
        val gate = ConnectionGate(initialLimit = 4)
        gate.enter(); gate.accepted()
        gate.enter(); gate.accepted()
        gate.leave(wasAccepted = true)     // a block finished, the server may still be counting it
        gate.enter()
        gate.leave(wasAccepted = false)    // refused
        assertTrue("waits and tries again", gate.serverRefused())
        assertEquals("not enough to conclude anything", 4, gate.currentLimit)
    }

    @Test(timeout = 15_000)
    fun aRefusalWithNobodyServedButOneJustFinishedIsStillNotAFailure() = runBlocking {
        val gate = ConnectionGate(initialLimit = 4)
        gate.enter(); gate.accepted()
        gate.leave(wasAccepted = true)
        gate.enter()
        gate.leave(wasAccepted = false)
        assertTrue(gate.serverRefused())
    }

    @Test(timeout = 15_000)
    fun afterTheSettlingTimeARefusalCountsAgain() = runBlocking {
        val gate = ConnectionGate(initialLimit = 4, settleMs = 100)
        gate.enter(); gate.accepted()
        gate.enter(); gate.accepted()
        gate.leave(wasAccepted = true)
        delay(250)
        gate.enter()
        gate.leave(wasAccepted = false)
        assertTrue(gate.serverRefused())
        assertEquals(1, gate.currentLimit)
    }

    @Test(timeout = 15_000)
    fun asManyStartTogetherAsWereAccepted() = runBlocking {
        val gate = ConnectionGate(initialLimit = 8)
        repeat(2) { gate.enter(); gate.accepted() }
        // Two are being served, so two more may start side by side; a third waits for one of them.
        withTimeout(1_000) { gate.enter(); gate.enter() }
        assertNull(withTimeoutOrNull(150) { gate.enter() })
        gate.accepted()
        withTimeout(1_000) { gate.enter() }
    }

    @Test(timeout = 15_000)
    fun aRefusalWhileOthersAreStartingDoesNotLowerTheLimit() = runBlocking {
        val gate = ConnectionGate(initialLimit = 8)
        repeat(2) { gate.enter(); gate.accepted() }
        gate.enter(); gate.enter()
        gate.leave(wasAccepted = false)
        assertTrue("waits and asks again", gate.serverRefused())
        assertEquals("the other one may just have been accepted", 8, gate.currentLimit)
        gate.accepted()
        gate.enter()
        gate.leave(wasAccepted = false)
        assertTrue(gate.serverRefused())
        assertEquals(3, gate.currentLimit)
    }
}
