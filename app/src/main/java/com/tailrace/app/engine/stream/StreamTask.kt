package com.tailrace.app.engine.stream

import com.tailrace.app.engine.ConnectionGate
import com.tailrace.app.engine.RetrySignal
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.repository.session
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.PartFiles
import com.tailrace.app.engine.PartHandle
import com.tailrace.app.engine.RetryPolicy
import com.tailrace.app.engine.RateLimit
import com.tailrace.app.engine.TransferException
import com.tailrace.app.engine.TransferTask
import com.tailrace.app.engine.appendAll
import com.tailrace.app.engine.http.BurstReader
import com.tailrace.app.engine.http.HttpHeaders
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.http.streamSession
import com.tailrace.app.engine.writeAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import kotlin.math.max

/**
 * Runs one streaming download (HLS): reads the playlists into a [StreamPlan], fetches the parts a
 * few at a time (decrypting AES-128 ones), joins each track's parts into one file as they arrive
 * ([Joiner]) and remuxes the tracks into the MP4 that the engine then verifies and publishes like
 * any other download.
 *
 * Each finished part is a file in [PartFiles.streamDir], written under a temporary name and
 * renamed when complete, and once more when it is known to be on disk (see [freshFile]), so after a
 * pause, a crash or a restart exactly the parts that exist are done. A joined track is kept until
 * the remux succeeds, so a failure there doesn't cost the download; the pieces go only once the
 * engine has moved the download on. The playlists are read
 * again on every start (their links may be signed and expire); a [Layout] written on the first
 * start says how the parts make up the tracks, and a different one later means the stream
 * changed. Once every part is here it is marked complete, and a start then needs neither playlist
 * nor network. The MP4 is made in the destination as `<name>.part` during the download ([LiveMux]);
 * when that didn't work out, it is remuxed in the stream's folder at the end and copied there.
 *
 * The size is an estimate that sharpens as parts arrive; it is exact once the MP4 is written.
 */
