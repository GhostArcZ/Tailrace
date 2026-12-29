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
import com.tailrace.app.engine.http.executeCancellable
import com.tailrace.app.engine.http.streamSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max
import kotlin.math.min

/**
 * Runs one streaming download (HLS): reads the playlists into a [StreamPlan], fetches the parts a
 * few at a time (decrypting AES-128 ones), joins each track's parts into one file as they arrive
 * ([Joiner]) and remuxes the tracks into the MP4 that the engine then verifies and publishes like
 * any other download.
 *
 * Each finished part is a file in [PartFiles.streamDir], written under a temporary name and
 * renamed when complete, so after a pause, a crash or a restart exactly the parts that exist are
 * done. A joined track is kept until the remux succeeds, so a failure there doesn't cost the
 * download; the pieces go only once the engine has moved the download on. The playlists are read
 * again on every start (their links may be signed and expire); a [Layout] written on the first
 * start says how the parts make up the tracks, and a different one later means the stream
 * changed. Once every part is here it is marked complete, and a start then needs neither playlist
 * nor network. The MP4 is remuxed in the stream's folder and copied into the destination as
 * `<name>.part`.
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

    /** Lets the pieces of big files through as the server has room for them. The many small files of a playlist don't need it. */
    private val gate by lazy { ConnectionGate(download.connections.coerceIn(1, MAX_PARALLEL)) }
    @Volatile private var estimate: Long? = null

    private val live = AtomicInteger(0)
    private val retrying = AtomicInteger(0)
    private val keys = ConcurrentHashMap<String, ByteArray>()

    /** One fetch per key: the parts that need it wait for it rather than each fetching it; other keys don't wait. */
    private val keyLocks = ConcurrentHashMap<String, Mutex>()
    private val retrySignal = RetrySignal()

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
        val layout = Layout.read(dir)?.also {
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
        // The video ends up in the destination as <name>.part (remuxed in app storage, then copied).
        val location = files.prepare(download)
        if (location != download.partLocation) download = store.update(id) { it.copy(partLocation = location) } ?: download
        val (assembled, size) = files.openPart(location).use { part -> assemble(dir, layout, joins, part) to part.channel.size() }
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

    /** Reads the playlists and fetches every part that isn't on disk yet. Returns how the parts make up the tracks, also kept on disk. */
    private suspend fun fetchParts(storedVideo: String, dir: File): Layout {
        // The addresses of the qualities can be signed and expire before the master playlist does.
        val (videoUrl, audioUrl) = loader.refreshed(download.url, storedVideo, download.streamAudioUrl, download.session())
        if (videoUrl != storedVideo || audioUrl != download.streamAudioUrl) {
            download = store.update(id) { it.copy(streamVideoUrl = videoUrl, streamAudioUrl = audioUrl) } ?: download
        }
        dir.mkdirs()
        val whole = planWithRetries(videoUrl, audioUrl)
        val sizes = pieceSizes(dir, whole)
        val plan = whole.inPieces(sizes)
        addresses = Addresses(plan, generation = 0)
        val layout = Layout.of(plan)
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
            withContext(NonCancellable) { flush() }
        }
        currentCoroutineContext().ensureActive()
        fetchSubtitles(dir)
        Layout.markComplete(dir)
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
            download = store.update(id) { it.copy(streamVideoUrl = videoUrl, streamAudioUrl = audioUrl) } ?: download
        }
        val before = Layout.of(stale.plan)
        val plan = planWithRetries(videoUrl, audioUrl).inPieces(PieceSizes.read(files.streamDir(id)).orEmpty())
        val now = Layout.of(plan)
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
        if (File(dir, Layout.FILE).exists() || File(dir, Layout.LEGACY_PLAN).exists()) return emptyMap()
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

    /** The sizes [pieceSizes] found, on disk: a line for each file, with its track, its place there and its size. */
    internal object PieceSizes {
        private const val FILE = "sizes"

        fun read(dir: File): Map<Pair<Int, Int>, Long>? {
            val file = File(dir, FILE).takeIf { it.exists() } ?: return null
            return file.readLines().mapNotNull { line ->
                val n = line.split(' ').mapNotNull { it.toLongOrNull() }
                if (n.size == 3) (n[0].toInt() to n[1].toInt()) to n[2] else null
            }.toMap()
        }

        fun write(dir: File, sizes: Map<Pair<Int, Int>, Long>) {
            val tmp = File(dir, "$FILE.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(sizes.entries.joinToString("\n") { (at, size) -> "${at.first} ${at.second} $size" }.toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(File(dir, FILE))) throw IOException("Couldn't rename ${tmp.name}")
        }
    }

    private fun joinsOf(dir: File, layout: Layout) =
        layout.tracks.mapIndexed { k, track -> Joined(File(dir, "t$k.done"), track.groupSizes.indices.map { g -> File(dir, "t$k-g$g.join") }) }

    /**
     * What joining and remuxing need to know of the plan: per track, how its parts are packed,
     * whether an init part comes first, and how many parts each run of one timeline has. Written
     * on the first start (a different one later means the stream changed) and marked complete
     * once every part is on disk, so that the rest can be done again without the playlists.
     */
    internal data class Layout(val tracks: List<TrackLayout>) {
        fun write(dir: File) {
            val tmp = File(dir, "$FILE.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(tracks.joinToString("\n") { t -> "${t.container.name} ${if (t.hasInit) 1 else 0} ${t.groupSizes.joinToString(",")}" }.toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(File(dir, FILE))) throw IOException("Couldn't rename ${tmp.name}")
        }

        companion object {
            const val FILE = "layout"
            private const val COMPLETE = "complete"

            /** Early versions wrote the part counts here on the first start, and the layout only once every part was in. */
            const val LEGACY_PLAN = "plan"

            fun of(plan: StreamPlan) = Layout(plan.tracks.map { t -> TrackLayout(t.container, t.init != null, t.groups().map { it.size }) })

            /** Every part is on disk. */
            fun isComplete(dir: File): Boolean =
                File(dir, COMPLETE).exists() || (File(dir, LEGACY_PLAN).exists() && File(dir, FILE).exists())

            /** The parts on disk aren't all there after all: the next start fetches them. */
            fun forgetComplete(dir: File) {
                File(dir, COMPLETE).delete()
                File(dir, LEGACY_PLAN).delete()
            }

            fun markComplete(dir: File) {
                val marker = File(dir, COMPLETE)
                if (!marker.createNewFile() && !marker.exists()) throw IOException("Couldn't mark the parts complete")
            }

            /** Null when not every part is here yet, or the layout can't be read. */
            fun read(dir: File): Layout? = if (isComplete(dir)) load(dir) else null

            /** The layout written on the first start, complete or not; null when there is none or it can't be read. */
            fun load(dir: File): Layout? {
                val file = File(dir, FILE)
                if (!file.exists()) return null
                val tracks = file.readLines().filter { it.isNotBlank() }.map { line ->
                    val (container, init, groups) = line.split(' ').takeIf { it.size == 3 } ?: return null
                    TrackLayout(
                        container = StreamContainer.entries.firstOrNull { it.name == container } ?: return null,
                        hasInit = init == "1",
                        groupSizes = groups.split(',').map { it.toIntOrNull()?.takeIf { n -> n > 0 } ?: return null },
                    )
                }
                return Layout(tracks).takeIf { tracks.isNotEmpty() }
            }
        }
    }

    internal data class TrackLayout(val container: StreamContainer, val hasInit: Boolean, val groupSizes: List<Int>) {
        val fetchCount: Int get() = (if (hasInit) 1 else 0) + groupSizes.sum()
    }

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

    /** A track's parts joined, one file per run of the same timeline; [done] says all of them are complete. */
    private class Joined(val done: File, val files: List<File>)

    private fun refusal(reason: StreamRefusal) = when (reason) {
        StreamRefusal.LIVE -> TransferException(DownloadError.STREAM_LIVE, retryable = false)
        StreamRefusal.PROTECTED -> TransferException(DownloadError.STREAM_PROTECTED, retryable = false)
        StreamRefusal.UNSUPPORTED -> TransferException(DownloadError.STREAM_UNSUPPORTED, retryable = false)
    }

    /** The layout is written on the first start: a different one later means a different stream. */
    private fun checkSameStream(dir: File, plan: StreamPlan, layout: Layout) {
        val legacy = File(dir, Layout.LEGACY_PLAN)
        if (legacy.exists()) {
            // Started by an early version, which kept only the part counts.
            val counts = plan.tracks.joinToString(",") { it.fetches.size.toString() }
            if (legacy.readText() != counts) throw changed("${legacy.readText()} parts before, $counts now")
            // The old marker goes first: with both on disk the parts would count as all there.
            if (!legacy.delete()) throw IOException("Couldn't remove ${legacy.name}")
            layout.write(dir)
            return
        }
        val stored = Layout.load(dir)
        when {
            stored == null -> layout.write(dir)
            stored != layout -> throw changed("${stored.tracks.sumOf { it.fetchCount }} parts before, ${layout.tracks.sumOf { it.fetchCount }} now")
        }
    }

    private fun changed(detail: String) =
        TransferException(DownloadError.FILE_CHANGED, retryable = false, message = "The stream's playlist changed: $detail")

    /** What is already on disk counts as downloaded. */
    private fun countFinished(dir: File, plan: StreamPlan, joiners: List<Joiner>) {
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

    private fun partFile(dir: File, track: Int, index: Int) = File(dir, "t$track-$index.seg")

    /**
     * Fetches every part that isn't on disk yet. A few workers take the next part from one queue,
     * so parts start in playlist order (the start of the video arrives first) however many run.
     * Meanwhile the parts that are in are joined (see [Joiner]), so that little of it is left once
     * the last part is here.
     */
    private suspend fun fetchAll(dir: File, plan: StreamPlan, joiners: List<Joiner>) {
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
                    muxLive(dir, joiners)
                    // Each time costs a few syncs, whatever it joins: small parts that come in quickly are joined by the second.
                    withTimeoutOrNull(JOIN_PAUSE_MS) { allIn.await() }
                }
            }
            coroutineScope {
                repeat(download.connections.coerceIn(1, MAX_PARALLEL)) {
                    launch {
                        live.incrementAndGet()
                        try {
                            for ((k, j) in queue) {
                                fetchPart(dir, k, j) { arrived.trySend(Unit) }
                                arrived.trySend(Unit)
                            }
                        } finally {
                            live.decrementAndGet()
                            // Remaining workers may all be waiting on a retry now.
                            if (live.get() > 0 && retrying.get() >= live.get()) onConnecting()
                        }
                    }
                }
            }
            allIn.complete(Unit)
            arrived.close()
            joining.join()
        }
    }

    /**
     * Starts the [LiveMux] once something is joined and there is room for the MP4 beside the tracks,
     * and gives it up when the room runs short: the parts need it more. Called by the coroutine that joins.
     */
    private suspend fun muxLive(dir: File, joiners: List<Joiner>) {
        val mux = liveMux
        if (mux == null && (liveSettled || joiners.none { it.joinedBytes > 0 })) return
        if (mux != null && mux.isOver) return
        val total = estimate ?: return
        // What is still to come, and as much of the MP4 as isn't written.
        val needed = (total - bytes.get()).coerceAtLeast(0) + (total - File(dir, LIVE_FILE).length()).coerceAtLeast(0) + MUX_HEADROOM_BYTES
        if (freeSpace(dir) < needed) {
            if (mux != null) {
                mux.stop()
                liveMux = null
                liveSettled = true
            }
            return
        }
        if (mux != null) return
        val started = LiveMux.start(remuxer, File(dir, LIVE_FILE), joiners.map { it.names() }) ?: return
        liveSettled = true
        liveMux = started
        joiners.forEach { it.report() }
    }

    /**
     * One part, with the same silent retries as a segment of a file. When its link has expired it is
     * tried again with a fresh one (see [refreshAddresses]). [onSwept]: other parts came in with it
     * (see [sweep]).
     */
    private suspend fun fetchPart(dir: File, track: Int, index: Int, onSwept: () -> Unit) {
        val tmp = File(dir, "t$track-$index.tmp")
        var retries = 0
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
                if (piece) gate.enter()
                val failure = try {
                    val size = fetchInto(
                        part,
                        tmp,
                        onAccepted = {
                            accepted = true
                            if (piece) gate.accepted()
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
                    if (!keep(dir, track, index, part, tmp, size)) bytes.addAndGet(-counted)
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
                    TransferException(DownloadError.CONNECTION_LOST, retryable = true, message = describe(e), cause = e)
                } finally {
                    if (piece) gate.leave(accepted)
                }
                if (swept) retries = 0
                // Further than before means this problem is over and the next gets its own tries. A
                // server that cuts the part off at the same place every time gets no further: the
                // tries run out and the download fails, instead of fetching the part for ever.
                if (counted > furthest) {
                    furthest = counted
                    retries = 0
                }
                // Refused with a link just read as well: it isn't the link's age, and asking on won't help.
                val expired = failure.error == DownloadError.LINK_EXPIRED && refreshes < MAX_REFRESHES
                // Turned away while other pieces are being served, and not for the link's age: the
                // server has no more room. It waits for a slot instead of using up its tries.
                val noRoom = piece && !accepted && !expired && (failure.retryable || failure.error == DownloadError.LINK_EXPIRED)
                if (noRoom && gate.serverRefused()) {
                    waitBeforeRetry(NO_ROOM_PAUSE_MS, since)
                    continue
                }
                if (!expired && !retry.shouldRetry(retries, failure)) throw failure
                if (!waiting) {
                    waiting = true
                    if (retrying.incrementAndGet() >= live.get()) onConnecting()
                }
                if (expired) {
                    refreshes++
                    refreshAddresses(current)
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

    /** Puts a fetched part in its place. False when it got there another way meanwhile: [tmp] isn't needed. */
    private fun keep(dir: File, track: Int, index: Int, part: StreamPart, tmp: File, size: Long): Boolean {
        val at = track to index
        if (!have.add(at)) return false
        if (!tmp.renameTo(partFile(dir, track, index))) {
            have.remove(at)
            throw IOException("Couldn't rename ${tmp.name}")
        }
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
            val tmp = File(dir, "t$track-$j.sweep")
            var counted = 0L
            var kept = false
            try {
                skip(source, offset - position)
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
        val cipher = part.key?.let { cipherFor(it, part.sequence) }
        return execute(request.build()) { response ->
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
            if (offset != null && ranged && code == 200) skip(source, offset)
            write(source, target, cipher, if (ranged) length else null, onBytes)
        }
    }

    /** Runs [request] and hands its response to [read]; a pause or cancel stops the call at once, wherever it is. */
    private suspend fun <T> execute(request: Request, read: suspend (Response) -> T): T = client.executeCancellable(request, read = read)

    private suspend fun write(source: BurstReader, target: File, cipher: Cipher?, limit: Long?, onBytes: (Long) -> Unit): Long {
        val context = currentCoroutineContext()
        val buffer = ByteBuffer.allocate(BUFFER_BYTES)
        // Room for a block that was held back as well.
        val plain = cipher?.let { ByteArray(BUFFER_BYTES + 2 * it.blockSize) }
        var received = 0L
        FileOutputStream(target).use { out ->
            try {
                while (limit == null || received < limit) {
                    context.ensureActive()
                    val n = source.read(buffer.upTo(if (limit == null) Long.MAX_VALUE else limit - received))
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
                out.flush()
                out.fd.sync()
            } catch (e: IOException) {
                throw asDiskError(e) ?: e
            }
        }
        return target.length()
    }

    /** Emptied, to be filled with [count] bytes at most, or fewer under a speed cap. */
    private fun ByteBuffer.upTo(count: Long): ByteBuffer {
        clear()
        limit(min((limiter?.chunkSize(capacity()) ?: capacity()).toLong(), count).toInt())
        return this
    }

    private suspend fun skip(source: BurstReader, count: Long) {
        var left = count
        val sink = ByteBuffer.allocate(BUFFER_BYTES)
        while (left > 0) {
            currentCoroutineContext().ensureActive()
            val n = source.read(sink.upTo(left))
            if (n < 0) throw IOException("connection closed while skipping")
            limiter?.acquire(n)
            left -= n
        }
    }

    /** The AES-128 CBC cipher of a part: its key (fetched once) and its IV (given, or the sequence number). */
    private suspend fun cipherFor(key: StreamKey, sequence: Long): Cipher {
        val bytes = keys[key.url] ?: keyLocks.getOrPut(key.url) { Mutex() }.withLock { keys[key.url] ?: fetchKey(key.url).also { keys[key.url] = it } }
        val iv = key.iv ?: ByteArray(16).also { iv ->
            var n = sequence
            for (i in 15 downTo 8) {
                iv[i] = (n and 0xff).toByte()
                n = n shr 8
            }
        }
        return Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(bytes, "AES"), IvParameterSpec(iv)) }
    }

    private suspend fun fetchKey(url: String): ByteArray =
        execute(Request.Builder().url(url).streamSession(download.session()).build()) { response ->
            if (!response.isSuccessful) {
                throw RetryPolicy.forStatus(response.code) ?: TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP ${response.code} for the key")
            }
            // At most one byte more than a key is read: a page sent instead of a key is no reason to fill the memory.
            val source = response.body.source()
            source.request(KEY_BYTES + 1L)
            val size = source.buffer.size
            if (size != KEY_BYTES.toLong()) {
                val got = if (size > KEY_BYTES) "more than $KEY_BYTES" else "$size"
                throw TransferException(DownloadError.STREAM_UNSUPPORTED, retryable = false, message = "The key is $got bytes, not $KEY_BYTES")
            }
            source.buffer.readByteArray()
        }

    private fun joinersOf(dir: File, layout: Layout, joins: List<Joined>) =
        layout.tracks.mapIndexed { k, track -> Joiner(dir, k, track, joins[k]) }

    /**
     * Joins one track's parts, in order, into one file per run of the same timeline (one, unless
     * the stream has discontinuities), while the download goes on: whatever has come in without a
     * gap before it is appended, so little is left to do once the last part is here. A fragmented
     * MP4 gets its init part at the start of every file.
     *
     * A run being written is `t<k>-g<n>.join.tmp`, renamed to its [Joined.files] entry once
     * complete. How far the joining got is kept in `t<k>.joined` ("next part, bytes of the run
     * being written"), written only once those bytes are on disk; a part is deleted only after
     * that. So a start after a crash cuts the run being written back to what the record says and
     * goes on from there, and a part counts as downloaded if it is on disk or before the next one
     * to join. One that finds the record and the files disagree joins the track from the start
     * again, and the parts it has lost are fetched again. Used by one coroutine at a time.
     */
    private inner class Joiner(private val dir: File, private val k: Int, private val track: TrackLayout, private val joined: Joined) {
        private val first = if (track.hasInit) 1 else 0
        private val end = track.fetchCount

        /** Where each run's parts start, then the end of the last one. */
        private val starts = track.groupSizes.runningFold(first) { at, count -> at + count }
        private val record = File(dir, "t$k.joined")

        /** The next part to append. */
        private var next = first

        /** Bytes of the run being written that are known to be on disk. */
        private var kept = 0L

        val done: Boolean get() = joined.done.exists()

        /** Counted in [joinedBytes]: the init part too, once a run holds a copy of it. */
        fun isCounted(index: Int) = isJoined(index) || track.hasInit && index == 0 && joinedBytes > 0

        /** Joined, and no longer kept as a part of its own. The init part never is: every run starts with it. */
        fun isJoined(index: Int) = done && index >= first || index in first until next

        /** What the joined runs weigh, the one being written included. */
        val joinedBytes: Long
            get() = if (done) joined.files.sumOf { it.length() } else (0 until runsBefore(next)).sumOf { joined.files[it].length() } + kept

        init {
            if (!done) recover()
        }

        /** The names each run's file has while it is written, and after. */
        fun names(): List<Array<File>> = joined.files.mapIndexed { run, file -> arrayOf(tmpOf(run), file) }

        /** Tells the [LiveMux] how far this track is. */
        fun report() {
            val mux = liveMux ?: return
            val current = if (done) joined.files.size else runsBefore(next)
            joined.files.forEachIndexed { run, file ->
                if (run < current) mux.grew(k, run, file.length(), complete = true) else if (run == current && kept > 0) mux.grew(k, run, kept, complete = false)
            }
        }

        /** The run [index] belongs to; the number of runs for the end. */
        private fun runsBefore(index: Int) = if (index >= end) track.groupSizes.size else starts.indexOfLast { it <= index }

        private fun tmpOf(run: Int) = File(dir, "t$k-g$run.join.tmp")

        private fun recover() {
            val saved = runCatching { record.readText().trim().split(' ').map { it.toLong() } }.getOrNull()
            if (saved == null || saved.size != 2 || saved[0] < first || saved[0] > end || saved[1] < 0) return startOver()
            val (savedNext, savedLength) = saved
            val run = runsBefore(savedNext.toInt())
            // Every run before is complete; the last one may not have been renamed yet.
            for (r in 0 until run) {
                val tmp = tmpOf(r)
                // One that can't be renamed (or is missing) is joined again, its parts fetched again.
                if (tmp.exists() && !tmp.renameTo(joined.files[r])) return startOver()
                if (!joined.files[r].exists()) return startOver()
            }
            if (run < track.groupSizes.size) {
                val tmp = tmpOf(run)
                val size = if (tmp.exists()) tmp.length() else 0L
                if (size < savedLength) return startOver()
                if (size > savedLength) RandomAccessFile(tmp, "rw").use { it.setLength(savedLength) }
            }
            next = savedNext.toInt()
            kept = savedLength
            // Joined before the app stopped, and not deleted yet.
            for (j in first until next) partFile(dir, k, j).delete()
        }

        private fun startOver() {
            record.delete()
            joined.files.indices.forEach { tmpOf(it).delete() }
            joined.files.forEach { it.delete() }
            next = first
            kept = 0L
        }

        /** Appends every part that is here and has none missing before it. */
        suspend fun drain() {
            if (done) return
            var out: FileChannel? = null
            var written = kept
            val appended = ArrayList<Int>()
            try {
                while (next < end) {
                    currentCoroutineContext().ensureActive()
                    val part = partFile(dir, k, next)
                    val run = runsBefore(next)
                    // A run's first part comes after the init part, which every run starts with.
                    val runStart = track.hasInit && next == starts[run]
                    if (!part.exists() || runStart && !partFile(dir, k, 0).exists()) break
                    val channel = out ?: RandomAccessFile(tmpOf(run), "rw").channel.also {
                        it.truncate(kept)
                        it.position(kept)
                        out = it
                    }
                    if (runStart) written += append(partFile(dir, k, 0), channel)
                    // Bare sound: the tag each part starts with would end the sound for whoever reads it (see [PackedAudio]).
                    written += append(part, channel, skip = if (track.hasInit || next == starts[run]) 0 else tagLength(part))
                    appended += next
                    next++
                    if (next == starts[run + 1]) {
                        if (track.container == StreamContainer.TRANSPORT_STREAM) endLastPicture(run, channel)
                        // The run is complete: it becomes a joined file, and the next run starts empty.
                        channel.force(false)
                        channel.close()
                        out = null
                        save(next, 0L)
                        kept = 0L
                        written = 0L
                        if (!tmpOf(run).renameTo(joined.files[run])) throw IOException("Couldn't rename ${tmpOf(run).name}")
                        appended.forEach { partFile(dir, k, it).delete() }
                        appended.clear()
                    }
                }
                out?.let { channel ->
                    if (appended.isNotEmpty()) {
                        channel.force(false)
                        save(next, written)
                        kept = written
                        appended.forEach { partFile(dir, k, it).delete() }
                    }
                }
            } catch (e: IOException) {
                throw asDiskError(e) ?: e
            } finally {
                out?.close()
            }
            if (next == end) {
                if (!joined.done.createNewFile() && !joined.done.exists()) throw IOException("Couldn't mark ${joined.done.name}")
                if (track.hasInit) partFile(dir, k, 0).delete()
                record.delete()
            }
            report()
        }

        /** Joins what is left; every part has to be here. */
        suspend fun finish() {
            drain()
            if (!done) {
                // Lost from the stream's folder: the next start fetches what is missing.
                Layout.forgetComplete(dir)
                throw IOException("Part ${next - first + 1} of track ${k + 1} is missing")
            }
        }

        /** So that the last picture isn't lost: see [TransportTail]. */
        private fun endLastPicture(run: Int, out: FileChannel) {
            val size = out.position()
            RandomAccessFile(tmpOf(run), "r").use { file ->
                fun read(from: Long, bytes: Long) = ByteArray(minOf(bytes, size - from).toInt()).also {
                    file.seek(from)
                    file.readFully(it)
                }
                val end = minOf(size, TransportTail.END_BYTES.toLong())
                TransportTail.of(read(0, TransportTail.HEAD_BYTES.toLong()), read(size - end, end))
            }?.let { tail ->
                val bytes = ByteBuffer.wrap(tail)
                while (bytes.hasRemaining()) out.write(bytes)
            }
        }

        private fun tagLength(part: File): Long = FileInputStream(part).use { source ->
            val head = ByteArray(TAG_HEADER_BYTES)
            var n = 0
            while (n < head.size) n += source.read(head, n, head.size - n).also { if (it < 0) return 0 }
            PackedAudio.tagLength(head)
        }

        /** Appends [part] but for its first [skip] bytes. Returns how much that was. */
        private fun append(part: File, out: FileChannel, skip: Long = 0): Long = FileInputStream(part).channel.use { source ->
            val size = source.size()
            var copied = minOf(skip, size)
            while (copied < size) {
                val n = source.transferTo(copied, size - copied, out)
                if (n <= 0) throw IOException("Couldn't copy ${part.name}")
                copied += n
            }
            size - minOf(skip, size)
        }

        private fun save(nextPart: Int, length: Long) {
            val tmp = File(dir, "t$k.joined.tmp")
            FileOutputStream(tmp).use { out ->
                out.write("$nextPart $length".toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(record)) throw IOException("Couldn't rename ${tmp.name}")
            // The rename itself on disk before any part is deleted (a power cut could otherwise
            // keep an older record with the parts gone, and the track would be fetched again).
            syncFolder(dir)
        }
    }

    /**
     * Puts the renames and deletes in [dir] on disk. Not every file system lets a folder be opened
     * for this; then it is left to the system, as before.
     */
    private fun syncFolder(dir: File) {
        runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
    }

    /**
     * Writes [part] from the joined tracks. They are remuxed into [MUXED_FILE] in the stream's folder
     * first and that is copied into [part] in one go: the muxer writes a little at a time, and into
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
    private suspend fun assemble(dir: File, layout: Layout, joins: List<Joined>, part: PartHandle): Pair<String, String>? {
        part.setLength(0)
        val muxed = File(dir, MUXED_FILE)
        if (!muxed.exists()) {
            val joined = joins.flatMap { it.files }
            if (joined.any { !it.exists() }) throw lostJoined(dir, joins)
            if (finishedLive(dir, joined)) {
                keepMuxed(dir, File(dir, LIVE_FILE), joins)
                copyInto(part, listOf(muxed))
                return null
            }
            if (freeSpace(dir) < joined.sumOf { it.length() } + MUX_HEADROOM_BYTES) return muxStraight(layout, joins, part)
            val tmp = File(dir, "$MUXED_FILE.tmp")
            try {
                RandomAccessFile(tmp, "rw").use { out ->
                    out.setLength(0)
                    // The remux can't be stopped part-way: a pause is seen just before and just after it.
                    currentCoroutineContext().ensureActive()
                    remuxer.mux(joins.map { it.files }, out.fd)
                    currentCoroutineContext().ensureActive()
                    out.fd.sync()
                }
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (e: IOException) {
                tmp.delete()
                asDiskError(e)?.let { throw it }
                return keepAsJoined(layout, joins, part, e)
            }
            keepMuxed(dir, tmp, joins)
        }
        copyInto(part, listOf(muxed))
        return null
    }

    /** [made], complete and synced, is the MP4 now: the joined tracks it was made of go. */
    private fun keepMuxed(dir: File, made: File, joins: List<Joined>) {
        if (!made.renameTo(File(dir, MUXED_FILE))) throw IOException("Couldn't rename ${made.name}")
        // The rename on disk before the joined tracks go: a power cut must leave one or the other.
        syncFolder(dir)
        joins.forEach { track -> track.files.forEach { it.delete() } }
    }

    /** Waits for the MP4 that was made during the download; false when there is none to use. */
    private suspend fun finishedLive(dir: File, joined: List<File>): Boolean {
        val mux = liveMux ?: return false
        if (!mux.await()) return false
        // Repackaging changes a stream's size by a few percent. Far less means that the system
        // stopped reading early without a word: the usual way says why, or gets it right.
        val made = File(dir, LIVE_FILE)
        if (made.length() >= joined.sumOf { it.length() } / 2) return true
        made.delete()
        return false
    }

    /** The MP4 written straight into [part]: when app storage has no room for it beside the joined tracks. */
    private suspend fun muxStraight(layout: Layout, joins: List<Joined>, part: PartHandle): Pair<String, String>? {
        try {
            currentCoroutineContext().ensureActive()
            remuxer.mux(joins.map { it.files }, part.fd)
            part.channel.force(false)
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            asDiskError(e)?.let { throw it }
            return keepAsJoined(layout, joins, part, e)
        }
    }

    /**
     * Neither the combined video nor all of its joined tracks are here (a power cut on a file system
     * that kept the deletes but not the rename): every part is fetched again on the next start.
     */
    private fun lostJoined(dir: File, joins: List<Joined>): TransferException {
        joins.forEach { track ->
            track.done.delete()
            track.files.forEach { it.delete() }
        }
        Layout.forgetComplete(dir)
        return TransferException(DownloadError.UNKNOWN, retryable = false, message = "The video's pieces were lost while it was being put together; a retry downloads them again")
    }

    /** The tracks couldn't be remuxed: one is kept as it was joined rather than lose what was downloaded. */
    private suspend fun keepAsJoined(layout: Layout, joins: List<Joined>, part: PartHandle, failure: IOException): Pair<String, String>? {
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
            throw asDiskError(e) ?: e
        }
    }

    /**
     * The chosen subtitles, fetched into the stream's folder as one WebVTT file ([SUBTITLES_FILE]);
     * [com.tailrace.app.engine.Finisher] saves them beside the video once the video has its final
     * name, which can differ from the one asked for ("video (1).mp4"). Fetched once: a later start
     * finds them there. HLS gives them as a playlist of WebVTT pieces, joined here; DASH as one
     * file. Which of the two is told by the answer (`#EXTM3U`), not by the address, which often
     * says nothing. Subtitles that can't be had don't fail the video: it is saved without them.
     */
    private suspend fun fetchSubtitles(dir: File) {
        val stored = download.subtitleUrl ?: return
        if (download.subtitlePath != null) return
        val target = File(dir, SUBTITLES_FILE)
        if (target.exists()) return
        // The video's links ran out on the way, so theirs, from the same playlist, will have too.
        val url = if (addresses.generation > 0) freshSubtitleUrl(stored) else stored
        val text = try {
            val pieces = if (StreamAddress.isDashSubtitle(url)) {
                val parts = loader.dashSubtitleParts(url, download.session()) ?: return
                Subtitles.pieces(parts, fetchSubtitleParts(parts) ?: return)
            } else {
                val (first, finalUrl) = fetchTextWithRetries(url, maxBytes = Subtitles.MAX_BYTES.toLong()) ?: return
                val body = first.removePrefix("\uFEFF")
                if (body.trimStart().startsWith("#EXTM3U")) {
                    val media = HlsParser.parse(body, finalUrl) as? HlsPlaylist.Media ?: return
                    // Subtitles packed in an MP4 have an init part, and can't be made a text file.
                    if (media.init != null) return
                    Subtitles.pieces(media.parts, fetchSubtitleParts(media.parts) ?: return)
                } else {
                    listOf(Subtitles.Piece(first))
                }
            }
            Subtitles.join(pieces) ?: return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        runCatching {
            val temp = File(dir, "$SUBTITLES_FILE.tmp")
            temp.writeText(text)
            if (!temp.renameTo(target)) temp.delete()
        }
    }

    /** The subtitles' current address, from the master playlist; [stored] when that isn't possible. */
    private suspend fun freshSubtitleUrl(stored: String): String {
        if (StreamAddress.isDashSubtitle(stored) || StreamAddress.isDashQuality(download.streamVideoUrl.orEmpty())) return stored
        return try {
            readWithRetries(SUBTITLE_MAX_RETRIES) { loader.currentSubtitle(download.url, stored, download.subtitleLanguage, download.session()) } ?: stored
        } catch (e: TransferException) {
            stored
        }
    }

    /** Fetches HLS WebVTT segments in parallel with bounded concurrency, retries, decryption, and a cumulative byte cap. */
    private suspend fun fetchSubtitleParts(parts: List<StreamPart>): List<String>? {
        if (parts.isEmpty()) return emptyList()
        val results = arrayOfNulls<String>(parts.size)
        val totalBytes = AtomicLong(0L)
        val aborted = AtomicBoolean(false)
        val queue = Channel<Pair<Int, StreamPart>>(parts.size)
        parts.forEachIndexed { index, part -> queue.trySend(index to part) }
        queue.close()
        coroutineScope {
            val workers = minOf(download.connections.coerceIn(1, MAX_PARALLEL), parts.size)
            repeat(workers) {
                launch {
                    for ((index, part) in queue) {
                        if (aborted.get()) return@launch
                        val remaining = (Subtitles.MAX_BYTES - totalBytes.get()).coerceAtLeast(0L)
                        if (remaining <= 0L) {
                            aborted.set(true)
                            return@launch
                        }
                        val piece = fetchSubtitlePartWithRetries(part, remaining)
                        if (piece == null || totalBytes.addAndGet(piece.length.toLong()) > Subtitles.MAX_BYTES) {
                            aborted.set(true)
                            return@launch
                        }
                        results[index] = piece
                    }
                }
            }
        }
        if (aborted.get()) return null
        return results.map { it ?: return null }
    }

    private suspend fun fetchSubtitlePartWithRetries(part: StreamPart, maxBytes: Long): String? {
        var retries = 0
        while (true) {
            val since = retrySignal.mark()
            val failure = try {
                return fetchSubtitlePart(part, maxBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TransferException) {
                if (!e.retryable) return null
                e
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                TransferException(DownloadError.CONNECTION_LOST, retryable = true, message = describe(e), cause = e)
            }
            if (!retry.shouldRetry(retries, failure) || retries >= SUBTITLE_MAX_RETRIES) return null
            waitBeforeRetry(retry.delayMs(retries, failure), since)
            retries++
        }
    }

    private suspend fun fetchSubtitlePart(part: StreamPart, maxBytes: Long): String? {
        val request = Request.Builder().url(part.url).header(HttpProber.ACCEPT_ENCODING, HttpProber.IDENTITY).streamSession(download.session())
        val offset = part.offset
        val length = part.length
        val ranged = offset != null && length != null
        if (offset != null && length != null) request.header(HttpProber.RANGE, HttpHeaders.rangeHeader(offset, offset + length - 1))
        val cipher = part.key?.let { cipherFor(it, part.sequence) }
        return execute(request.build()) { response ->
            val code = response.code
            if (code != 200 && code != 206) {
                throw RetryPolicy.forStatus(code, HttpHeaders.retryAfterOf(response))
                    ?: TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP $code")
            }
            val source = BurstReader(response.body.source())
            if (offset != null && ranged && code == 200) skip(source, offset)
            val cap = minOf(maxBytes, length ?: maxBytes)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteBuffer.allocate(16 * 1024)
            var left = length ?: Long.MAX_VALUE
            while (left > 0) {
                val n = source.read(buffer.upTo(left))
                if (n < 0) break
                left -= n
                // Null for less than a block: it comes with the bytes after it.
                val data = if (cipher == null) buffer.array() else cipher.update(buffer.array(), 0, n) ?: continue
                val count = if (cipher == null) n else data.size
                if (out.size() + count > cap) return@execute null
                out.write(data, 0, count)
            }
            if (cipher != null) {
                val tail = cipher.doFinal()
                if (out.size() + tail.size > cap) return@execute null
                out.write(tail)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    private suspend fun fetchTextWithRetries(url: String, maxBytes: Long): Pair<String, String>? {
        var retries = 0
        while (true) {
            val since = retrySignal.mark()
            val failure = try {
                return fetchText(url, maxBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TransferException) {
                if (!e.retryable) return null
                e
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                TransferException(DownloadError.CONNECTION_LOST, retryable = true, message = describe(e), cause = e)
            }
            if (!retry.shouldRetry(retries, failure) || retries >= SUBTITLE_MAX_RETRIES) return null
            waitBeforeRetry(retry.delayMs(retries, failure), since)
            retries++
        }
    }

    /** The text at [url] and the address it came from after redirects (pieces of a playlist are relative to it). */
    private suspend fun fetchText(url: String, maxBytes: Long = Subtitles.MAX_BYTES.toLong()): Pair<String, String>? =
        execute(Request.Builder().url(url).streamSession(download.session()).build()) { response ->
            if (!response.isSuccessful) {
                throw RetryPolicy.forStatus(response.code, HttpHeaders.retryAfterOf(response))
                    ?: TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP ${response.code}")
            }
            val source = response.body.source()
            if (source.request(maxBytes + 1L)) return@execute null
            source.buffer.readUtf8() to response.request.url.toString()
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

    private fun asDiskError(e: IOException): TransferException? {
        val full = com.tailrace.app.engine.DiskErrors.isOutOfSpace(e)
        return if (full) TransferException(DownloadError.STORAGE_FULL, retryable = false, message = e.message, cause = e) else null
    }

    private fun describe(e: IOException): String = e.message?.let { "${e.javaClass.simpleName}: $it" } ?: e.javaClass.simpleName

    companion object {
        /** The fetched subtitles in a stream's folder, until the video is saved (see [fetchSubtitles]). */
        const val SUBTITLES_FILE = "subtitles.vtt"

        /** The remuxed video in a stream's folder, until the download is done (see [assemble]). */
        const val MUXED_FILE = "combined.out"

        /** The MP4 while it is made during the download. */
        const val LIVE_FILE = "combined.live"

        /** Room to spare in app storage beyond the joined tracks' size before the MP4 is made there. */
        private const val MUX_HEADROOM_BYTES = 64L shl 20
        private const val BUFFER_BYTES = 64 * 1024
        private const val MAX_PARALLEL = AppSettings.MAX_STREAM_CONNECTIONS
        private const val SUBTITLE_MAX_RETRIES = 3

        /**
         * Fresh links a part may ask for before "expired" is believed. More than one: a link read by
         * another worker a while ago can have run out by the time this part uses it.
         */
        private const val MAX_REFRESHES = 2

        /** Enough of a part to see whether it begins with a tag. */
        private const val TAG_HEADER_BYTES = 10

        /** Between two rounds of joining what has come in. */
        private const val JOIN_PAUSE_MS = 1_000L

        /** Before a piece the server had no room for asks again. */
        private const val NO_ROOM_PAUSE_MS = 250L
        private const val KEY_BYTES = 16
        private val EBML_MAGIC = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())

        /** Every part of the stream kept in [dir] is on disk: what is left (joining, remuxing) needs no network. */
        fun hasAllParts(dir: File): Boolean = Layout.isComplete(dir)
    }
}
