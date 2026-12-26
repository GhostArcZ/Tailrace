package com.tailrace.app.engine

import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class RetrySignalTest {
    @Test
    fun aChangeBetweenTheFailureAndTheWaitStillEndsTheWait() = runTest {
        val signal = RetrySignal()
        val since = signal.mark()
        // The try fails, the network changes, and only then does the wait begin.
        signal.signal()
        signal.wait(120_000, since)
        assertEquals(0L, currentTime)
    }

    @Test
    fun withoutAChangeTheWaitIsWhole() = runTest {
        val signal = RetrySignal()
        signal.signal()
        // A change before the try began says nothing about this failure.
        val since = signal.mark()
        signal.wait(5_000, since)
        assertEquals(5_000L, currentTime)
    }
}
