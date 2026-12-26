package com.tailrace.app.engine

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpeedLimiterTest {
    /** A limiter on the test's virtual clock, so waits cost nothing and are measured exactly. */
    private fun TestScope.limiter() = SpeedLimiter(nowNanos = { currentTime * 1_000_000L })

    /** Reads [total] bytes in [chunk]-sized reads through [limiter], returns the virtual ms it took. */
    private suspend fun TestScope.transfer(limiter: RateLimit, total: Int, chunk: Int): Long {
        val start = currentTime
        var left = total
        while (left > 0) {
            val n = minOf(chunk, left)
            limiter.acquire(n)
            left -= n
        }
        return currentTime - start
    }

    @Test
    fun `no limit never waits`() = runTest {
        val l = limiter()
        assertEquals(0, transfer(l, 100_000_000, 65_536))
    }

    @Test
    fun `holds the speed to the limit`() = runTest {
        val l = limiter().apply { bytesPerSecond = 100_000 }
        val ms = transfer(l, 500_000, 8_192)
        // 500 kB at 100 kB/s is five seconds; allow for the quarter-second head start and one read of debt.
        assertTrue("took $ms ms", ms in 4_500..5_200)
    }

    @Test
    fun `connections share one budget`() = runTest {
        val l = limiter().apply { bytesPerSecond = 100_000 }
        val start = currentTime
        repeat(4) { launch { transfer(l, 125_000, 8_192) } }
        advanceUntilIdle()
        // 500 kB over four connections is still about five seconds, not 1.25.
        val ms = currentTime - start
        assertTrue("took $ms ms", ms in 4_500..5_300)
    }

    @Test
    fun `idle time is not saved up as a burst`() = runTest {
        val l = limiter().apply { bytesPerSecond = 100_000 }
        delay(60_000)
        val ms = transfer(l, 200_000, 8_192)
        assertTrue("took $ms ms", ms >= 1_700)
    }

    @Test
    fun `a changed limit applies at once`() = runTest {
        val l = limiter().apply { bytesPerSecond = 10_000 }
        launch {
            delay(1_000)
            l.bytesPerSecond = 0
        }
        // At 10 kB/s this would take 100 s; lifting the cap after a second lets it finish.
        val ms = transfer(l, 1_000_000, 8_192)
        assertTrue("took $ms ms", ms < 1_500)
    }

    @Test
    fun `reads get smaller under a low limit`() {
        val l = SpeedLimiter()
        assertEquals(65_536, l.chunkSize(65_536))
        l.bytesPerSecond = 256 * 1024
        assertEquals(16 * 1024, l.chunkSize(65_536))
        l.bytesPerSecond = 10 * 1024
        assertEquals(4 * 1024, l.chunkSize(65_536))
        l.bytesPerSecond = 50L * 1024 * 1024
        assertEquals(65_536, l.chunkSize(65_536))
    }

    @Test
    fun `a download's own limit under the shared one takes the lower`() = runTest {
        val shared = limiter().apply { bytesPerSecond = 400_000 }
        val own = limiter().apply { bytesPerSecond = 100_000 }
        val both = shared.and(own)
        // The download's own 100 kB/s is the lower: five seconds for 500 kB.
        assertTrue(transfer(both, 500_000, 8_192) in 4_500..5_200)
        assertEquals(own.chunkSize(65_536), both.chunkSize(65_536))
        // No own limit: the shared one alone.
        own.bytesPerSecond = 0
        assertTrue(transfer(both, 400_000, 8_192) in 700..1_300)
    }
}
