package com.tailrace.app.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * How many of a download's connections may be open at once, for servers that allow fewer than the
 * download asked for (two, or one). A download is cut into as many segments as the user chose;
 * the gate lets them through up to [limit] at a time:
 * - **Connections start a few at a time**: the first alone, then as many together as the server has
 *   accepted already (1, 1, 2, 4), so 8 of them take 4 answers to start instead of 8. One that isn't
 *   answered within [startGateMs] no longer holds the others back.
 * - **A turned-away connection that had company** lowers the limit to the number accepted
 *   ([serverRefused]) and goes back to waiting for a slot, without using up its retries or
 *   hammering the server; a slot freed by a finished block is taken at once. While another is still
 *   starting, the number accepted isn't known yet: it only waits a moment and asks again.
 * - **Right after a connection finished**, a refusal doesn't lower anything: the server may not
 *   have noticed yet that the slot is free. The connection waits a moment and asks again.
 * - **Other downloads from the same server** take its room too ([host]). While they do, a refusal
 *   lowers the limit only for now: it goes up again once they are done.
 * - Otherwise the limit only goes down, for the life of the download (the engine remembers it per host for a while).
 */
class ConnectionGate(
    initialLimit: Int,
    private val startGateMs: Long = START_GATE_MS,
    private val settleMs: Long = SETTLE_MS,
    private val clock: () -> Long = System::nanoTime,
    /** Told when the limit goes down, with the new value. */
    private val onLimitLowered: (Int) -> Unit = {},
    /** What every download together has open on this server. */
    private val host: HostConnections.Host = HostConnections.Host(),
) {
    private val asked = initialLimit.coerceAtLeast(1)
    private var limit = asked

    /** [limit] was lowered while other downloads were served as well: it isn't what the server allows. */
    private var loweredForOthers = false
    private var running = 0
    private var accepted = 0

    /** Nanotime when a served connection last ended, or null. */
    private var freedAt: Long? = null

    /** Nanotimes when the connections that are starting (let in, not answered yet) began, the oldest first. */
    private val startingSince = ArrayDeque<Long>()

    /** Bumped on every change, so a waiter can sleep until something happens. */
    private val version = MutableStateFlow(0)

    val currentLimit: Int get() = synchronized(this) { limit }

    /** Whether one more connection could be let in now or soon: none waits for a slot. */
    val hasRoom: Boolean get() = synchronized(this) { running < limit }

    /** Those still starting that aren't overdue. */
    private fun startingNow(now: Long): List<Long> = startingSince.filter { (now - it) / NANOS_PER_MS < startGateMs }

    /**
     * Suspends until a slot is free and few enough other connections are starting; then holds the slot.
     * Returns when it was let in, for [accepted] and [leave] to know which one they are told of.
     */
    suspend fun enter(): Long {
        while (true) {
            val seen = version.value
            val waitMs = synchronized(this) {
                val now = clock()
                val starting = startingNow(now)
                if (loweredForOthers && othersServed == 0) {
                    loweredForOthers = false
                    limit = asked
                }
                when {
                    running < limit && starting.size < maxOf(1, accepted) -> {
                        running++
                        startingSince.addLast(now)
                        return now
                    }
                    running < limit -> startGateMs - (now - starting.first()) / NANOS_PER_MS
                    // Nothing says here that another download is done: looked at now and then.
                    loweredForOthers -> OTHERS_CHECK_MS
                    else -> NO_TIMEOUT
                }
            }
            // Until something changes, or until the turn of the oldest one starting is over.
            withTimeoutOrNull(if (waitMs == NO_TIMEOUT) Long.MAX_VALUE / 4 else waitMs.coerceAtLeast(1)) {
                version.first { it != seen }
            }
        }
    }

    /** The server accepted the connection that [enter] let in: the next one may start. */
    fun accepted(entered: Long? = null) {
        synchronized(this) {
            accepted++
            host.opened()
            started(entered)
        }
        changed()
    }

    /** The one let in at [entered] (the oldest when that isn't said) no longer counts as starting. */
    private fun started(entered: Long?) {
        if (entered == null || !startingSince.remove(entered)) startingSince.removeFirstOrNull()
    }

    /** The connection is over (finished, failed or cancelled), whether or not it was [accepted]. */
    fun leave(wasAccepted: Boolean, entered: Long? = null) {
        synchronized(this) {
            running--
            if (wasAccepted) {
                accepted--
                host.closed()
                freedAt = clock()
            } else {
                started(entered)
            }
        }
        changed()
    }

    /** How many connections the server is serving right now. */
    val acceptedNow: Int get() = synchronized(this) { accepted }

    /** How many connections of other downloads this server is serving right now. */
    val othersServed: Int get() = synchronized(this) { (host.served - accepted).coerceAtLeast(0) }

    /**
     * A connection was turned away while others were being served (or one just finished): the
     * server has no room. Returns whether this was such a case, so the connection should pause and
     * wait for a slot instead of counting a failure. A refusal with nobody else being served,
     * and none having just finished, says nothing about room and is a plain failure. [answered] is
     * false when the connection only broke: that lowers this download's limit, but it may as well be
     * the network, so it isn't passed on as what the server allows.
     */
    fun serverRefused(answered: Boolean = true): Boolean {
        val lowered: Int?
        val others: Boolean
        synchronized(this) {
            val now = clock()
            val justFreed = freedAt?.let { (now - it) / NANOS_PER_MS < settleMs } == true
            if (accepted == 0 && !justFreed) return false
            // After a finished connection the count in hand is too low to trust: the server may
            // still be counting it. So it is while others start, which it may just have accepted.
            // Only a refusal at a quiet moment says how many it allows.
            lowered = if (accepted in 1 until limit && !justFreed && startingNow(now).isEmpty()) accepted else null
            others = othersServed > 0
            if (lowered != null) {
                limit = lowered
                loweredForOthers = others
            }
        }
        if (answered && !others) lowered?.let(onLimitLowered)
        changed()
        return true
    }

    private fun changed() {
        version.update { it + 1 }
    }

    private companion object {
        const val START_GATE_MS = 3_000L
        const val SETTLE_MS = 1_500L
        const val NANOS_PER_MS = 1_000_000L
        const val NO_TIMEOUT = -1L
        const val OTHERS_CHECK_MS = 2_000L
    }
}

/**
 * What the app's downloads have open on each server together, and how many connections at once a
 * server has shown it allows. In memory, for this run.
 */
class HostConnections(private val clock: () -> Long = System::nanoTime) {
    private val hosts = ConcurrentHashMap<String, Host>()

    fun of(host: String): Host = hosts.getOrPut(host) { Host(clock) }

    class Host(private val clock: () -> Long = System::nanoTime) {
        private val open = AtomicInteger()
        private var learned: Int? = null
        private var learnedAt = 0L

        /** Connections being served now, of all downloads. */
        val served: Int get() = open.get()

        fun opened() {
            open.incrementAndGet()
        }

        fun closed() {
            open.decrementAndGet()
        }

        /** How many it allows, if that was found out lately: a busy moment must not slow it down for good. */
        val limit: Int?
            @Synchronized get() = learned?.takeIf { clock() - learnedAt < LIMIT_KEPT_NANOS }

        @Synchronized
        fun learn(newLimit: Int) {
            learned = minOf(newLimit, limit ?: Int.MAX_VALUE)
            learnedAt = clock()
        }
    }

    private companion object {
        const val LIMIT_KEPT_NANOS = 10L * 60 * 1_000_000_000
    }
}
