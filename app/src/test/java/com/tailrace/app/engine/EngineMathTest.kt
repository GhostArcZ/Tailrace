package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.HttpHeaders
import com.tailrace.app.engine.segment.ByteSpan
import com.tailrace.app.engine.segment.SegmentPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SegmentPlannerTest {
    private val mib = 1L shl 20

    @Test
    fun splitsEvenlyAndCoversEveryByte() {
        val total = 8 * mib + 5
        val spans = SegmentPlanner.plan(total, 8, resumable = true)
        assertEquals(8, spans.size)
        assertEquals(0L, spans.first().start)
        assertEquals(total - 1, spans.last().endInclusive)
        spans.zipWithNext { a, b -> assertEquals(a.endInclusive + 1, b.start) }
        val sizes = spans.map { it.length }
        assertTrue(sizes.max() - sizes.min() <= 1)
        assertEquals(total, sizes.sum())
    }

    @Test
    fun smallFilesUseFewerConnections() {
        assertEquals(3, SegmentPlanner.plan(3 * mib, 16, resumable = true).size)
        assertEquals(1, SegmentPlanner.plan(10, 8, resumable = true).size)
    }

    @Test
    fun unknownSizeOrNoRangesIsOneSegment() {
        assertEquals(listOf(ByteSpan(0, -1)), SegmentPlanner.plan(null, 8, resumable = true))
        assertEquals(listOf(ByteSpan(0, 999)), SegmentPlanner.plan(1000, 8, resumable = false))
    }
}

class ResumeMathTest {
    @Test
    fun rangeHeaders() {
        assertEquals("bytes=100-199", HttpHeaders.rangeHeader(100, 199))
        assertEquals("bytes=500-", HttpHeaders.rangeHeader(500, -1))
    }

    @Test
    fun contentRange() {
        assertEquals(com.tailrace.app.engine.http.ContentRange(100, 199, 1000), HttpHeaders.parseContentRange("bytes 100-199/1000"))
        assertNull(HttpHeaders.parseContentRange("bytes 100-199/*")?.total)
        assertNull(HttpHeaders.parseContentRange("items 1-2/3"))
        assertEquals(1000L, HttpHeaders.parseUnsatisfiedTotal("bytes */1000"))
        // More than any number holds: as good as no answer, not a crash.
        assertNull(HttpHeaders.parseContentRange("bytes 99999999999999999999-99999999999999999999/5"))
        assertNull(HttpHeaders.parseContentRange("bytes 0-0/99999999999999999999")?.total)
    }

    @Test
    fun aLengthThatIsNoLengthIsNone() {
        fun length(value: String) = HttpHeaders.contentLengthOf(
            okhttp3.Response.Builder().request(okhttp3.Request.Builder().url("https://example.com/").build()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("").header("Content-Length", value).build(),
        )
        assertEquals(12L, length("12"))
        assertEquals(0L, length("0"))
        assertNull(length("-5"))
        assertNull(length("99999999999999999999"))
    }

    @Test
    fun ifRangeUsesStrongEtagElseLastModified() {
        assertEquals("\"abc\"", HttpHeaders.ifRangeValidator("\"abc\"", "Mon"))
        assertEquals("Mon", HttpHeaders.ifRangeValidator("W/\"abc\"", "Mon"))
        assertNull(HttpHeaders.ifRangeValidator(null, null))
        // Read from an answer, but refused in a request: every resume would fail on it.
        assertEquals("Mon", HttpHeaders.ifRangeValidator("\"é\"", "Mon"))
        assertNull(HttpHeaders.ifRangeValidator("\"é\"", null))
    }

    @Test
    fun contentDisposition() {
        assertEquals("a b.zip", HttpHeaders.fileNameFromContentDisposition("attachment; filename=\"a b.zip\""))
        assertEquals("résumé.pdf", HttpHeaders.fileNameFromContentDisposition("attachment; filename=\"fallback.pdf\"; filename*=UTF-8''r%C3%A9sum%C3%A9.pdf"))
        assertEquals("plain.txt", HttpHeaders.fileNameFromContentDisposition("inline; filename=plain.txt"))
        assertEquals("passwd", HttpHeaders.fileNameFromContentDisposition("attachment; filename=\"../../etc/passwd\""))
        assertEquals("a_b.txt", HttpHeaders.fileNameFromContentDisposition("attachment; filename=\"a:b.txt\""))
        assertNull(HttpHeaders.fileNameFromContentDisposition("attachment"))
    }

    @Test
    fun aNameReadsAsWhatItIs() {
        // Shown as "photo_kpa.jpg" with the mark that turns the text after it around.
        assertEquals("photo_gpj.apk", HttpHeaders.sanitizeFileName("photo_\u202egpj.apk"))
        assertEquals("ab.pdf", HttpHeaders.sanitizeFileName("a\u2067b\u2069.pdf"))
        // The marks a right-to-left name is written with stay.
        assertEquals("\u200fتقرير.pdf", HttpHeaders.sanitizeFileName("\u200fتقرير.pdf"))
    }
}

class RetryPolicyTest {
    @Test
    fun startsAtHalfASecondAndGivesUpAfterAMinute() {
        val policy = RetryPolicy(random = Random(1))
        assertEquals(listOf(500L, 500, 1_000, 2_000, 4_000, 4_000, 8_000, 10_000, 10_000, 10_000, 10_000), policy.delaysMs)
        assertEquals(11, policy.maxRetries)
        assertEquals(60_000L, policy.delaysMs.sum())
        val delays = (0 until policy.maxRetries).map { policy.delayMs(it) }
        assertTrue("first retry after half a second: ${delays[0]}", delays[0] in 400..600)
        assertTrue(delays[2] in 800..1_200)
        assertTrue(delays.last() in 8_000..12_000)
        // With ±20 % jitter, a minute of waiting stays between 48 and 72 s.
        assertTrue("total ${delays.sum()} ms", delays.sum() in 48_000L..72_000L)
        // Past the last entry the last delay keeps applying.
        assertTrue(policy.delayMs(99) in 8_000..12_000)
    }

    @Test
    fun retryAfterWinsWithinReason() {
        val failure = RetryPolicy.forStatus(429, retryAfterSeconds = 5)!!
        assertEquals(5_000L, RetryPolicy().delayMs(0, failure))
        val long = RetryPolicy.forStatus(503, retryAfterSeconds = 36_000)!!
        assertEquals("a long wait would blow the minute: capped at 30 s", 30_000L, RetryPolicy().delayMs(0, long))
        val absurd = RetryPolicy.forStatus(503, retryAfterSeconds = Long.MAX_VALUE)!!
        assertEquals(30_000L, RetryPolicy().delayMs(0, absurd))
    }

    @Test
    fun classification() {
        assertEquals(DownloadError.LINK_EXPIRED, RetryPolicy.forStatus(403)!!.error)
        assertFalse(RetryPolicy.forStatus(404)!!.retryable)
        assertTrue(RetryPolicy.forStatus(503)!!.retryable)
        assertNull(RetryPolicy.forStatus(206))
    }

    @Test
    fun retriesUntilTheScheduleIsUsedUp() {
        val policy = RetryPolicy()
        val transient = TransferException(DownloadError.CONNECTION_LOST, retryable = true)
        assertTrue(policy.shouldRetry(0, transient))
        assertTrue(policy.shouldRetry(policy.maxRetries - 1, transient))
        assertFalse(policy.shouldRetry(policy.maxRetries, transient))
        assertFalse("not worth retrying", policy.shouldRetry(0, TransferException(DownloadError.NOT_FOUND, retryable = false)))
    }
}
