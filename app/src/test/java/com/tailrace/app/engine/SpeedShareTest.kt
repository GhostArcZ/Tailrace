package com.tailrace.app.engine

import com.tailrace.app.engine.SpeedShare.Use
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedShareTest {
    @Test
    fun twoThatBothWantMoreGetHalfEach() {
        assertEquals(listOf(500L, 500L), SpeedShare.split(1_000, listOf(Use(0, 0), Use(0, 0))))
        assertEquals(listOf(500L, 500L), SpeedShare.split(1_000, listOf(Use(700, 700), Use(300, 300))))
    }

    @Test
    fun whatOneDoesNotUseTheOtherGets() {
        val (slow, fast) = SpeedShare.split(1_000_000, listOf(Use(100_000, 500_000), Use(500_000, 500_000)))
        assertTrue("$slow", slow in 100_001..200_000)
        assertTrue("$fast", fast > 800_000)
    }

    @Test
    fun togetherTheyNeverGetMoreThanTheLimit() {
        val random = kotlin.random.Random(1)
        repeat(1_000) {
            val limit = random.nextLong(1_000, 50_000_000)
            var uses = List(random.nextInt(1, 8)) { Use(0, 0) }
            repeat(5) {
                val shares = SpeedShare.split(limit, uses)
                assertTrue(shares.sum() <= limit)
                assertTrue(shares.all { it > 0 })
                uses = shares.map { Use(random.nextLong(0, it + 1), it) }
            }
        }
    }

    @Test
    fun oneThatSpedUpGetsItsPartBackWithinAFewSeconds() {
        var shares = listOf(100_000L, 900_000L)
        repeat(3) { shares = SpeedShare.split(1_000_000, shares.map { Use(it, it) }) }
        assertEquals(500_000L, shares[0])
    }
}
