package com.tailrace.app.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The network changing, counted, to end a wait before a retry at once (the next try may well work
 * now). A count rather than an event: a change that comes after a try failed but before its wait
 * began still ends that wait, where an event sent while nobody waited would be lost and the
 * download would sit out the whole delay.
 */
class RetrySignal {
    private val changes = MutableStateFlow(0L)

    /** The network changed. Any thread. */
    fun signal() = changes.update { it + 1 }

    /** Noted as a try begins: a change after it ends the wait that follows the try. */
    fun mark(): Long = changes.value

    /** Waits [ms], or until the network changed after [since]. */
    suspend fun wait(ms: Long, since: Long) {
        withTimeoutOrNull(ms) { changes.first { it != since } }
    }
}
