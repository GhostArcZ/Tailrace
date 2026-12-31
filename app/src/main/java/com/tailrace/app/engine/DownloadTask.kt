package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.SegmentEntity
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.WebPages
import com.tailrace.app.data.repository.isWebPage
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.SegmentProgress
import com.tailrace.app.data.repository.session
import com.tailrace.app.engine.http.BurstReader
import com.tailrace.app.engine.http.HttpHeaders
import com.tailrace.app.engine.http.executeCancellable
import com.tailrace.app.engine.http.session
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.segment.FilePart
import com.tailrace.app.engine.segment.FileParts
import com.tailrace.app.engine.segment.SegmentPlanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The whole file came back for a part of it, before anything was saved: see [DownloadTask.planWhole]. */
private class RangesIgnoredException :
    TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "HTTP 200 to a range request (expected 206): the server ignores ranges")

/**
 * Runs one download to completion: plans segments on first start, then fetches every unfinished
 * segment in parallel with `Range` + `If-Range`, writing at each segment's offset in the shared
 * `.part` file, which sits in the destination folder. A connection that is done takes over part of
 * what the slowest one has left ([FileParts]), so all are busy to the end. Progress is flushed
 * (counters read, fsync, then database) every [flushIntervalMs] and on exit, so persisted offsets
 * never run ahead of bytes on disk.
 *
 * A failed request is retried silently, for as long as [RetryPolicy] says: [onConnecting] is the
 * only sign of it, and only while no connection is receiving data. Throws [TransferException]
 * when the schedule is used up or the failure isn't one a retry can fix; cancellation stops it
 * cleanly with progress saved.
 */
