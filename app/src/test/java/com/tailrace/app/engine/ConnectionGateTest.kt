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
    fun connectionsStartOneAfterAnother() = runBlocking<Unit> {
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
    fun aConnectionThatNeverAnswersDoesNotBlockTheOthersForever() = runBlocking<Unit> {
        val gate = ConnectionGate(initialLimit = 8, startGateMs = 150)
        gate.enter()
        withTimeout(3_000) { gate.enter() }
    }

    @Test(timeout = 15_000)
    fun noMoreThanTheLimitAtOnce() = runBlocking<Unit> {
        val gate = ConnectionGate(initialLimit = 2)
        gate.enter(); gate.accepted()
        gate.enter(); gate.accepted()
        assertNull("a third has to wait", withTimeoutOrNull(150) { gate.enter() })
    }

    @Test(timeout = 15_000)
    fun aFreedSlotIsTakenAtOnce() = runBlocking<Unit> {
        val gate = ConnectionGate(initialLimit = 1)
        gate.enter(); gate.accepted()
        val waiting = async { gate.enter() }
        delay(100)
        assertFalse(waiting.isCompleted)
        gate.leave(wasAccepted = true)
        withTimeout(1_000) { waiting.await() }
    }

    @Test(timeout = 15_000)
    fun beingTurnedAwayWithCompanyLowersTheLimitToWhatWasAccepted() = runBlocking<Unit> {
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
    fun beingTurnedAwayAloneSaysNothingAboutRoom() = runBlocking<Unit> {
        val gate = ConnectionGate(initialLimit = 8)
        gate.enter()
        gate.leave(wasAccepted = false)
        assertFalse(gate.serverRefused())
        assertEquals(8, gate.currentLimit)
    }

    @Test(timeout = 15_000)
    fun theLimitNeverGoesBelowOneOrUp() = runBlocking<Unit> {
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
    fun aRefusalRightAfterAConnectionEndedDoesNotLowerTheLimit() = runBlocking<Unit> {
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
    fun aRefusalWithNobodyServedButOneJustFinishedIsStillNotAFailure() = runBlocking<Unit> {
        val gate = ConnectionGate(initialLimit = 4)
        gate.enter(); gate.accepted()
        gate.leave(wasAccepted = true)
        gate.enter()
        gate.leave(wasAccepted = false)
        assertTrue(gate.serverRefused())
    }

    @Test(timeout = 15_000)
    fun afterTheSettlingTimeARefusalCountsAgain() = runBlocking<Unit> {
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
    fun asManyStartTogetherAsWereAccepted() = runBlocking<Unit> {
        val gate = ConnectionGate(initialLimit = 8)
        repeat(2) { gate.enter(); gate.accepted() }
        // Two are being served, so two more may start side by side; a third waits for one of them.
        withTimeout(1_000) { gate.enter(); gate.enter() }
        assertNull(withTimeoutOrNull(150) { gate.enter() })
        gate.accepted()
        withTimeout(1_000) { gate.enter() }
    }

    @Test(timeout = 15_000)
    fun aRefusalWhileOthersAreStartingDoesNotLowerTheLimit() = runBlocking<Unit> {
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

    @Test(timeout = 15_000)
    fun roomTakenByAnotherDownloadLowersTheLimitOnlyWhileItIsTaken() = runBlocking<Unit> {
        val learned = mutableListOf<Int>()
        val host = HostConnections.Host()
        host.opened()                      // another download's connection
        val gate = ConnectionGate(initialLimit = 4, onLimitLowered = { learned += it }, host = host)
        gate.enter(); gate.accepted()
        gate.enter()
        gate.leave(wasAccepted = false)
        assertTrue(gate.serverRefused())
        assertEquals(1, gate.currentLimit)
        assertTrue("not what the server allows", learned.isEmpty())

        val waiting = async { gate.enter() }
        delay(100)
        assertFalse(waiting.isCompleted)
        host.closed()
        withTimeout(5_000) { waiting.await() }
        assertEquals(4, gate.currentLimit)
    }

    @Test
    fun aBrokenConnectionIsNotPassedOnAsWhatTheServerAllows() = runBlocking<Unit> {
        val learned = mutableListOf<Int>()
        val gate = ConnectionGate(initialLimit = 4, onLimitLowered = { learned += it })
        gate.enter(); gate.accepted()
        gate.enter()
        gate.leave(wasAccepted = false)
        assertTrue(gate.serverRefused(answered = false))
        assertEquals(1, gate.currentLimit)
        assertTrue(learned.isEmpty())
    }

    @Test
    fun whatAServerAllowsIsForgottenAfterAWhile() {
        var now = 0L
        val host = HostConnections { now }.of("example.com")
        host.learn(3)
        host.learn(2)
        host.learn(5)
        assertEquals("the lowest lately", 2, host.limit)
        now += 11L * 60 * 1_000_000_000
        assertNull(host.limit)
        host.learn(5)
        assertEquals(5, host.limit)
    }
}
