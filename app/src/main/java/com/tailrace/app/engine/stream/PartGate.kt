package com.tailrace.app.engine.stream

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.util.PriorityQueue

/**
 * How many of a playlist's small parts are asked for at once. As many as the download may
 * ([most]) until the server turns some away while it serves others: then it has no room for that
 * many, and the parts take turns instead of using up their tries. A few more served in peace, and
 * one more is tried, less and less often each time that fails.
 *
 * Unlike [com.tailrace.app.engine.ConnectionGate], made for a few long connections, it doesn't
 * start them one by one: a part is often over sooner than the server takes to answer the next.
 */
internal class PartGate(private val most: Int, private val clock: () -> Long = System::nanoTime) {
    private class Waiter(val order: Int) {
        val turn = CompletableDeferred<Unit>()
    }

    private var limit = most
    private var running = 0
    private var served = 0

    /** When a served part was last over; null before the first. */
    private var freedAt: Long? = null

    /** Parts served since the limit last changed, and how many it takes to try one more at once. */
    private var calm = 0
    private var calmNeeded = CALM_PARTS

    /** The limit was last changed upwards: a refusal now says that one was too many. */
    private var tried = false

    /** The earliest part first: the video is put together in order. */
    private val waiters = PriorityQueue<Waiter>(compareBy { it.order })

    /** Fewer are let through than the download may. */
    val isLimited: Boolean get() = synchronized(this) { limit < most }

    val currentLimit: Int get() = synchronized(this) { limit }

    /**
     * Waits for a turn and takes it; [order] is the part's place among those waiting. True when others
     * may run beside it, false when it has the server to itself.
     */
    suspend fun enter(order: Int): Boolean {
        val waiter = synchronized(this) {
            if (running < limit && waiters.isEmpty()) {
                running++
                return limit > 1
            }
            Waiter(order).also { waiters += it }
        }
        try {
            waiter.turn.await()
        } catch (e: CancellationException) {
            // Its turn may have come at the same moment: then it is passed on.
            synchronized(this) {
                if (!waiters.remove(waiter)) {
                    running--
                    letIn()
                }
            }
            throw e
        }
        return synchronized(this) { limit > 1 || running > 1 }
    }

    /** The server answered with the part. */
    fun accepted() = synchronized(this) { served++ }

    /** The turn is over, whether or not the part was [accepted]. */
    fun leave(wasAccepted: Boolean) = synchronized(this) {
        running--
        if (wasAccepted) {
            served--
            freedAt = clock()
            if (limit < most && ++calm >= calmNeeded) {
                limit++
                calm = 0
                tried = true
            }
        }
        letIn()
    }

    /**
     * A part that had company ([enter]) was turned away (and has left). True when the server had no room for it: it serves
     * others, or just did. False when it serves nobody: then the refusal has another reason.
     */
    fun refused(): Boolean = synchronized(this) {
        val justFreed = freedAt?.let { (clock() - it) / NANOS_PER_MS < SETTLE_MS } == true
        if (served == 0 && !justFreed) return false
        // Never below what it is serving right now.
        limit = maxOf(1, served, limit - 1).coerceAtMost(limit)
        if (tried) calmNeeded = minOf(calmNeeded * 2, MOST_CALM_PARTS)
        tried = false
        calm = 0
        true
    }

    private fun letIn() {
        while (running < limit) {
            val next = waiters.poll() ?: return
            running++
            next.turn.complete(Unit)
        }
    }

    private companion object {
        const val CALM_PARTS = 8
        const val MOST_CALM_PARTS = 512
        const val SETTLE_MS = 1_500L
        const val NANOS_PER_MS = 1_000_000L
    }
}