class StreamTask(
    private val id: Long,
    private val store: DownloadStore,
    private val client: OkHttpClient,
    private val loader: StreamLoader,
    private val files: PartFiles,
    private val remuxer: Remuxer,
    private val retry: RetryPolicy,
    private val limiter: RateLimit? = null,
    private val flushIntervalMs: Long = 5_000L,
    private val onProgress: (Long) -> Unit = {},
    private val onFirstBytes: () -> Unit = {},
    private val onConnecting: () -> Unit = {},
    /** Free room where [folder] is; tests make it short. */
    private val freeSpace: (folder: File) -> Long = { files.availableBytes(it) },
) : TransferTask {
    @Volatile private lateinit var download: DownloadEntity
    private val bytes = AtomicLong(0)

    /** The most that was ever reported: a part that fails takes its bytes back, but progress doesn't go backwards. */
    private val peak = AtomicLong(0)
    private val firstBytes = AtomicBoolean(false)

    /** Bytes and playlist seconds of the parts that are completely on disk: the basis of the size estimate. */
    private val finishedBytes = AtomicLong(0)
    private val finishedMillis = AtomicLong(0)
    @Volatile private var totalMillis = 0L

    /** The tracks whose size is known to the byte, as every part's is: they aren't estimated, nor counted in the three above. */
    private var sizedTracks: Set<Int> = emptySet()
    private var sizedBytes = 0L

    /** The parts, by track and place, that are on disk or already joined. */
    private val have: MutableSet<Pair<Int, Int>> = ConcurrentHashMap.newKeySet()

    /** Per track, held while one answer fills all the pieces of its file (see [sweep]). */
    private val sweeps = ConcurrentHashMap<Int, Mutex>()

    private val parallel: Int get() = download.connections.coerceIn(1, MAX_PARALLEL)

    /** Lets the pieces of big files through as the server has room for them, and the many small files of a playlist. */
    private val gate by lazy { ConnectionGate(parallel) }
    private val partGate by lazy { PartGate(parallel) }

    /** The parts being fetched now, for the workers that have nothing left to begin (see [helpOut]). */
    private val underWay = ConcurrentHashMap<Pair<Int, Int>, Fetch>()

    /** Since when a part is being fetched, by whom, and whether by two already. */
    private class Fetch(val since: Long) {
        val jobs = CopyOnWriteArrayList<Job>()
        @Volatile var helped = false
    }

    /** How long the parts took that came in without help, together, and how many they were. */
    private val partNanos = AtomicLong(0)
    private val partsTimed = AtomicInteger(0)

    /** The parts that came in and may not be on disk yet: made sure of by whoever joins them (see [settle]). */
    private val fresh: MutableSet<Pair<Int, Int>> = ConcurrentHashMap.newKeySet()

    /** Held while the download's row is changed and kept, so that an older one never replaces a newer. */
    private val rowLock = Mutex()

    private suspend fun change(edit: (DownloadEntity) -> DownloadEntity) = rowLock.withLock { download = store.update(id, edit) ?: download }
    @Volatile private var estimate: Long? = null

    private val live = AtomicInteger(0)
    private val retrying = AtomicInteger(0)
    private val retrySignal = RetrySignal()

    /** Not in use now: one for each part under way is enough, however many parts there are. */
    private val buffers = ConcurrentLinkedQueue<ByteBuffer>()
    private val requests = StreamRequests(client, limiter) { download.session() }
    private val subtitles = SubtitleFetch(requests, loader, retry, retrySignal) { d, stored ->
        readWithRetries(SubtitleFetch.MAX_RETRIES) { loader.currentSubtitle(d.url, stored, d.subtitleLanguage, d.session()) }
    }

    /** The parts' addresses as last read. A refresh (their links ran out) puts a newer one here. */
    private class Addresses(val plan: StreamPlan, val generation: Int)

    @Volatile private lateinit var addresses: Addresses
    private val refreshLock = Mutex()

    override fun retryNow() {
        retrySignal.signal()
    }

    /** Waits [ms] before a retry, or less: until the network changed after the try that failed began ([since]). */
    private suspend fun waitBeforeRetry(ms: Long, since: Long) = retrySignal.wait(ms, since)

    override val downloadedBytes: Long get() = peak.accumulateAndGet(bytes.get()) { a, b -> maxOf(a, b) }

    @Volatile
    override var isCounted: Boolean = false
        private set

    override val totalBytes: Long? get() = estimate ?: (if (::download.isInitialized) download.totalBytes else null)

    /** Makes the MP4 while the parts come in (see [LiveMux]); null when it hasn't begun or never will. */
    @Volatile private var liveMux: LiveMux? = null

    /** Set once it began, or can't: it is tried once. */
    private var liveSettled = false

    override suspend fun run(): DownloadEntity = withContext(Dispatchers.IO) {
        try {
            fetchAndCombine()
        } finally {
            // Paused, failed or done: nothing may be reading or writing in the stream's folder after this.
            withContext(NonCancellable) { liveMux?.stop() }
        }
    }

    private suspend fun fetchAndCombine(): DownloadEntity {
        download = store.get(id) ?: throw TransferException(DownloadError.UNKNOWN, retryable = false, message = "missing download")
        val storedVideo = download.streamVideoUrl ?: throw TransferException(DownloadError.UNKNOWN, retryable = false, message = "no stream address")
        estimate = download.totalBytes
        val dir = files.streamDir(id)
        // Left by an app that was closed while it wrote it.
        File(dir, LIVE_FILE).delete()
        val layout = StreamLayout.read(dir)?.also {
            // Every part was downloaded before (the app was closed while combining, or the remux
            // failed): what is left needs no network, and an expired playlist link doesn't matter.
            bytes.set(download.downloadedBytes)
            isCounted = true
        } ?: fetchParts(storedVideo, dir)
        val joins = joinsOf(dir, layout)
        // Every part is here: joining what is left and remuxing move no data over the network and can take a while.
        store.update(id) {
            if (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING || it.status == DownloadStatus.QUEUED) {
                it.copy(status = DownloadStatus.PROCESSING)
            } else {
                it
            }
        }
        joinersOf(dir, layout, joins).forEach { it.finish() }
        // The video ends up in the destination as <name>.part.
        val location = destination()
        val assembled = if (isCombined(dir, location) || finishedLive(dir, joins, location)) {
            null
        } else {
            combinedMark(dir).delete()
            files.openPart(location).use { part -> assemble(dir, layout, joins, part) }
        }
        val size = files.openPart(location).use { it.channel.size() }
        // VP9 with Opus (and the like) was written as a WebM: it is named as one, whatever the link said.
        val renamed = assembled ?: webmName(location)
        bytes.set(size)
        estimate = size
        return store.update(id) {
            it.copy(
                totalBytes = size,
                downloadedBytes = size,
                fileName = renamed?.first ?: it.fileName,
                mimeType = renamed?.second ?: it.mimeType,
            )
        } ?: download
    }

    /** Where the video is written, made when there is nothing yet. Not left half-way by a pause: nobody would know of the file. */
    private suspend fun destination(): String = withContext(NonCancellable) {
        val location = files.prepare(download)
        if (location != download.partLocation) change { it.copy(partLocation = location) }
        location
    }

    /** Reads the playlists and fetches every part that isn't on disk yet. Returns how the parts make up the tracks, also kept on disk. */
    private suspend fun fetchParts(storedVideo: String, dir: File): StreamLayout {
        // The addresses of the qualities can be signed and expire before the master playlist does.
        val (videoUrl, audioUrl) = loader.refreshed(download.url, storedVideo, download.streamAudioUrl, download.session())
        if (videoUrl != storedVideo || audioUrl != download.streamAudioUrl) {
            change { it.copy(streamVideoUrl = videoUrl, streamAudioUrl = audioUrl) }
        }
        dir.mkdirs()
        deleteFresh(dir)
        val whole = planWithRetries(videoUrl, audioUrl)
        val sizes = pieceSizes(dir, whole)
        val plan = whole.inPieces(sizes)
        addresses = Addresses(plan, generation = 0)
        val layout = StreamLayout.of(plan)
        checkSameStream(dir, plan, layout)
        val known = whole.tracks.mapIndexed { k, t ->
            listOfNotNull(t.init?.let { it.length ?: -1L }) + t.parts.mapIndexed { j, part -> part.length ?: sizes[k to j] ?: -1L }
        }
        sizedTracks = known.indices.filterTo(HashSet()) { k -> known[k].none { it < 0 } }
        sizedBytes = sizedTracks.sumOf { known[it].sum() }
        totalMillis = plan.tracks.filterIndexed { k, _ -> k !in sizedTracks }.sumOf { t -> t.fetches.sumOf { (it.durationSec * 1000).toLong() } }

        val joiners = joinersOf(dir, layout, joinsOf(dir, layout))
        countFinished(dir, plan, joiners)
        isCounted = true
        try {
            coroutineScope {
                val flusher = launch {
                    while (isActive) {
                        delay(flushIntervalMs)
                        flush()
                    }
                }
                try {
                    fetchAll(dir, plan, joiners)
                } finally {
                    flusher.cancel()
                }
            }
        } finally {
            withContext(NonCancellable) {
                // Paused: what came in last is kept too. One that can't be is fetched again.
                runCatching { settle(dir) }
                flush()
            }
        }
        settle(dir)
        currentCoroutineContext().ensureActive()
        // The video's links ran out on the way, so the subtitles', from the same playlist, will have too.
        subtitles.fetch(download, dir, linksRanOut = addresses.generation > 0)
        StreamLayout.markComplete(dir)
        return layout
    }

    /**
     * The parts' links ran out while the download goes on (signed links do, after an hour or so):
     * the playlists are read again for fresh ones, as a new start would. One worker does it, the
     * others that were turned away with the same [stale] addresses wait and use what it found.
     * The stored addresses have most likely run out as well, so a master playlist that can't be
     * reached right now is tried again before they are.
     */
    private suspend fun refreshAddresses(stale: Addresses) = refreshLock.withLock {
        if (addresses !== stale) return@withLock
        val storedVideo = download.streamVideoUrl ?: return@withLock
        val (videoUrl, audioUrl) = try {
            readWithRetries { loader.current(download.url, storedVideo, download.streamAudioUrl, download.session()) }
        } catch (e: TransferException) {
            storedVideo to download.streamAudioUrl
        }
        if (videoUrl != storedVideo || audioUrl != download.streamAudioUrl) {
            change { it.copy(streamVideoUrl = videoUrl, streamAudioUrl = audioUrl) }
        }
        val before = StreamLayout.of(stale.plan)
        val plan = planWithRetries(videoUrl, audioUrl).inPieces(PieceSizes.read(files.streamDir(id)).orEmpty())
        val now = StreamLayout.of(plan)
        // The parts are told apart by their place in the playlist: in a different one they are others.
        if (now != before) throw changed("${before.tracks.sumOf { it.fetchCount }} parts before, ${now.tracks.sumOf { it.fetchCount }} now")
        addresses = Addresses(plan, stale.generation + 1)
    }

    /**
     * How big the files are that are fetched in pieces (see [StreamPlan.inPieces]). Asked once, on
     * the first start, and kept: every later start has to cut them the same way, whatever the
     * server says then. A download that began without (in an early version) goes on without. Pieces only
     * make it quicker: a server that refuses the question is asked for the whole file, and what it
     * says to that decides.
     */
    private suspend fun pieceSizes(dir: File, plan: StreamPlan): Map<Pair<Int, Int>, Long> {
        PieceSizes.read(dir)?.let { return it }
        if (File(dir, StreamLayout.FILE).exists() || File(dir, StreamLayout.LEGACY_PLAN).exists()) return emptyMap()
        val sizes = HashMap<Pair<Int, Int>, Long>()
        plan.tracks.forEachIndexed { k, track ->
            track.parts.forEachIndexed { j, part ->
                if (part.wholeFile) sizeOf(part)?.let { sizes[k to j] = it }
            }
        }
        if (sizes.isNotEmpty()) PieceSizes.write(dir, sizes)
        return sizes
    }

    private suspend fun sizeOf(part: StreamPart): Long? = try {
        readWithRetries { loader.rangedLength(part.url, download.session()) }
    } catch (e: TransferException) {
        // No answer at all says nothing about the server: a later start asks again.
        if (e.error == DownloadError.CONNECTION_LOST) throw e
        null
    }

    private fun joinsOf(dir: File, layout: StreamLayout) =
        layout.tracks.mapIndexed { k, track -> JoinedTrack(File(dir, "t$k.done"), track.groupSizes.indices.map { g -> File(dir, "t$k-g$g.join") }) }

    private suspend fun planWithRetries(videoUrl: String, audioUrl: String?): StreamPlan =
        readWithRetries { loader.plan(videoUrl, audioUrl, download.session()) }

    /** Reads a playlist with the usual silent retries, [maxRetries] at most. */
    private suspend fun <T> readWithRetries(maxRetries: Int = Int.MAX_VALUE, read: suspend () -> T): T {
        var retries = 0
        while (true) {
            val since = retrySignal.mark()
            val failure = try {
                return read()
            } catch (e: StreamException.Refused) {
                throw refusal(e.reason)
            } catch (e: StreamException.Status) {
                RetryPolicy.forStatus(e.code) ?: TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP ${e.code}")
            } catch (e: StreamException.Network) {
                TransferException(DownloadError.CONNECTION_LOST, retryable = true, message = e.message, cause = e)
            }
            if (!retry.shouldRetry(retries, failure) || retries >= maxRetries) throw failure
            if (retries == 0) onConnecting()
            waitBeforeRetry(retry.delayMs(retries, failure), since)
            retries++
        }
    }

    private fun refusal(reason: StreamRefusal) = when (reason) {
        StreamRefusal.LIVE -> TransferException(DownloadError.STREAM_LIVE, retryable = false)
        StreamRefusal.PROTECTED -> TransferException(DownloadError.STREAM_PROTECTED, retryable = false)
        StreamRefusal.UNSUPPORTED -> TransferException(DownloadError.STREAM_UNSUPPORTED, retryable = false)
    }

    /** The layout is written on the first start: a different one later means a different stream. */
    private fun checkSameStream(dir: File, plan: StreamPlan, layout: StreamLayout) {
        val legacy = File(dir, StreamLayout.LEGACY_PLAN)
        if (legacy.exists()) {
            // Started by an early version, which kept only the part counts.
            val counts = plan.tracks.joinToString(",") { it.fetches.size.toString() }
            if (legacy.readText() != counts) throw changed("${legacy.readText()} parts before, $counts now")
            // The old marker goes first: with both on disk the parts would count as all there.
            if (!legacy.delete()) throw IOException("Couldn't remove ${legacy.name}")
            layout.write(dir)
            return
        }
        val stored = StreamLayout.load(dir)
        when {
            stored == null -> layout.write(dir)
            stored != layout -> throw changed("${stored.tracks.sumOf { it.fetchCount }} parts before, ${layout.tracks.sumOf { it.fetchCount }} now")
        }
    }

    private fun changed(detail: String) =
        TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "The stream's playlist changed: $detail")

    /** What is already on disk counts as downloaded. */
    private fun countFinished(dir: File, plan: StreamPlan, joiners: List<TrackJoiner>) {
        var b = 0L
        var estimated = 0L
        var ms = 0L
        plan.tracks.forEachIndexed { k, track ->
            val joiner = joiners[k]
            // Joined parts are counted by what the joined files weigh, the others one by one.
            var here = joiner.joinedBytes
            var hereMs = 0L
            track.fetches.forEachIndexed { j, part ->
                val f = partFile(dir, k, j)
                if (joiner.done || joiner.isJoined(j) || f.exists()) {
                    have += k to j
                    if (!joiner.done && !joiner.isCounted(j)) here += f.length()
                    hereMs += (part.durationSec * 1000).toLong()
                }
            }
            b += here
            if (k !in sizedTracks) {
                estimated += here
                ms += hereMs
            }
        }
        bytes.set(b)
        finishedBytes.set(estimated)
        finishedMillis.set(ms)
        refineEstimate()
    }

    /**
     * Fetches every part that isn't on disk yet. A few workers take the next part from one queue,
     * so parts start in playlist order (the start of the video arrives first) however many run.
     * Meanwhile the parts that are in are joined (see [Joiner]), so that little of it is left once
     * the last part is here.
     */
    private suspend fun fetchAll(dir: File, plan: StreamPlan, joiners: List<TrackJoiner>) {
        val queue = Channel<Pair<Int, Int>>(Channel.UNLIMITED)
        // In the order they are played, over all tracks: picture and sound come in side by side, so
        // they can be combined as they do.
        val missing = ArrayList<Pair<Double, Pair<Int, Int>>>()
        plan.tracks.forEachIndexed { k, track ->
            val joiner = joiners[k]
            if (joiner.done) return@forEachIndexed
            var start = 0.0
            track.fetches.forEachIndexed { j, part ->
                if (!joiner.isJoined(j) && !partFile(dir, k, j).exists()) missing += start to (k to j)
                start += part.durationSec
            }
        }
        missing.sortedBy { it.first }.forEach { (_, part) -> queue.trySend(part) }
        queue.close()
        coroutineScope {
            // One joiner for all tracks, woken by each part that comes in: joining never waits on the network.
            val arrived = Channel<Unit>(Channel.CONFLATED)
            val allIn = CompletableDeferred<Unit>()
            val joining = launch {
                for (signal in arrived) {
                    joiners.forEach { it.drain() }
                    settle(dir)
                    muxLive(dir, joiners)
                    // Each time costs a few syncs, whatever it joins: small parts that come in quickly are joined by the second.
                    withTimeoutOrNull(JOIN_PAUSE_MS) { allIn.await() }
                }
            }
            val onArrived: () -> Unit = { arrived.trySend(Unit) }
            val helping = launch { helpOut(dir, onArrived) }
            coroutineScope {
                repeat(parallel) {
                    launch {
                        live.incrementAndGet()
                        try {
                            for (at in queue) fetchTimed(dir, at, onArrived)
                        } finally {
                            live.decrementAndGet()
                            // Remaining workers may all be waiting on a retry now.
                            if (live.get() > 0 && retrying.get() >= live.get()) onConnecting()
                        }
                    }
                }
            }
            helping.cancelAndJoin()
            allIn.complete(Unit)
            arrived.trySend(Unit)
            arrived.close()
            joining.join()
        }
    }

    /** One part of the queue: by this worker, or by another that helped and was quicker. */
    private suspend fun fetchTimed(dir: File, at: Pair<Int, Int>, onArrived: () -> Unit) = coroutineScope {
        val fetch = Fetch(System.nanoTime())
        underWay[at] = fetch
        val work = launch(start = CoroutineStart.LAZY) { fetchPart(dir, at.first, at.second, onSwept = onArrived) }
        fetch.jobs += work
        try {
            work.join()
        } finally {
            underWay.remove(at)
        }
        if (!work.isCancelled && !fetch.helped) {
            partNanos.addAndGet(System.nanoTime() - fetch.since)
            partsTimed.incrementAndGet()
        }
        onArrived()
    }

    /**
     * One connection can crawl while the others are quick, and at the end everything waits for it.
     * Once there is nothing left to begin, a part that takes far longer than they usually do is asked
     * for a second time beside it, and whichever is here first is kept. Not under a speed limit,
     * which makes everything slow.
     */
    private suspend fun helpOut(dir: File, onArrived: () -> Unit) = coroutineScope {
        while (true) {
            delay(HELP_CHECK_MS)
            if (limiter?.limited == true || partsTimed.get() == 0) continue
            val usual = partNanos.get() / partsTimed.get()
            val now = System.nanoTime()
            val late = maxOf(HELP_AFTER_NANOS, usual * HELP_AFTER_TIMES)
            // By how long ago they began: the clock itself can stand anywhere, also just before its end.
            underWay.entries.filter { (at, fetch) -> !fetch.helped && now - fetch.since > late && sweeps[at.first]?.isLocked != true }
                .sortedByDescending { now - it.value.since }
                .take((parallel - live.get()).coerceAtLeast(0))
                .forEach { (at, fetch) ->
                    fetch.helped = true
                    fetch.jobs += launch {
                        live.incrementAndGet()
                        try {
                            fetchPart(dir, at.first, at.second, helps = true, onSwept = onArrived)
                        } catch (e: TransferException) {
                            // The one it helps goes on.
                        } catch (e: IOException) {
                            // As well.
                        } finally {
                            live.decrementAndGet()
                        }
                    }
                }
        }
    }

    /** Makes sure that what has come in is on disk. What has been joined meanwhile already is. */
    private fun settle(dir: File) {
        for (at in fresh.toList()) {
            try {
                keepFresh(dir, at.first, at.second)
            } catch (e: IOException) {
                throw diskErrorOf(e) ?: e
            }
            fresh -= at
        }
    }

    /**
     * Starts the [LiveMux] once something is joined and there is room for the MP4 beside the tracks,
     * and gives it up when the room runs short: the parts need it more. Called by the coroutine that joins.
     */
    private suspend fun muxLive(dir: File, joiners: List<TrackJoiner>) {
        val mux = liveMux
        if (mux == null && (liveSettled || LiveMux.isFull || joiners.none { it.joinedBytes > 0 })) return
        if (mux != null && mux.isOver) return
        val total = estimate ?: return
        // What is still to come, and as much of the MP4 as isn't written. That one can be on another volume.
        val output = mux?.output
        val written = output?.let { runCatching { it.channel.size() }.getOrNull() } ?: 0L
        val unwritten = (total - written).coerceAtLeast(0) + MUX_HEADROOM_BYTES
        val needed = (total - bytes.get()).coerceAtLeast(0) + unwritten
        if (freeSpace(dir) < needed || output != null && files.availableBytes(output) < unwritten) {
            if (mux != null) {
                mux.stop()
                liveMux = null
                liveSettled = true
            }
            return
        }
        if (mux != null) return
        val location = try {
            destination()
        } catch (e: TransferException) {
            // Said at the end, when there is no way around it: the parts can still come in.
            liveSettled = true
            return
        }
        combinedMark(dir).delete()
        val started = LiveMux.start(remuxer, joiners.map { it.names() }) { files.openPart(location) } ?: return
        liveSettled = true
        liveMux = started
        joiners.forEach { it.report() }
    }

    /**
     * One part, with the same silent retries as a segment of a file. When its link has expired it is
     * tried again with a fresh one (see [refreshAddresses]). [helps]: another worker is at it as well
     * (see [helpOut]), so this one has one try. [onSwept]: other parts came in with it (see [sweep]).
     */
    private suspend fun fetchPart(dir: File, track: Int, index: Int, helps: Boolean = false, onSwept: () -> Unit) {
        val tmp = File(dir, if (helps) "t$track-$index.again" else "t$track-$index.tmp")
        var retries = 0
        // How often this part was turned away for want of room, and how often a final answer was asked for again.
        var turnedAway = 0
        var doubts = 0
        var waiting = false
        // The most any try at this part received. A part starts over at its first byte each time,
        // so only a try that gets further than every one before it is progress.
        var furthest = 0L
        var refreshes = 0
        val sweeping = sweeps.getOrPut(track) { Mutex() }
        val received = { n: Long ->
            bytes.addAndGet(n)
            if (waiting) {
                // Data after a problem: "Connecting" is over.
                waiting = false
                retrying.decrementAndGet()
                onFirstBytes()
            } else if (firstBytes.compareAndSet(false, true)) {
                onFirstBytes()
            }
            onProgress(bytes.get())
        }
        try {
            while (true) {
                // Another worker's answer may be filling this part too.
                if (sweeping.isLocked) sweeping.withLock { }
                if (track to index in have) return
                val since = retrySignal.mark()
                val current = addresses
                val part = current.plan.tracks[track].fetches[index]
                val piece = part.fileLength != null
                var counted = 0L
                var swept = false
                var accepted = false
                var company = false
                if (piece) gate.enter() else company = partGate.enter(index)
                val failure = try {
                    val size = fetchInto(
                        part,
                        tmp,
                        onAccepted = {
                            accepted = true
                            if (piece) gate.accepted() else partGate.accepted()
                        },
                        onWholeFile = { source ->
                            if (sweeping.tryLock()) {
                                try {
                                    sweep(dir, track, part, current.plan.tracks[track].fetches, source, received) {
                                        swept = true
                                        onSwept()
                                    }
                                } finally {
                                    sweeping.unlock()
                                }
                            }
                        },
                    ) { n ->
                        counted += n
                        received(n)
                    }
                    // Null: this part came with the whole file, or will with another worker's.
                    if (size == null) continue
                    checkContent(part, tmp, size, doubts)
                    if (keep(dir, track, index, part, tmp, size)) {
                        // The other one at it isn't needed any more.
                        val own = currentCoroutineContext()[Job]
                        underWay[track to index]?.jobs?.forEach { if (it !== own) it.cancel() }
                    } else {
                        bytes.addAndGet(-counted)
                    }
                    return
                } catch (e: CancellationException) {
                    bytes.addAndGet(-counted)
                    throw e
                } catch (e: TransferException) {
                    bytes.addAndGet(-counted)
                    if (part.optional && e.error == DownloadError.NOT_FOUND) {
                        // The manifest's length ran a little over what there is: the video ends with the part before.
                        FileOutputStream(tmp).close()
                        keep(dir, track, index, part, tmp, 0)
                        return
                    }
                    e
                } catch (e: IOException) {
                    bytes.addAndGet(-counted)
                    currentCoroutineContext().ensureActive()
                    TransferException(DownloadError.CONNECTION_LOST, retryable = true, message = causeOf(e), cause = e)
                } finally {
                    if (piece) gate.leave(accepted) else partGate.leave(accepted)
                }
                if (helps) return
                if (swept) retries = 0
                // Further than before means this problem is over and the next gets its own tries. A
                // server that cuts the part off at the same place every time gets no further: the
                // tries run out and the download fails, instead of fetching the part for ever.
                if (counted > furthest) {
                    furthest = counted
                    retries = 0
                }
                // A server known to have little room says so in many ways: it is asked again first.
                val crowded = !piece && partGate.isLimited && turnedAway < FIRST_TURNS
                // Refused with a link just read as well: it isn't the link's age, and asking on won't help.
                val expired = failure.error == DownloadError.LINK_EXPIRED && refreshes < MAX_REFRESHES && !crowded
                // Turned away while other pieces are being served, and not for the link's age: the
                // server has no more room. It waits for a slot instead of using up its tries.
                val refused = !accepted && !expired
                if (piece && refused && (failure.retryable || failure.error == DownloadError.LINK_EXPIRED) && gate.serverRefused()) {
                    waitBeforeRetry(NO_ROOM_PAUSE_MS, since)
                    continue
                }
                // Only an answer says so for a small part, not a connection that broke, and not without
                // end: one that is refused however few are asked for is refused for itself.
                val mayBeRoom = failure.busy || failure.error == DownloadError.LINK_EXPIRED
                if (company && refused && mayBeRoom && turnedAway < MAX_TURNED_AWAY && partGate.refused()) {
                    turnedAway++
                    waitBeforeRetry(failure.retryAfterMs?.let { retry.delayMs(0, failure) } ?: NO_ROOM_PAUSE_MS, since)
                    continue
                }
                // One of many servers behind an address may not have the part yet, or have it damaged:
                // a whole video isn't given up for one such answer.
                val doubtful = !failure.retryable && (failure.error == DownloadError.NOT_FOUND || failure.error == DownloadError.UNKNOWN) &&
                    doubts < minOf(MAX_DOUBTS, retry.maxRetries)
                if (!expired && !doubtful && !retry.shouldRetry(retries, failure)) throw failure
                if (!waiting) {
                    waiting = true
                    if (retrying.incrementAndGet() >= live.get()) onConnecting()
                }
                if (expired) {
                    refreshes++
                    refreshAddresses(current)
                    continue
                }
                if (doubtful) {
                    waitBeforeRetry(retry.delayMs(doubts++), since)
                    continue
                }
                waitBeforeRetry(retry.delayMs(retries, failure), since)
                retries++
            }
        } finally {
            tmp.delete()
            if (waiting) retrying.decrementAndGet()
        }
    }

    /**
     * Throws when [tmp] is no part of a video, though the server said it was: joined, it could end the
     * video there. Nothing at all is taken for an answer once it was given a few times ([doubts]).
     */
    private fun checkContent(part: StreamPart, tmp: File, size: Long, doubts: Int) {
        if (size == 0L && part.length == null && doubts < minOf(MAX_DOUBTS, retry.maxRetries)) {
            throw TransferException(DownloadError.UNKNOWN, retryable = false, message = "The server sent an empty part")
        }
        if (PartContent.isWebPage(tmp)) throw TransferException(DownloadError.SERVER_ERROR, retryable = true, message = "The server sent a page instead of a part")
    }

    /** Puts a fetched part in its place. False when it got there another way meanwhile: [tmp] isn't needed. */
    private fun keep(dir: File, track: Int, index: Int, part: StreamPart, tmp: File, size: Long): Boolean {
        val at = track to index
        if (!have.add(at)) return false
        if (!tmp.renameTo(freshFile(dir, track, index))) {
            have.remove(at)
            throw IOException("Couldn't rename ${tmp.name}")
        }
        fresh += at
        if (track !in sizedTracks) {
            finishedBytes.addAndGet(size)
            finishedMillis.addAndGet((part.durationSec * 1000).toLong())
        }
        refineEstimate()
        return true
    }

    /**
     * The server sends the whole of [asked]'s file for a piece of it (it gave pieces when the size
     * was asked): [source], from the file's first byte, fills every piece that is still missing.
     * Asked piece by piece, each would cost all of the file before it once more.
     */
    private suspend fun sweep(
        dir: File,
        track: Int,
        asked: StreamPart,
        fetches: List<StreamPart>,
        source: BurstReader,
        onBytes: (Long) -> Unit,
        onPiece: () -> Unit,
    ) {
        var position = 0L
        for ((j, part) in fetches.withIndex()) {
            val offset = part.offset
            val length = part.length
            if (part.url != asked.url || offset == null || length == null || track to j in have) continue
            // The same file once more, for a later period: it is asked for again.
            if (offset < position) continue
            val tmp = File(dir, "t$track-$j.sweep")
            var counted = 0L
            var kept = false
            try {
                requests.skip(source, offset - position)
                val size = write(source, tmp, null, length) { n ->
                    counted += n
                    onBytes(n)
                }
                position = offset + length
                kept = keep(dir, track, j, part, tmp, size)
                if (kept) onPiece()
            } finally {
                if (!kept) bytes.addAndGet(-counted)
                tmp.delete()
            }
        }
    }

    /**
     * Fetches [part] into [target] (decrypted), calling [onBytes] as data is written. Returns the
     * file size, or null when the server sent all of the file for a piece of it: [onWholeFile] had it.
     */
    private suspend fun fetchInto(
        part: StreamPart,
        target: File,
        onAccepted: () -> Unit,
        onWholeFile: suspend (BurstReader) -> Unit,
        onBytes: (Long) -> Unit,
    ): Long? {
        val request = Request.Builder().url(part.url).header(HttpProber.ACCEPT_ENCODING, HttpProber.IDENTITY).streamSession(download.session())
        val offset = part.offset
        val length = part.length
        val ranged = offset != null && length != null
        if (offset != null && length != null) request.header(HttpProber.RANGE, HttpHeaders.rangeHeader(offset, offset + length - 1))
        val cipher = part.key?.let { requests.cipherFor(it, part.sequence) }
        return requests.execute(request.build()) { response ->
            val code = response.code
            if (code != 200 && code != 206) {
                throw RetryPolicy.forStatus(code, HttpHeaders.retryAfterOf(response))
                    ?: TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP $code")
            }
            // Another piece than the one asked for would be joined in its place, and nothing would say so.
            if (code == 206 && offset != null) {
                val sent = HttpHeaders.parseContentRange(response.header(HttpProber.CONTENT_RANGE))
                if (sent != null && sent.start != offset) {
                    throw TransferException(DownloadError.SERVER_ERROR, retryable = true, message = "Asked for byte $offset on, got ${sent.start} on")
                }
            }
            // Pieces of two files would join into neither.
            val fileLength = if (code == 206) response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else response.header("Content-Length")?.toLongOrNull()
            if (part.fileLength != null && fileLength != null && fileLength != part.fileLength) {
                throw TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "The video is $fileLength bytes now, not ${part.fileLength}")
            }
            onAccepted()
            val source = BurstReader(response.body.source())
            if (part.fileLength != null && code == 200) {
                onWholeFile(source)
                return@execute null
            }
            // A server that ignores the range sends everything from the start.
            if (offset != null && ranged && code == 200) requests.skip(source, offset)
            write(source, target, cipher, if (ranged) length else null, onBytes)
        }
    }

    private suspend fun write(source: BurstReader, target: File, cipher: Cipher?, limit: Long?, onBytes: (Long) -> Unit): Long {
        val context = currentCoroutineContext()
        val buffer = buffers.poll() ?: ByteBuffer.allocate(BUFFER_BYTES)
        // Room for a block that was held back as well.
        val plain = cipher?.let { ByteArray(BUFFER_BYTES + 2 * it.blockSize) }
        var received = 0L
        FileOutputStream(target).use { out ->
            try {
                while (limit == null || received < limit) {
                    context.ensureActive()
                    val n = source.read(requests.room(buffer, if (limit == null) Long.MAX_VALUE else limit - received))
                    if (n < 0) break
                    limiter?.acquire(n)
                    received += n
                    val count = if (cipher == null) n else cipher.update(buffer.array(), 0, n, plain)
                    if (count > 0) {
                        out.write(plain ?: buffer.array(), 0, count)
                        onBytes(count.toLong())
                    }
                }
                if (limit != null && received < limit) throw IOException("connection closed at $received of $limit")
                if (cipher != null) {
                    val rest = try {
                        cipher.doFinal()
                    } catch (e: Exception) {
                        throw TransferException(DownloadError.UNKNOWN, retryable = false, message = "Couldn't decrypt: ${e.message}", cause = e)
                    }
                    if (rest.isNotEmpty()) {
                        out.write(rest)
                        onBytes(rest.size.toLong())
                    }
                }
            } catch (e: IOException) {
                throw diskErrorOf(e) ?: e
            } finally {
                buffers.offer(buffer)
            }
        }
        return target.length()
    }

    private fun joinersOf(dir: File, layout: StreamLayout, joins: List<JoinedTrack>) =
        layout.tracks.mapIndexed { k, track -> TrackJoiner(dir, k, track, joins[k]) { liveMux } }

    /**
     * Writes [part] from the joined tracks, when that wasn't done during the download
     * ([finishedLive]). They are remuxed into [MUXED_FILE] in the stream's folder first and that is copied into [part] in one go: the muxer writes a little at a time, and into
     * the shared folders every write goes through the system's storage layer, while app storage
     * takes them directly (7–14% faster on the emulator, the copy included). Once the MP4
     * is complete (synced, renamed, the folder synced) the joined tracks go: joined tracks and MP4,
     * then MP4 and copy. That needs room for the MP4 in app storage as well as the joined tracks;
     * where there isn't (a destination on an SD card, little room inside), the MP4 is written
     * straight into [part]. The MP4 stays until the download is done, so a copy or
     * a save that fails is done again without combining again.
     *
     * Returns a new name and type when the tracks couldn't be remuxed and are kept as they are
     * (one track only): a transport stream is saved as `.ts`.
     */
    private suspend fun assemble(dir: File, layout: StreamLayout, joins: List<JoinedTrack>, part: PartHandle): Pair<String, String>? {
        part.setLength(0)
        val muxed = File(dir, MUXED_FILE)
        if (!muxed.exists()) {
            val joined = joins.flatMap { it.files }
            if (joined.any { !it.exists() }) throw lostJoined(dir, joins)
            if (freeSpace(dir) < joined.sumOf { it.length() } + MUX_HEADROOM_BYTES) return muxStraight(layout, joins, part)
            val tmp = File(dir, "$MUXED_FILE.tmp")
            try {
                RandomAccessFile(tmp, "rw").use { out ->
                    out.setLength(0)
                    val context = currentCoroutineContext()
                    remuxer.mux(joins.map { it.files }, out.fd) { context.ensureActive() }
                    out.fd.sync()
                }
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (e: IOException) {
                tmp.delete()
                diskErrorOf(e)?.let { throw it }
                return keepAsJoined(layout, joins, part, e)
            }
            keepMuxed(dir, tmp, joins)
        }
        copyInto(part, listOf(muxed))
        return null
    }

    /** [made], complete and synced, is the MP4 now: the joined tracks it was made of go. */
    private fun keepMuxed(dir: File, made: File, joins: List<JoinedTrack>) {
        if (!made.renameTo(File(dir, MUXED_FILE))) throw IOException("Couldn't rename ${made.name}")
        // The rename on disk before the joined tracks go: a power cut must leave one or the other.
        syncFolder(dir)
        joins.forEach { track -> track.files.forEach { it.delete() } }
    }

    /**
     * Waits for the MP4 that was made at [location] during the download; false when there is none to
     * use. The joined tracks stay until the download is done.
     */
    private suspend fun finishedLive(dir: File, joins: List<JoinedTrack>, location: String): Boolean {
        val mux = liveMux ?: return false
        if (!mux.await()) return false
        // Repackaging changes a stream's size by a few percent. Far less means that the system
        // stopped reading early without a word: the usual way says why, or gets it right.
        val size = files.partSize(location) ?: return false
        if (size < joins.sumOf { track -> track.files.sumOf { it.length() } } / 2) return false
        combinedMark(dir).writeAtomically("$size $location".toByteArray())
        return true
    }

    /** Says that the MP4 at a place is complete, and how big it is: a save that fails is done again without combining again. */
    private fun combinedMark(dir: File) = File(dir, COMBINED_FILE)

    private fun isCombined(dir: File, location: String): Boolean {
        val size = files.partSize(location) ?: return false
        return size > 0 && runCatching { combinedMark(dir).readText() }.getOrNull() == "$size $location"
    }

    /** The MP4 written straight into [part]: when app storage has no room for it beside the joined tracks. */
    private suspend fun muxStraight(layout: StreamLayout, joins: List<JoinedTrack>, part: PartHandle): Pair<String, String>? {
        try {
            val context = currentCoroutineContext()
            remuxer.mux(joins.map { it.files }, part.fd) { context.ensureActive() }
            part.channel.force(false)
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            diskErrorOf(e)?.let { throw it }
            return keepAsJoined(layout, joins, part, e)
        }
    }

    /**
     * Neither the combined video nor all of its joined tracks are here (a power cut on a file system
     * that kept the deletes but not the rename): every part is fetched again on the next start.
     */
    private fun lostJoined(dir: File, joins: List<JoinedTrack>): TransferException {
        joins.forEach { track ->
            track.done.delete()
            track.files.forEach { it.delete() }
        }
        StreamLayout.forgetComplete(dir)
        return TransferException(DownloadError.UNKNOWN, retryable = false, message = "The video's pieces were lost while it was being put together; a retry downloads them again")
    }

    /** The tracks couldn't be remuxed: one is kept as it was joined rather than lose what was downloaded. */
    private suspend fun keepAsJoined(layout: StreamLayout, joins: List<JoinedTrack>, part: PartHandle, failure: IOException): Pair<String, String>? {
        val only = layout.tracks.singleOrNull() ?: throw TransferException(DownloadError.STREAM_UNSUPPORTED, retryable = false, message = failure.message, cause = failure)
        copyInto(part, joins.single().files)
        if (only.container == StreamContainer.TRANSPORT_STREAM) {
            val base = download.fileName.substringBeforeLast('.', download.fileName)
            return "$base.ts" to only.container.mimeType
        }
        return null
    }

    /** Writes [sources] one after the other into [part], from its start, in large steps. */
    private suspend fun copyInto(part: PartHandle, sources: List<File>) {
        try {
            part.setLength(0)
            var position = 0L
            val context = currentCoroutineContext()
            for (file in sources) {
                FileInputStream(file).channel.use { source -> position += part.channel.appendAll(source, position) { context.ensureActive() } }
            }
            part.channel.force(false)
        } catch (e: IOException) {
            throw diskErrorOf(e) ?: e
        }
    }

    /** A new name and type when the file written at [location] is a WebM (Matroska's magic bytes) but isn't named so. */
    private fun webmName(location: String): Pair<String, String>? {
        val magic = runCatching { files.open(location).use { input -> ByteArray(4).also { input.read(it) } } }.getOrNull() ?: return null
        if (!magic.contentEquals(EBML_MAGIC) || download.fileName.endsWith(".webm", ignoreCase = true)) return null
        val base = download.fileName.substringBeforeLast('.', download.fileName)
        val audio = download.mimeType?.startsWith("audio/") == true
        return "$base.webm" to if (audio) "audio/webm" else "video/webm"
    }

    /**
     * About how big the whole file is: the tracks whose size is known, and for the others what the
     * finished parts weighed against how much of the stream they were.
     */
    private fun refineEstimate() {
        val doneMs = finishedMillis.get()
        val total = totalMillis
        if (total <= 0) {
            if (sizedBytes > 0) estimate = max(bytes.get(), sizedBytes)
            return
        }
        if (doneMs <= 0 || doneMs * 20 < total) return
        estimate = max(bytes.get(), sizedBytes + (finishedBytes.get().toDouble() / doneMs * total).toLong())
    }

    private suspend fun flush() {
        if (!::download.isInitialized) return
        val done = bytes.get()
        val total = estimate
        store.update(id) { it.copy(downloadedBytes = done, totalBytes = total ?: it.totalBytes) }
    }

    companion object {
        /** The fetched subtitles in a stream's folder, until the video is saved (see [SubtitleFetch]). */
        const val SUBTITLES_FILE = "subtitles.vtt"

        /** The remuxed video in a stream's folder, until the download is done (see [assemble]). */
        const val MUXED_FILE = "combined.out"

        /** Its size and place, once it was made in the destination during the download. */
        const val COMBINED_FILE = "combined.at"

        /** The MP4 while 0.9.4 and before made it during the download. */
        const val LIVE_FILE = "combined.live"

        /** Room to spare in app storage beyond the joined tracks' size before the MP4 is made there. */
        private const val MUX_HEADROOM_BYTES = 64L shl 20
        private const val BUFFER_BYTES = 64 * 1024
        private const val MAX_PARALLEL = AppSettings.MAX_STREAM_CONNECTIONS

        /**
         * Fresh links a part may ask for before "expired" is believed. More than one: a link read by
         * another worker a while ago can have run out by the time this part uses it.
         */
        private const val MAX_REFRESHES = 2

        /** Between two rounds of joining what has come in. */
        private const val JOIN_PAUSE_MS = 1_000L

        /** Before a piece the server had no room for asks again. */
        private const val NO_ROOM_PAUSE_MS = 250L

        /** How often a part waits for room, and how often before its link is suspected, when others had to wait too. */
        private const val MAX_TURNED_AWAY = 10
        private const val FIRST_TURNS = 3

        /** How often an answer that would end the download ("not found") is asked for again. */
        private const val MAX_DOUBTS = 3

        /** A part is asked for a second time when it takes this long, and this many times as long as they usually do. */
        private const val HELP_CHECK_MS = 250L
        private const val HELP_AFTER_NANOS = 2_000_000_000L
        private const val HELP_AFTER_TIMES = 3
        private val EBML_MAGIC = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())

        /** Every part of the stream kept in [dir] is on disk: what is left (joining, remuxing) needs no network. */
        fun hasAllParts(dir: File): Boolean = StreamLayout.isComplete(dir)
    }
}
