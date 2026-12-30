package com.tailrace.app.engine.stream

/**
 * By how much each run of a stream (the parts between two breaks) is moved in time, told by the
 * picture's reader to the sound's. Moved each by its own length instead, the two drift apart a
 * little at every break: a run's sound is seldom exactly as long as its picture.
 */
internal class RunClock {
    /** [shift]: by how much a run was moved. [start]: when its first picture shows then. */
    data class Move(val shift: Long, val start: Long)

    private val moves = HashMap<Int, Move?>()
    private var ended = false
    private val lock = Object()

    /** The picture moved run [run]; null when it had nothing to go by. */
    fun set(run: Int, move: Move?) = synchronized(lock) {
        moves[run] = move
        lock.notifyAll()
    }

    /** The picture is over (or failed): there is nothing more to wait for. */
    fun end() = synchronized(lock) {
        ended = true
        lock.notifyAll()
    }

    /** Whether [moveOf] answers for [run] without waiting. */
    fun knows(run: Int): Boolean = synchronized(lock) { ended || run in moves }

    /** How run [run] was moved, waiting until the picture gets there; null when that isn't known. */
    fun moveOf(run: Int): Move? = synchronized(lock) {
        while (!ended && run !in moves) lock.wait()
        moves[run]
    }
}
