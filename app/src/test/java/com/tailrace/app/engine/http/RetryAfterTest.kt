package com.tailrace.app.engine.http

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class RetryAfterTest {
    private val now = Instant.parse("2026-12-22T10:00:00Z").toEpochMilli()

    private fun seconds(value: String?, date: String? = null) = HttpHeaders.retryAfterSeconds(value, date, now)

    @Test
    fun aNumberOfSecondsIsTakenAsItIs() {
        assertEquals(120L, seconds("120"))
        assertEquals(5L, seconds(" 5 "))
    }

    @Test
    fun aDateIsHowLongUntilThen() {
        assertEquals(20L, seconds("Tue, 22 Dec 2026 10:00:20 GMT"))
    }

    @Test
    fun aDateIsMeasuredByTheServersClockNotThePhones() {
        // The phone is an hour behind the server.
        assertEquals(20L, seconds("Tue, 22 Dec 2026 11:00:20 GMT", date = "Tue, 22 Dec 2026 11:00:00 GMT"))
    }

    @Test
    fun aPastDateOrNonsenseLeavesTheUsualWait() {
        assertNull(seconds("Tue, 22 Dec 2026 09:59:00 GMT"))
        assertNull(seconds("soon"))
        assertNull(seconds(null))
    }
}