class DownloadTask(
    private val id: Long,
    private val store: DownloadStore,
    private val client: OkHttpClient,
    private val prober: HttpProber,
    private val files: PartFiles,
    private val retry: RetryPolicy,
    /** The speed cap: the one shared with every other download, and this download's own; null for none. */
    private val limiter: RateLimit? = null,
    private val flushIntervalMs: Long = FLUSH_INTERVAL_MS,
    private val othersPauseMs: Long = OTHERS_PAUSE_MS,
    /** Called when body bytes arrive, the first time and again after every connection that had to retry. */
    private val onFirstBytes: () -> Unit = {},
    /** Called when every connection is waiting to retry or reconnecting: nothing is arriving. */
    private val onConnecting: () -> Unit = {},
    /** How many connections this server allows at once, if an earlier download from it found out. */
    private val knownConnectionLimit: Int? = null,
    /** Told when this download finds the server allows fewer connections than it asked for. */
    private val onConnectionLimit: (Int) -> Unit = {},
    /** What every download has open on this server together. */
    private val host: HostConnections.Host = HostConnections.Host(),
) : TransferTask {
    private lateinit var download: DownloadEntity
    private lateinit var parts: FileParts
    private val flushLock = Mutex()

    /** Bytes on disk as last saved, or -1; under [flushLock]. */
    private var savedBytes = -1L
    private val firstBytes = AtomicBoolean(false)
    private val retrySignal = RetrySignal()

    /** Connections still running, and how many of them are between a failure and new bytes. */
    private val live = AtomicInteger(0)
    private val retrying = AtomicInteger(0)

    /** Goes up with every range that is done, for the connections that wait for the last ones. */
    private val finishedParts = MutableStateFlow(0)
    private lateinit var gate: ConnectionGate

    /** Ends every wait before a retry: the network changed, so the next try may well work. */
    override fun retryNow() {
        retrySignal.signal()
    }

    /** Waits [ms] before a retry, or less: until the network changed after the try that failed began ([since]). */
    private suspend fun waitBeforeRetry(ms: Long, since: Long) = retrySignal.wait(ms, since)

    override val downloadedBytes: Long
        get() = if (::parts.isInitialized) parts.written else 0

    override val isCounted: Boolean get() = ::parts.isInitialized

    override val segments: List<SegmentProgress>?
        get() = if (::parts.isInitialized) parts.progress() else null

    /** Known once the task has loaded or probed the download. */
    override val totalBytes: Long?
        get() = if (::download.isInitialized) download.totalBytes else null

    override suspend fun run(): DownloadEntity = withContext(Dispatchers.IO) {
        download = store.get(id) ?: throw TransferException(DownloadError.UNKNOWN, retryable = false, message = "missing download")
        parts = FileParts(store.segments(id).ifEmpty { planSegments() })
        // Ranges split earlier don't make for more connections than were asked for.
        var connections = minOf(parts.count, download.connections.coerceAtLeast(1))
        gate = ConnectionGate(minOf(connections, knownConnectionLimit ?: Int.MAX_VALUE), onLimitLowered = onConnectionLimit, host = host)

        // Written straight into the destination as <name>.part.
        val location = files.prepare(download)
        if (location != download.partLocation) download = store.update(id) { it.copy(partLocation = location) } ?: download
        files.openPart(location).use { part ->
            startOverIfMissing(part.channel.size())
            download.totalBytes?.let { total ->
                try {
                    val size = part.channel.size()
                    if (size < total) {
                        files.reserve(part, total)
                        part.setLength(total)
                    } else if (size > total) {
                        part.setLength(total)
                    }
                } catch (e: IOException) {
                    val full = DiskErrors.isOutOfSpace(e)
                    throw TransferException(
                        if (full) DownloadError.STORAGE_FULL else DownloadError.UNKNOWN,
                        retryable = false,
                        message = e.message,
                        cause = e,
                    )
                }
            }
            val channel = part.channel
            if (download.totalBytes == 0L) {
                flush(channel)
                return@use
            }
            var exitingNormally = false
            try {
                coroutineScope {
                    val flusher = launch {
                        while (isActive) {
                            delay(flushIntervalMs)
                            flush(channel)
                        }
                    }
                    try {
                        fetchAll(connections, channel)
                    } catch (e: RangesIgnoredException) {
                        // Nothing is lost by starting again, this time asking for the whole file at once.
                        if (downloadedBytes > 0) throw e
                        flushLock.withLock { planWhole() }
                        connections = 1
                        fetchAll(connections, channel)
                    }
                    flusher.cancel()
                }
                // A file of unknown size ends where the last try ended. An earlier try that got
                // cut off further on (the server sent something longer then) left bytes behind it.
                if (parts.isOpenEnded && channel.size() > downloadedBytes) part.setLength(downloadedBytes)
                exitingNormally = true
            } finally {
                withContext(NonCancellable) {
                    if (exitingNormally) {
                        flush(channel)
                    } else {
                        // Never mask CancellationException or STORAGE_FULL with a secondary flush IOException.
                        runCatching { flush(channel) }
                    }
                }
            }
        }
        finishedEntity()
    }

    private suspend fun fetchAll(connections: Int, channel: FileChannel) = coroutineScope {
        List(connections) { launch { fetchParts(channel) } }.joinAll()
    }

    /** The server said it sends parts of the file, and doesn't: it is fetched in one go, which can't be resumed. */
    private suspend fun planWhole() {
        download = store.update(id) { it.copy(resumable = false) } ?: download.copy(resumable = false)
        val whole = SegmentPlanner.plan(download.totalBytes, 1, resumable = false)
            .mapIndexed { i, span -> SegmentEntity(id, i, span.start, span.endInclusive, 0) }
        store.replaceSegments(id, whole)
        parts = FileParts(whole)
    }

    /** First start: probe for fresh size and validators, then split into segments. */
    private suspend fun planSegments(): List<SegmentEntity> {
        when (val outcome = probeWithRetries()) {
            is ProbeOutcome.Success -> {
                val r = outcome.result
                if (r.isWebPage() && !mayBePage) throw pageInstead()
                download = store.update(id) {
                    // The link stays as the user gave it: redirect targets are often signed
                    // URLs that expire, while the original keeps working on a later resume.
                    it.copy(
                        totalBytes = r.totalBytes,
                        resumable = r.resumable,
                        etag = r.etag,
                        lastModified = r.lastModified,
                        mimeType = it.mimeType ?: r.mimeType,
                    )
                } ?: download
            }
            // probeWithRetries only returns a success: the rest it has thrown.
            else -> throw TransferException(DownloadError.UNKNOWN, retryable = false)
        }
        val planned = SegmentPlanner.plan(download.totalBytes, download.connections, download.resumable)
            .mapIndexed { i, span -> SegmentEntity(id, i, span.start, span.endInclusive, 0) }
        store.replaceSegments(id, planned)
        return planned
    }

    /** The same silent retries as a segment gets, for a connection that fails before any data. */
    private suspend fun probeWithRetries(): ProbeOutcome {
        var retries = 0
        var unsure = 0
        while (true) {
            val since = retrySignal.mark()
            val failure = when (val outcome = prober.probe(download.url, download.session())) {
                is ProbeOutcome.Success -> return outcome
                ProbeOutcome.Unreachable -> TransferException(DownloadError.CONNECTION_LOST, retryable = true, message = "Could not reach the server")
                ProbeOutcome.InvalidUrl -> TransferException(DownloadError.NOT_FOUND, retryable = false)
                is ProbeOutcome.HttpError -> RetryPolicy.forStatus(outcome.code, outcome.retryAfterSeconds)
                    ?: TransferException(DownloadError.UNKNOWN, retryable = false)
                // A file download whose link now answers with a playlist: not something this task can fetch.
                is ProbeOutcome.Stream, is ProbeOutcome.StreamRefused ->
                    TransferException(DownloadError.UNKNOWN, retryable = false, message = "The link is now a streaming playlist")
            }
            if (host.served > 0 && mayBeNoRoom(failure) && (saysNoRoom(failure) || ++unsure <= MAX_UNSURE)) {
                waitBeforeRetry(othersPauseMs, since)
                continue
            }
            if (!retry.shouldRetry(retries, failure)) throw failure
            waitBeforeRetry(retry.delayMs(retries, failure), since)
            retries++
        }
    }

    /** What a server that allows only so many connections says to one more: busy, forbidden, or nothing at all. */
    private fun mayBeNoRoom(failure: TransferException) = failure.retryable || failure.error == DownloadError.LINK_EXPIRED

    /** Busy, or no answer: worth waiting for as long as it takes. Any other error (a 403, a 500) may be the link's own. */
    private fun saysNoRoom(failure: TransferException) = failure.busy || failure.error == DownloadError.CONNECTION_LOST

    /**
     * The saved progress counts bytes the part doesn't hold: it was deleted (and made again empty)
     * or cut short. Those ranges would otherwise be skipped and the file saved with holes of
     * zeros, so everything is downloaded again.
     */
    private suspend fun startOverIfMissing(partSize: Long) {
        if (parts.reaches <= partSize) return
        parts.startOver()
        store.saveProgress(id, LongArray(parts.count))
    }

    /** One connection: range after range, until all of the file is here. */
    private suspend fun fetchParts(channel: FileChannel) {
        var speed = 0L
        // One for all this connection fetches. Direct: what is read goes to the file without another copy.
        val buffer = ByteBuffer.allocateDirect(BUFFER_BYTES)
        while (true) {
            // Under a speed cap the connections share it, and one more request makes none faster.
            val split = download.resumable && download.totalBytes != null && gate.hasRoom && limiter?.limited != true
            val part = parts.next(split, speed)
            if (part != null) {
                speed = runPart(part, channel, buffer)
                parts.finish(part)
                finishedParts.update { it + 1 }
            } else {
                val seen = finishedParts.value
                if (parts.allFinished) return
                // The others are nearly done. Should one of them stall, there is a hand free.
                withTimeoutOrNull(IDLE_CHECK_MS) { finishedParts.first { it != seen } }
            }
        }
    }

    /** Fetches [part] to its end, however many tries that takes. Returns the speed the last one reached. */
    private suspend fun runPart(part: FilePart, channel: FileChannel, buffer: ByteBuffer): Long {
        live.incrementAndGet()
        try {
            var retries = 0
            var unsure = 0
            var furthest = part.written
            while (true) {
                val since = retrySignal.mark()
                // A slot first: a server that allows fewer connections than the download has
                // segments is served by the segments taking turns.
                val entered = gate.enter()
                var accepted = false
                val failure = try {
                    return transfer(part, channel, buffer) {
                        accepted = true
                        gate.accepted(entered)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TransferException) {
                    e
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    TransferException(DownloadError.CONNECTION_LOST, retryable = true, message = describe(e), cause = e)
                } finally {
                    gate.leave(accepted, entered)
                }
                // Another connection took over the rest and ended this one, which had stalled.
                if (parts.isWhole(part)) return 0
                // Turned away while other connections of this download are being served (a 503, a
                // 429, a 403 or a dropped connection): the link is fine, the server just has no
                // room. Wait for a slot instead of counting a failure.
                val noRoom = !accepted && mayBeNoRoom(failure)
                if (noRoom && gate.serverRefused(answered = failure.cause !is IOException)) {
                    // A moment, so a server that is still counting the connection that just ended
                    // isn't asked again at once.
                    waitBeforeRetry(NO_ROOM_PAUSE_MS, since)
                    continue
                }
                // None of this download's is served, but other downloads' from the same server are: they
                // may have all the room there is. It waits for them, not hammering the server; a link
                // that is forbidden, or answered with an error, all along is broken after all.
                if (noRoom && gate.othersServed > 0 && (saysNoRoom(failure) || ++unsure <= MAX_UNSURE)) {
                    noteReconnecting(part)
                    waitBeforeRetry(othersPauseMs, since)
                    continue
                }
                // Progress beyond the high-water mark means this problem is over; non-resumable retries
                // that fail at the same byte offset cannot loop indefinitely.
                if (part.written > furthest) {
                    furthest = part.written
                    retries = 0
                }
                if (!retry.shouldRetry(retries, failure)) throw failure
                noteReconnecting(part)
                waitBeforeRetry(retry.delayMs(retries, failure), since)
                retries++
            }
        } finally {
            live.decrementAndGet()
            if (part.reconnecting) {
                part.reconnecting = false
                retrying.decrementAndGet()
            }
            // The ones left may all be waiting on a retry now.
            if (live.get() > 0 && retrying.get() >= live.get()) onConnecting()
        }
    }

    /** One connection's request failed. When none is receiving any more, the download says "Connecting". */
    private fun noteReconnecting(part: FilePart) {
        if (part.reconnecting) return
        part.reconnecting = true
        if (retrying.incrementAndGet() >= live.get()) onConnecting()
    }

    /** A connection that had to retry is receiving again. */
    private fun noteReceiving(part: FilePart) {
        if (part.reconnecting) {
            part.reconnecting = false
            retrying.decrementAndGet()
            onFirstBytes()
        }
    }

    /**
     * One request for what is missing of [part]. [onAccepted] runs when the server has taken it (a
     * good status), before the body is read. Returns the speed it reached, in bytes a second.
     */
    private suspend fun transfer(part: FilePart, channel: FileChannel, buffer: ByteBuffer, onAccepted: () -> Unit): Long {
        val range = parts.begin(part, download.resumable)
        val from = range.first
        val request = Request.Builder().url(download.url).header(HttpProber.ACCEPT_ENCODING, HttpProber.IDENTITY)
            .session(download.session())
        if (download.resumable) {
            request.header(HttpProber.RANGE, HttpHeaders.rangeHeader(from, range.last))
            HttpHeaders.ifRangeValidator(download.etag, download.lastModified)?.let { request.header(HttpProber.IF_RANGE, it) }
        }
        val speed: Long
        try {
            client.executeCancellable(request.build(), onCall = { parts.calling(part, it) }) { response ->
                // The answer to a link that has run out, more often than not with a status that says all is well.
                // Looked at first: its size would pass for a file that changed.
                if (response.code == OK && !mayBePage && WebPages.isType(response.header(CONTENT_TYPE)) &&
                    HttpHeaders.fileNameFromContentDisposition(response.header(CONTENT_DISPOSITION)) == null
                ) {
                    throw pageInstead()
                }
                checkResponse(
                    code = response.code,
                    contentRange = response.header(HttpProber.CONTENT_RANGE),
                    contentLength = HttpHeaders.contentLengthOf(response),
                    retryAfterSeconds = HttpHeaders.retryAfterOf(response),
                    from = from,
                )
                parts.receiving(part, wholeFile = response.code == OK)
                onAccepted()
                copy(response.body.source(), channel, part, from, buffer)
            }
        } finally {
            speed = parts.ended(part)
        }
        return speed
    }

    /** What was asked for is a web page itself, or was never said not to be one. */
    private val mayBePage: Boolean get() = WebPages.mayBe(download.fileName, download.mimeType)

    private fun pageInstead() = TransferException(DownloadError.LINK_EXPIRED, retryable = false, message = "The server sent a web page instead of the file")

    private fun checkResponse(code: Int, contentRange: String?, contentLength: Long?, retryAfterSeconds: Long?, from: Long) {
        if (!download.resumable) {
            if (code == OK) {
                val expected = download.totalBytes
                if (contentLength != null && expected != null && contentLength != expected) {
                    throw TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "The file is $contentLength bytes now, not $expected")
                }
                return
            }
            throw RetryPolicy.forStatus(code, retryAfterSeconds) ?: unexpected(code)
        }
        when (code) {
            PARTIAL_CONTENT -> {
                val range = HttpHeaders.parseContentRange(contentRange)
                if (range == null || range.start != from) {
                    throw TransferException(DownloadError.SERVER_ERROR, retryable = true, message = "bad Content-Range: $contentRange")
                }
                // Another size is another file. Without an ETag or a date to send as If-Range,
                // this is the only sign that the file changed since the download began.
                val total = download.totalBytes
                if (range.total != null && total != null && range.total != total) {
                    throw TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "The file is ${range.total} bytes now, not $total")
                }
            }
            // A full body for a fresh single-segment request is still the whole file, provided its size matches.
            OK -> {
                if (!(from == 0L && parts.count == 1)) {
                    // Nothing of it is here yet, so there is nothing the file could have changed from.
                    if (parts.written == 0L && contentLength != null && contentLength == download.totalBytes) throw RangesIgnoredException()
                    // We asked for a range with If-Range and got the whole entity: the file changed.
                    throw TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "HTTP 200 to a range request (expected 206): the file changed, or the server ignores ranges")
                }
                val expected = download.totalBytes
                if (contentLength != null && expected != null && contentLength != expected) {
                    throw TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "The file is $contentLength bytes now, not $expected")
                }
            }
            RANGE_NOT_SATISFIABLE -> throw TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "HTTP 416: the saved part no longer fits the file")
            else -> throw RetryPolicy.forStatus(code, retryAfterSeconds) ?: unexpected(code)
        }
    }

    private suspend fun copy(source: BufferedSource, channel: FileChannel, part: FilePart, from: Long, buffer: ByteBuffer) {
        val reader = BurstReader(source)
        var position = from
        val context = currentCoroutineContext()
        var claimed = parts.isClaimed(part)
        while (!claimed) {
            context.ensureActive()
            // Under a cap, small reads keep the speed even instead of bursty.
            buffer.clear()
            limiter?.let { buffer.limit(it.chunkSize(BUFFER_BYTES)) }
            val read = reader.read(buffer)
            if (read == -1) break
            limiter?.acquire(read)
            // Its end may have moved while this was read: what lies beyond is another connection's.
            val count = parts.claim(part, read)
            buffer.flip()
            buffer.limit(count)
            try {
                while (buffer.hasRemaining()) position += channel.write(buffer, position)
            } catch (e: IOException) {
                // The disk, not the network: retrying the request wouldn't help.
                val full = DiskErrors.isOutOfSpace(e)
                throw TransferException(
                    if (full) DownloadError.STORAGE_FULL else DownloadError.UNKNOWN,
                    retryable = false,
                    message = e.message,
                    cause = e,
                )
            }
            claimed = parts.wrote(part, count)
            if (!firstBytes.get() && firstBytes.compareAndSet(false, true)) onFirstBytes()
            noteReceiving(part)
        }
        if (part.endInclusive >= 0 && !parts.isClaimed(part)) throw IOException("connection closed at $position of ${part.endInclusive + 1}")
    }

    private suspend fun flush(channel: FileChannel) = flushLock.withLock {
        if (!::parts.isInitialized || !channel.isOpen) return@withLock
        // The counters first: a byte is counted only after it was written, so all they count is
        // on disk once force returns. Read after, they could count bytes force didn't cover.
        val (snapshot, split) = parts.snapshot(id)
        val written = snapshot.sumOf { it.written }
        // Nothing came in since (it waits for the network, or for room on the server): nothing to save.
        if (!split && written == savedBytes) return@withLock
        savedBytes = -1
        try {
            channel.force(false)
            // The ranges and what is written of each go together: an old end beside the new count
            // of a range would be a hole in the file.
            if (split) store.saveSegments(id, snapshot) else store.saveProgress(id, LongArray(snapshot.size) { snapshot[it].written })
            savedBytes = written
        } catch (e: Throwable) {
            if (split) parts.notSaved()
            throw e
        }
    }

    private suspend fun finishedEntity(): DownloadEntity {
        val total = downloadedBytes
        return store.update(id) { it.copy(totalBytes = it.totalBytes ?: total, downloadedBytes = total) } ?: download
    }

    /** What went wrong on the wire, for the Details screen: "SocketTimeoutException: timeout". */
    private fun describe(e: IOException): String = e.message?.let { "${e.javaClass.simpleName}: $it" } ?: e.javaClass.simpleName

    private fun unexpected(code: Int) = TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP $code")

    private companion object {
        const val FLUSH_INTERVAL_MS = 5_000L
        const val IDLE_CHECK_MS = 250L
        const val NO_ROOM_PAUSE_MS = 250L

        /** Between two tries while other downloads have the server's room, and how often a "forbidden" or an error is taken for that. */
        const val OTHERS_PAUSE_MS = 3_000L
        const val MAX_UNSURE = 20
        const val BUFFER_BYTES = 64 * 1024
        const val OK = 200
        const val PARTIAL_CONTENT = 206
        const val RANGE_NOT_SATISFIABLE = 416
        const val CONTENT_TYPE = "Content-Type"
        const val CONTENT_DISPOSITION = "Content-Disposition"
    }
}
