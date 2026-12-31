package com.tailrace.app.engine.torrent

import com.tailrace.app.data.db.WebSeedEntity
import com.tailrace.app.domain.model.WebSeed
import com.tailrace.app.domain.model.WebSeedProblem
import com.tailrace.app.domain.model.WebSeedState
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The link can't serve this (gone, wrong size, no ranges, wrong data): the local server says 404 and it stays so. */
internal class LinkGone(message: String) : IOException(message)

/** The link can't serve it right now (busy, an error, no answer): the local server says 503, libtorrent asks again later. */
internal class LinkBusy(val retryAfterSeconds: Int, message: String) : IOException(message)

/**
 * What [WebLink.probe] reads and checks: the bytes of one piece that is made of the file alone,
 * compared with the torrent's own hash for it. A server with another file under the same name
 * is found out before libtorrent has taken a byte from it (libtorrent bans a web seed for it).
 */
internal class ProbePlan(
    /** Where in the file to read from, and how much. */
    val offset: Long,
    val length: Long,
    /** True when the bytes read are the piece the torrent expects (null: nothing to compare with). */
    val matches: ((ByteArray) -> Boolean)?,
)

/** Chunks of files fetched from web links lately, least recently used out first, [maxBytes] in all. */
internal class ChunkCache(private val maxBytes: Long = MAX_BYTES) {
    private val chunks = LinkedHashMap<Pair<WebLink, Long>, ByteArray>(16, 0.75f, true)
    private var bytes = 0L

    /** What they take now. */
    val size: Long @Synchronized get() = bytes

    @Synchronized
    fun get(link: WebLink, index: Long): ByteArray? = chunks[link to index]

    @Synchronized
    fun put(link: WebLink, index: Long, chunk: ByteArray) {
        bytes += chunk.size - (chunks.put(link to index, chunk)?.size ?: 0)
        val oldest = chunks.entries.iterator()
        while (bytes > maxBytes && oldest.hasNext()) {
            bytes -= oldest.next().value.size
            oldest.remove()
        }
    }

    @Synchronized
    fun forget(link: WebLink) {
        chunks.entries.removeIf { (key, chunk) -> (key.first === link).also { if (it) bytes -= chunk.size } }
    }

    private companion object {
        const val MAX_BYTES = 12L * 1024 * 1024
    }
}

/**
 * One web link to one file of a torrent, as the local server's upstream: it fetches parts of that
 * file from the web server for libtorrent, which does all the scheduling (which piece, when, with
 * how many connections, next to which peers). What this does is what only the web server needs:
 * a first check that it holds the torrent's file ([probe]), only so many requests at once while
 * the server turns some away ([ConnectionLimit]), and a little patience (waiting and trying again
 * inside the request) before it tells libtorrent "not now".
 */
