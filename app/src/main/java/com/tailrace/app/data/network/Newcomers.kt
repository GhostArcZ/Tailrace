package com.tailrace.app.data.network

import java.io.Closeable

/**
 * Connections to one of the app's servers on this phone that have yet to show they may use it.
 * Any app can open some and say nothing, and each holds a thread: past [max] of them, the one that
 * has waited longest is closed.
 */
internal class Newcomers(private val max: Int) {
    private val waiting = LinkedHashSet<Closeable>()

    fun add(connection: Closeable) {
        val oldest = synchronized(waiting) {
            waiting += connection
            if (waiting.size > max) waiting.first().also { waiting -= it } else null
        }
        runCatching { oldest?.close() }
    }

    /** [connection] is known now, or gone. */
    fun remove(connection: Closeable) {
        synchronized(waiting) { waiting -= connection }
    }
}
