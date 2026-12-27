package com.tailrace.app.engine

import com.tailrace.app.domain.model.DownloadError
import kotlin.math.min
import kotlin.random.Random

/**
 * A transfer problem. [retryable] decides whether the segment tries again. [busy]: the server itself
 * said that it has no room or time now (429, 503, 408), so the link may well be fine.
 */
open class TransferException(
    val error: DownloadError,
    val retryable: Boolean,
    val retryAfterMs: Long? = null,
    val busy: Boolean = false,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message ?: error.name, cause)

/**
 * Automatic retries for a connection problem, silent: the download only says "Connecting".
 *
 * Each connection of a download walks [delaysMs] (jittered): the first retry after half a second
 * for a hiccup, then a little longer each time, a minute of waiting in all. Getting any further
 * (new bytes) starts the walk over, so it counts per problem, not per download. Only when the
 * schedule is used up does the download fail and wait for the user's Retry; failures a retry
 * can't fix (403, 404, a changed file, a full disk) fail at once. Having no network at all is
 * not a failure: the download waits for it, however long that takes.
 */
class RetryPolicy(
    val delaysMs: List<Long> = DEFAULT_DELAYS_MS,
    /** How many retries a problem gets: the whole schedule, unless limited (tests). */
    val maxRetries: Int = delaysMs.size,
    private val maxRetryAfterMs: Long = MAX_RETRY_AFTER_MS,
    private val random: Random = Random.Default,
) {
    /** [retriesSoFar] is how many retries this problem has already had. */
    fun shouldRetry(retriesSoFar: Int, failure: TransferException): Boolean = failure.retryable && retriesSoFar < maxRetries

    /** Wait before retry number [retry] (0-based). A server's Retry-After wins when present, within reason. */
    fun delayMs(retry: Int, failure: TransferException? = null): Long {
        failure?.retryAfterMs?.let { return min(it, maxRetryAfterMs) }
        val base = delaysMs[retry.coerceIn(0, delaysMs.lastIndex)]
        val jitter = JITTER_MIN + random.nextDouble() * (JITTER_MAX - JITTER_MIN)
        return (base * jitter).toLong()
    }

    companion object {
        private const val JITTER_MIN = 0.8
        private const val JITTER_MAX = 1.2
        private const val MAX_RETRY_AFTER_MS = 30_000L

        /** 0.5, 0.5, 1, 2, 4, 4, 8 s, then 10 s four times: 60 seconds of waiting in all. */
        val DEFAULT_DELAYS_MS: List<Long> = listOf(
            500L, 500, 1_000, 2_000, 4_000, 4_000, 8_000,
            10_000, 10_000, 10_000, 10_000,
        )

        /** Any number of seconds a server names, without overflowing; the wait is capped later. */
        private fun retryAfterMs(seconds: Long?): Long? = seconds?.coerceIn(0, Long.MAX_VALUE / 1000)?.times(1000)

        /** Maps an HTTP status to a failure; null for success codes. */
        fun forStatus(code: Int, retryAfterSeconds: Long? = null): TransferException? = when (code) {
            in 200..299 -> null
            401, 403, 410 -> TransferException(DownloadError.LINK_EXPIRED, retryable = false, message = "HTTP $code")
            404 -> TransferException(DownloadError.NOT_FOUND, retryable = false, message = "HTTP 404")
            408, 429, 503 -> TransferException(DownloadError.SERVER_ERROR, retryable = true, retryAfterMs = retryAfterMs(retryAfterSeconds), busy = true, message = "HTTP $code")
            in 500..599 -> TransferException(DownloadError.SERVER_ERROR, retryable = true, retryAfterMs = retryAfterMs(retryAfterSeconds), message = "HTTP $code")
            else -> TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP $code")
        }
    }
}