internal class WebLink(
    val seed: WebSeedEntity,
    /** The file's size in the torrent: the server must have the same. */
    val fileSize: Long,
    client: OkHttpClient,
    /** How many requests may be open at once (the downloads' connections setting). */
    maxConnections: Int,
    /** Found right on an earlier run of this torrent (a pause and resume): not asked again. */
    alreadyVerified: Boolean = false,
    private val clock: () -> Long = System::currentTimeMillis,
    /** How long one request keeps trying while the server is busy or in error; and the wait after the [n]th failure in a row. */
    private val openBudgetMs: Long = OPEN_BUDGET_MS,
    private val backoff: (streak: Int) -> Long = { WebSchedule.backoffMs(it, MAX_WAIT_MS) },
    /** Whether web sources may connect at all right now ("VPN only" without a VPN: no), asked before every request. */
    private val allowed: () -> Boolean = { true },
    /** Where fetched chunks are kept: one for all links, so many of them don't fill the memory. */
    private val chunks: ChunkCache = ChunkCache(),
) {
    private val http: OkHttpClient = client.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
        // Trying again is this class's own work, which asks first whether it still may.
        .retryOnConnectionFailure(false)
        .build()

    /** The requests under way, to end them at once when they may no longer be made. */
    private val calls = ConcurrentHashMap.newKeySet<Call>()

    @Volatile
    private var closed = false

    /** Ends every request under way: web sources may not connect any more. Later ones ask [allowed] again. */
    fun cancelRequests() = calls.forEach { it.cancel() }

    /** The link is done with (its torrent stops, or it was removed): nothing is asked of the server any more. */
    fun close() {
        closed = true
        cancelRequests()
        chunks.forget(this)
    }

    @Volatile
    var state: WebSeedState = WebSeedState.Checking
        private set

    /** Set once the current check is over, whatever it found. Replaced on [reset]. */
    @Volatile
    private var ready = CountDownLatch(1)

    /** The first check found the torrent's own data there (not just that the server answers). */
    @Volatile
    var verified = false
        private set

    val usable: Boolean get() = state !is WebSeedState.Failed

    init {
        if (alreadyVerified) {
            state = WebSeedState.Idle
            verified = true
            ready.countDown()
        }
    }

    /** Bytes sent to libtorrent so far. */
    private val received = AtomicLong()
    val receivedBytes: Long get() = received.get()

    private val samples = ArrayDeque<Pair<Long, Long>>()

    @Volatile
    private var bytesPerSecond = 0L

    /** When it last had bytes to give, and the trouble it is in, if it is. */
    @Volatile
    private var servedAt = 0L

    @Volatile
    private var troubleAt = 0L

    @Volatile
    private var troubleBusy = false

    private val limit = ConnectionLimit(maxConnections.coerceAtLeast(1))
    private val active = AtomicInteger()
    private val gate = java.util.concurrent.locks.ReentrantLock()
    private val freed = gate.newCondition()

    /** Requests open now. */
    val openRequests: Int get() = active.get()

    /**
     * The first check: a range of the file is asked for, the size must be the torrent's and, when
     * there is [plan], the bytes must be the piece libtorrent expects. A link that fails it is
     * [state] Failed and answers nothing; one that can't be reached right now is let through
     * (libtorrent checks every piece it takes, and the next request says what is wrong).
     */
    fun probe(plans: List<ProbePlan>) {
        // Started over meanwhile ([reset]): what this one found is no longer asked for.
        val mine = ready
        try {
            // With nothing to compare against, one byte: its size and that it sends parts.
            val list = plans.ifEmpty { listOf(ProbePlan(0, minOf(1L, fileSize), null)) }
            for (plan in list) {
                if (plan.length <= 0) continue
                fetch(plan.offset, plan.length, budgetMs = PROBE_BUDGET_MS, waitForProbe = false).use { body ->
                    val bytes = ByteArray(plan.length.toInt())
                    readFully(body.stream, bytes)
                    if (plan.matches?.invoke(bytes) == false && ready === mine) throw fail(WebSeedProblem.BAD_DATA, "the piece's hash is wrong")
                }
            }
            if (ready !== mine) return
            if (state == WebSeedState.Checking) state = WebSeedState.Idle
            verified = plans.isNotEmpty() && plans.all { it.matches != null }
        } catch (e: LinkGone) {
            // Failed already.
        } catch (e: IOException) {
            if (ready === mine && state == WebSeedState.Checking) state = WebSeedState.Idle
        } catch (e: IllegalArgumentException) {
            // Not an address OkHttp can ask.
            fail(WebSeedProblem.UNREACHABLE, e.message)
        } finally {
            mine.countDown()
        }
    }

    /** What libtorrent's bans left no doubt of: its data isn't the torrent's. */
    fun failBadData() {
        fail(WebSeedProblem.BAD_DATA, "pieces from it failed their check")
    }

    /** Starts over (the user tapped "Try again", or a ban on the seed asked for a new look). */
    fun reset() {
        ready = CountDownLatch(1)
        state = WebSeedState.Checking
        lastFailure = null
        verified = false
        troubleAt = 0
    }

    /** Why it failed, for the error answered to libtorrent. */
    @Volatile
    private var lastFailure: String? = null

    /**
     * [length] bytes of the file from [offset], as a stream. Gives the first check a moment to
     * fail (a link that is gone says so at once; a slow server's takes as long as a piece takes,
     * which libtorrent mustn't wait for), then asks the server (waiting and trying again while it
     * is busy or in error, for a few seconds); throws [LinkGone] when this link can't serve it for
     * good, [LinkBusy] when not for now.
     */
    fun open(offset: Long, length: Long): Body {
        // Big requests (libtorrent's whole pieces, or runs of them) go straight through.
        if (length >= DIRECT_MIN_BYTES) return fetch(offset, length, budgetMs = openBudgetMs, waitForProbe = true)
        // Small ones (libtorrent shares a big piece among its connections, a block of 16 KiB each) come
        // from chunks fetched once: a web server sees a few requests, not thousands.
        ready.await(PROBE_GRACE_MS, TimeUnit.MILLISECONDS)
        failedOrNull()?.let { throw LinkGone(it) }
        val first = offset / CHUNK_BYTES
        val last = (offset + length - 1) / CHUNK_BYTES
        val parts = ArrayList<InputStream>(2)
        for (c in first..last) {
            val bytes = chunk(c)
            val from = maxOf(offset, c * CHUNK_BYTES) - c * CHUNK_BYTES
            val to = minOf(offset + length, c * CHUNK_BYTES + bytes.size) - c * CHUNK_BYTES
            parts += java.io.ByteArrayInputStream(bytes, from.toInt(), (to - from).toInt())
        }
        return Body(java.io.SequenceInputStream(java.util.Collections.enumeration(parts))) {}
    }

    /** The chunks being fetched now. */
    private val fetching = HashMap<Long, java.util.concurrent.CompletableFuture<ByteArray>>()

    /** Chunk [index] of the file: from the cache, from another request already fetching it, or fetched now. */
    private fun chunk(index: Long): ByteArray {
        var mine: java.util.concurrent.CompletableFuture<ByteArray>? = null
        val waiting: java.util.concurrent.CompletableFuture<ByteArray>?
        synchronized(fetching) {
            chunks.get(this, index)?.let { return it }
            waiting = fetching[index]
            if (waiting == null) {
                mine = java.util.concurrent.CompletableFuture<ByteArray>().also { fetching[index] = it }
            }
        }
        if (waiting != null) {
            try {
                return waiting.get(openBudgetMs + PROBE_GRACE_MS, TimeUnit.MILLISECONDS)
            } catch (e: java.util.concurrent.ExecutionException) {
                throw (e.cause as? IOException) ?: IOException(e.cause)
            } catch (e: java.util.concurrent.TimeoutException) {
                throw LinkBusy(RETRY_AFTER_S, "chunk still being fetched")
            }
        }
        val start = index * CHUNK_BYTES
        val size = minOf(CHUNK_BYTES, fileSize - start)
        try {
            val bytes = ByteArray(size.toInt())
            fetch(start, size, budgetMs = openBudgetMs, waitForProbe = false).use { readFully(it.stream, bytes) }
            synchronized(fetching) {
                if (!closed) chunks.put(this, index, bytes)
                fetching.remove(index)
            }
            mine!!.complete(bytes)
            return bytes
        } catch (e: Throwable) {
            synchronized(fetching) { fetching.remove(index) }
            mine!!.completeExceptionally(e)
            throw e
        }
    }

    private fun fetch(offset: Long, length: Long, budgetMs: Long, waitForProbe: Boolean): Body {
        if (waitForProbe) ready.await(PROBE_GRACE_MS, TimeUnit.MILLISECONDS)
        failedOrNull()?.let { throw LinkGone(it) }
        val deadline = clock() + budgetMs
        var busyInARow = 0
        var errors = 0
        var last: IOException = LinkBusy(RETRY_AFTER_S, "no answer")
        while (true) {
            acquire(deadline)
            var released = false
            val call = http.newCall(request(offset, length))
            try {
                // Among those to be cancelled first, then asked: a "no" that comes in between ends it.
                calls += call
                if (closed || !allowed()) throw LinkBusy(NOT_ALLOWED_RETRY_S, "web sources may not connect now")
                val response = try {
                    call.execute()
                } catch (e: IOException) {
                    throw TryAgain(busy = false, cause = e)
                }
                val checked = try {
                    check(response, offset, length)
                } catch (e: Throwable) {
                    response.close()
                    throw e
                }
                limit.succeeded()
                troubleAt = 0
                servedAt = clock()
                released = true
                return Body(checked.body.byteStream()) {
                    try {
                        checked.close()
                    } finally {
                        calls -= call
                        release()
                    }
                }
            } catch (e: TryAgain) {
                if (e.busy) {
                    limit.busy(++busyInARow)
                } else {
                    errors++
                }
                troubleBusy = e.busy
                troubleAt = clock()
                last = LinkBusy(RETRY_AFTER_S, e.message ?: "error")
            } finally {
                if (!released) {
                    calls -= call
                    release()
                }
            }
            val wait = backoff(if (troubleBusy) busyInARow else errors)
            if (clock() + wait >= deadline) throw last
            Thread.sleep(wait)
        }
    }

    private class TryAgain(val busy: Boolean, cause: Throwable? = null, message: String = cause?.message ?: "error") : Exception(message, cause)

    private fun request(offset: Long, length: Long): Request = Request.Builder()
        .url(seed.url)
        .header("Range", "bytes=$offset-${offset + length - 1}")
        .header("Accept-Encoding", "identity")
        .build()

    /** The answer, when it is the part asked for of the torrent's file; else the exception that says what to do. */
    private fun check(response: Response, offset: Long, length: Long): Response {
        val code = response.code
        when {
            // The whole file came: this server can't send parts.
            code == 200 -> throw fail(WebSeedProblem.NO_RANGES, null)
            // Too many connections at once, not a broken link.
            code == 429 || code == 503 -> throw TryAgain(busy = true, message = "HTTP $code")
            code == 408 || code in 500..599 -> throw TryAgain(busy = false, message = "HTTP $code")
            // Gone, forbidden, not found: the link itself is wrong.
            code in 400..499 -> throw fail(WebSeedProblem.UNREACHABLE, "HTTP $code")
            code != 206 -> throw TryAgain(busy = false, message = "HTTP $code")
        }
        // "bytes 100-199/5000": the part asked for, of a file the size of the torrent's.
        val range = response.header("Content-Range")?.let { CONTENT_RANGE.find(it) }
        if (range == null) {
            // It doesn't say which part it is: only one as long as asked for can be the right one.
            if (response.body.contentLength() != length) throw TryAgain(busy = false, message = "a part that isn't named")
            return response
        }
        // A shorter part is fine: libtorrent keeps what it got and asks for the rest.
        val last = range.groupValues[2].toLongOrNull()
        if (range.groupValues[1].toLongOrNull() != offset || last == null || last < offset) throw TryAgain(busy = false, message = "another part: ${range.value}")
        range.groupValues[3].toLongOrNull()?.let { total ->
            if (total != fileSize) throw fail(WebSeedProblem.SIZE_MISMATCH, "$total bytes on the server")
        }
        return response
    }

    private fun fail(problem: WebSeedProblem, detail: String?): LinkGone {
        state = WebSeedState.Failed(problem, detail)
        lastFailure = detail ?: problem.name
        return LinkGone(lastFailure!!)
    }

    private fun failedOrNull(): String? = if (state is WebSeedState.Failed) lastFailure ?: "failed" else null

    /** Waits for a place among the requests open now ([ConnectionLimit]), until [deadline]. */
    private fun acquire(deadline: Long) {
        gate.lock()
        try {
            while (active.get() >= limit.allowed) {
                val left = deadline - clock()
                if (left <= 0) throw LinkBusy(RETRY_AFTER_S, "too many requests open")
                freed.await(minOf(left, 500), TimeUnit.MILLISECONDS)
            }
            active.incrementAndGet()
        } finally {
            gate.unlock()
        }
    }

    private fun release() {
        gate.lock()
        try {
            active.decrementAndGet()
            freed.signalAll()
        } finally {
            gate.unlock()
        }
    }

    /** What an open request gives: the bytes, until [close]. */
    class Body(val stream: InputStream, private val onClose: () -> Unit) : Closeable {
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            onClose()
        }
    }

    /** [bytes] went to libtorrent. */
    fun sent(bytes: Long) {
        received.addAndGet(bytes)
        servedAt = clock()
    }

    /** Measures the speed from what was sent; called once a beat. */
    @Synchronized
    fun measure(nowMs: Long) {
        samples.addLast(nowMs to received.get())
        while (samples.size > 1 && nowMs - samples.first().first > SPEED_WINDOW_MS) samples.removeFirst()
        val (fromMs, fromBytes) = samples.first()
        bytesPerSecond = if (nowMs > fromMs) ((received.get() - fromBytes) * 1000 / (nowMs - fromMs)).coerceAtLeast(0) else 0
    }

    /**
     * What the screens show: [fileDone] when its file is complete (nothing left to ask of it),
     * [finished] when the torrent is, [allowed] when web sources may run at all (not in "VPN only"
     * without a VPN, nor with a proxy).
     */
    fun snapshot(fileDone: Boolean, finished: Boolean, allowed: Boolean): WebSeed {
        val now = clock()
        val shown = when {
            state is WebSeedState.Failed -> state
            finished || fileDone -> WebSeedState.Done
            !allowed -> WebSeedState.Idle
            state == WebSeedState.Checking -> WebSeedState.Checking
            troubleAt != 0L && now - troubleAt < TROUBLE_SHOWN_MS && active.get() == 0 -> WebSeedState.Waiting(troubleBusy)
            now - servedAt < ACTIVE_FOR_MS || active.get() > 0 -> WebSeedState.Active
            else -> WebSeedState.Idle
        }
        return WebSeed(seed.id, seed.url, seed.fileIndex, shown, received.get(), if (shown == WebSeedState.Active) bytesPerSecond else 0)
    }

    private fun readFully(source: InputStream, out: ByteArray) {
        var done = 0
        while (done < out.size) {
            val n = source.read(out, done, out.size - done)
            if (n < 0) throw IOException("short read: $done of ${out.size}")
            done += n
        }
    }

    companion object {
        private const val READ_TIMEOUT_S = 30L

        /** libtorrent gives a request 20 s for its first byte: patience inside one stays well under. */
        const val OPEN_BUDGET_MS = 12_000L
        const val PROBE_BUDGET_MS = 30_000L
        private const val PROBE_GRACE_MS = 1_000L
        const val RETRY_AFTER_S = 5
        const val MAX_WAIT_MS = 6_000L

        /** Requests under this are answered from chunks of [CHUNK_BYTES] (aligned in the file); at least this go through as they are. */
        const val DIRECT_MIN_BYTES = 128L * 1024
        const val CHUNK_BYTES = 256L * 1024

        private const val NOT_ALLOWED_RETRY_S = 30
        private const val SPEED_WINDOW_MS = 3_000L
        private const val ACTIVE_FOR_MS = 5_000L
        private const val TROUBLE_SHOWN_MS = 30_000L

        private val CONTENT_RANGE = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""")

        /**
         * A probe for [file] (of [layout]) from one of its own pieces, [pick]ed; null when it has none
         * small enough, or the torrent has no hashes of whole pieces (v2 alone): there is nothing to compare with.
         */
        fun planFor(layout: TorrentLayout, info: org.libtorrent4j.TorrentInfo, file: Int, pick: (IntRange) -> Int?): ProbePlan? {
            val own = layout.ownPieces(file)
            if (own.isEmpty()) return null
            // All are of one size, but for the torrent's last.
            val fitting = if (layout.pieceSize(own.first) <= MAX_PROBE_BYTES) own else own.last..own.last
            val piece = pick(fitting)?.takeIf { layout.pieceSize(it) <= MAX_PROBE_BYTES } ?: return null
            val segments = layout.segments(piece)
            val real = segments.filter { !it.pad }
            if (real.isEmpty() || real.any { it.file != file }) return null
            val offset = real.first().fileOffset
            val length = real.sumOf { it.length }
            val expected = runCatching { info.hashForPiece(piece) }.getOrNull()?.takeIf { !it.isAllZeros }?.toHex() ?: return null
            return ProbePlan(offset, length) { bytes ->
                val digest = MessageDigest.getInstance("SHA-1")
                // Padding is zeros, in its place among the piece's bytes.
                var at = 0
                segments.forEach { s ->
                    if (s.pad) {
                        var left = s.length
                        while (left > 0) {
                            val n = minOf(left, ZEROS.size.toLong()).toInt()
                            digest.update(ZEROS, 0, n)
                            left -= n
                        }
                    } else {
                        digest.update(bytes, at, s.length.toInt())
                        at += s.length.toInt()
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) } == expected
            }
        }

        private val ZEROS = ByteArray(4096)

        /** A piece bigger than this isn't read just to check a link. */
        private const val MAX_PROBE_BYTES = 8L * 1024 * 1024
    }
}
