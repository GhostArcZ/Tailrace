package com.tailrace.app.engine

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max

/**
 * Time left that reads steadily: it counts down by the time that passed since the last figure,
 * and a new estimate (what is left over an averaged speed) only pulls it along gradually, so a
 * burst or a lull of a few seconds moves it a little instead of making it jump.
 *
 * Fed once per beat (about a second) with the speed then and what is left. Nothing is shown in
 * the first seconds (no speed worth the name yet) or while nothing arrives.
 */
class EtaSmoother(
    /** How long the speed is averaged over (an exponential average with this time constant). */
    private val speedTauS: Double = SPEED_TAU_S,
    /** How quickly the shown time follows a new estimate. */
    private val etaTauS: Double = ETA_TAU_S,
    private val warmUpMs: Long = WARM_UP_MS,
) {
    private var startedMs: Long? = null
    private var lastMs: Long? = null
    private var rate = 0.0
    private var eta: Double? = null

    @Synchronized
    fun update(nowMs: Long, bytesPerSecond: Long, remainingBytes: Long?): Long? {
        val dt = lastMs?.let { ((nowMs - it) / MS_PER_S).coerceIn(0.0, MAX_STEP_S) } ?: 1.0
        lastMs = nowMs
        if (startedMs == null) startedMs = nowMs
        // The speed's average: a first figure as it is, then each new one weighs in by the time it covers.
        rate = if (rate <= 0.0) bytesPerSecond.toDouble() else rate + (bytesPerSecond - rate) * (1 - exp(-dt / speedTauS))
        val previous = eta
        if (remainingBytes == null || remainingBytes <= 0) {
            eta = if (remainingBytes != null) 0.0 else null
            return eta?.let { 0L }
        }
        // Counted down by the time that passed whatever happens; nothing new is estimated while
        // nothing arrives (it would only say "forever"), and nothing is shown then.
        if (bytesPerSecond <= 0 || rate < 1.0) {
            eta = previous?.let { max(0.0, it - dt) }
            return null
        }
        val estimate = remainingBytes / rate
        eta = if (previous == null) estimate else {
            val counted = max(0.0, previous - dt)
            counted + (estimate - counted) * (1 - exp(-dt / etaTauS))
        }
        if (nowMs - (startedMs ?: nowMs) < warmUpMs) return null
        return eta?.let { ceil(it).toLong() }
    }

    @Synchronized
    fun reset() {
        startedMs = null
        lastMs = null
        rate = 0.0
        eta = null
    }

    private companion object {
        const val SPEED_TAU_S = 8.0
        const val ETA_TAU_S = 5.0
        const val WARM_UP_MS = 2_000L
        const val MAX_STEP_S = 5.0
        const val MS_PER_S = 1_000.0
    }
}
