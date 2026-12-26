package com.tailrace.app.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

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
 * - The limit only goes down, for the life of the download (the engine remembers it per host).
 */
class ConnectionGate(
    initialLimit: Int,
    private val startGateMs: Long = START_GATE_MS,
    private val settleMs: Long = SETTLE_MS,
    private val clock: () -> Long = System::nanoTime,
    /** Told when the limit goes down, with the new value. */
    private val onLimitLowered: (Int) -> Unit = {},
) {
    private var limit = initialLimit.coerceAtLeast(1)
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

    /** Suspends until a slot is free and few enough other connections are starting; then holds the slot. */
    suspend fun enter() {
        while (true) {
            val seen = version.value
            val waitMs = synchronized(this) {
                val now = clock()
                val starting = startingNow(now)
                when {
                    running < limit && starting.size < maxOf(1, accepted) -> {
                        running++
                        startingSince.addLast(now)
                        return
                    }
                    running < limit -> startGateMs - (now - starting.first()) / NANOS_PER_MS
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
    fun accepted() {
        synchronized(this) {
            accepted++
            startingSince.removeFirstOrNull()
        }
        changed()
    }

    /** The connection is over (finished, failed or cancelled), whether or not it was [accepted]. */
    fun leave(wasAccepted: Boolean) {
        synchronized(this) {
            running--
            if (wasAccepted) {
                accepted--
                freedAt = clock()
            } else {
                startingSince.removeFirstOrNull()
            }
        }
        changed()
    }

    /** How many connections the server is serving right now. */
    val acceptedNow: Int get() = synchronized(this) { accepted }

    /**
     * A connection was turned away while others were being served (or one just finished): the
     * server has no room. Returns whether this was such a case, so the connection should pause and
     * wait for a slot instead of counting a failure. A refusal with nobody else being served,
     * and none having just finished, says nothing about room and is a plain failure.
     */
    fun serverRefused(): Boolean {
        val lowered: Int?
        synchronized(this) {
            val now = clock()
            val justFreed = freedAt?.let { (now - it) / NANOS_PER_MS < settleMs } == true
            if (accepted == 0 && !justFreed) return false
            // After a finished connection the count in hand is too low to trust: the server may
            // still be counting it. So it is while others start, which it may just have accepted.
            // Only a refusal at a quiet moment says how many it allows.
            lowered = if (accepted in 1 until limit && !justFreed && startingNow(now).isEmpty()) accepted else null
            if (lowered != null) limit = lowered
        }
        lowered?.let(onLimitLowered)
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
    }
}
