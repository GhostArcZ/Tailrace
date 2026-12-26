package com.tailrace.app.engine.http

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Name lookups with a time limit. OkHttp's connect and read timeouts don't cover them, and a
 * lookup on a network that is half gone can hang for a long time, which looks like a download
 * stuck on "Connecting". A timed-out lookup is an [UnknownHostException], an ordinary connection
 * failure that the silent retries handle.
 *
 * Uses a bounded pool (idle threads expire) and coalesces concurrent lookups for the same hostname
 * so a burst of segmented connections doesn't pile up duplicate blocking DNS threads.
 */
class TimeoutDns(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val delegate: Dns = Dns.SYSTEM,
) : Dns {
    private val executor = ThreadPoolExecutor(
        MAX_THREADS,
        MAX_THREADS,
        KEEP_ALIVE_SECONDS,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "dns-lookup").apply { isDaemon = true }
    }.apply {
        allowCoreThreadTimeOut(true)
    }

    private val inFlight = ConcurrentHashMap<String, CompletableFuture<List<InetAddress>>>()

    override fun lookup(hostname: String): List<InetAddress> {
        val key = hostname.lowercase()
        val mine = CompletableFuture<List<InetAddress>>()
        val existing = inFlight.putIfAbsent(key, mine)
        val future = if (existing != null) {
            existing
        } else {
            try {
                executor.execute {
                    try {
                        mine.complete(delegate.lookup(hostname))
                    } catch (t: Throwable) {
                        mine.completeExceptionally(t)
                    } finally {
                        inFlight.remove(key, mine)
                    }
                }
            } catch (e: RejectedExecutionException) {
                inFlight.remove(key, mine)
                mine.completeExceptionally(e)
            }
            mine
        }
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            // A lookup hung on a network that is gone is not joined again: the next try (on the
            // network that replaced it, maybe) asks afresh.
            inFlight.remove(key, future)
            throw UnknownHostException("Lookup of $hostname timed out")
        } catch (e: ExecutionException) {
            throw (e.cause as? UnknownHostException)
                ?: UnknownHostException("Lookup of $hostname failed").apply { initCause(e.cause) }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw UnknownHostException("Lookup of $hostname interrupted")
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 8_000L
        private const val MAX_THREADS = 24
        private const val KEEP_ALIVE_SECONDS = 60L
    }
}
