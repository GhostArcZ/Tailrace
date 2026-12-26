package com.tailrace.app.engine.torrent

/**
 * How long a web link waits after its server turns a request away or fails it: from
 * [BASE_BACKOFF_MS], doubling. [WebLink] waits (a few seconds at most) and asks again inside the
 * request libtorrent made, before it answers "not now".
 */
internal object WebSchedule {
    const val BASE_BACKOFF_MS = 2_000L

    /** The wait after the [streak]th error in a row (1 = the first), at most [max]. */
    fun backoffMs(streak: Int, max: Long): Long {
        if (streak <= 0) return 0
        val shift = (streak - 1).coerceAtMost(16)
        return (BASE_BACKOFF_MS shl shift).coerceAtMost(max)
    }
}

/**
 * How many of a link's connections may fetch while its server turns some away (HTTP 429/503).
 * One connection turned away twice in a row means one fewer; every [RAMP_SUCCESSES] requests that
 * go through bring one back, up to [max]. A server that takes only so many connections settles
 * just under its limit (one refused probe now and then); one that is busy now and then, whatever
 * the count, keeps most of them: a single busy answer only makes that connection wait.
 */
internal class ConnectionLimit(private val max: Int) {
    @Volatile
    var allowed: Int = max
        private set

    private var successes = 0

    /** A request went through. */
    @Synchronized
    fun succeeded() {
        if (allowed >= max) return
        if (++successes >= RAMP_SUCCESSES) {
            allowed++
            successes = 0
        }
    }

    /** A connection was turned away, the [inARow]th time in a row. */
    @Synchronized
    fun busy(inARow: Int) {
        if (inARow < 2) return
        allowed = maxOf(1, allowed - 1)
        successes = 0
    }

    companion object {
        const val RAMP_SUCCESSES = 2
    }
}

