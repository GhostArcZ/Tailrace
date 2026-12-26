package com.tailrace.app.engine

import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min

/** A cap on how fast bytes may come in: read [chunkSize] at most at once, then [acquire] what was read. */
interface RateLimit {
    /** A cap is on: how fast a connection is then says nothing about it. */
    val limited: Boolean

    fun chunkSize(max: Int): Int

    suspend fun acquire(bytes: Int)
}

/** Both caps at once: the smaller chunk, and a wait for each (a download's own limit under the shared one). */
fun RateLimit.and(other: RateLimit?): RateLimit = if (other == null) this else object : RateLimit {
    override val limited: Boolean get() = this@and.limited || other.limited

    override fun chunkSize(max: Int): Int = minOf(this@and.chunkSize(max), other.chunkSize(max))

    override suspend fun acquire(bytes: Int) {
        this@and.acquire(bytes)
        other.acquire(bytes)
    }
}

/**
 * One cap on the combined download speed, shared by every connection of every download (a
 * limiter per download would multiply the cap by the number of downloads running).
 *
 * A token bucket that may go into debt: a read is paid for after it happened, and the next one
 * waits until the debt is repaid. [bytesPerSecond] is read again on every wait, so changing the
 * limit takes effect within [MAX_WAIT_MS], and a wait is a [delay] so pausing still stops at once.
 */
class SpeedLimiter(
    private val nowNanos: () -> Long = System::nanoTime,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : RateLimit {
    /** Bytes per second for all downloads together; 0 (or less) means no limit. */
    @Volatile
    var bytesPerSecond: Long = 0

    override val limited: Boolean get() = bytesPerSecond > 0

    private val lock = Any()
    private var tokens = 0.0
    private var lastNanos = nowNanos()

    /** How much to read at once: small enough under a low cap that the speed doesn't come in bursts. */
    override fun chunkSize(max: Int): Int {
        val limit = bytesPerSecond
        if (limit <= 0) return max
        return min(max.toLong(), max(limit / CHUNKS_PER_SECOND, MIN_CHUNK.toLong())).toInt()
    }

    /** Takes [bytes] from the budget, waiting first while earlier reads are still unpaid. */
    override suspend fun acquire(bytes: Int) {
        while (true) {
            val wait = synchronized(lock) {
                val limit = bytesPerSecond
                val now = nowNanos()
                if (limit <= 0) {
                    // No limit: forget any debt and start clean if one is set later.
                    tokens = 0.0
                    lastNanos = now
                    return
                }
                val earned = (now - lastNanos) / NANOS_PER_SECOND * limit
                lastNanos = now
                // At most a quarter second of unused budget is kept, so an idle spell isn't a burst.
                tokens = min(tokens + earned, limit / 4.0)
                if (tokens >= 0) {
                    tokens -= bytes
                    return
                }
                val millis = (-tokens / limit * MILLIS_PER_SECOND).toLong() + 1
                min(millis, MAX_WAIT_MS)
            }
            pause(wait)
        }
    }

    companion object {
        const val MAX_WAIT_MS = 250L
        private const val MIN_CHUNK = 4 * 1024
        private const val CHUNKS_PER_SECOND = 16
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val MILLIS_PER_SECOND = 1_000.0
    }
}
