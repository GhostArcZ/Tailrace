package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.LinkHistoryEntity
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.domain.model.LinkReason
import com.tailrace.app.engine.hash.FileHasher
import com.tailrace.app.engine.stream.StreamLoader
import com.tailrace.app.engine.stream.Remuxer
import com.tailrace.app.engine.stream.StreamTask
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.engine.hash.HashInput
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.http.withSeparateConnections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** In-memory figures for a running download, refreshed every second. */
data class LiveStats(
    val bytesPerSecond: Long,
    val etaSeconds: Long?,
    val downloadedBytes: Long,
    /** A torrent's upload speed to its peers. */
    val uploadBytesPerSecond: Long = 0,
    /**
     * A torrent's size to download, from the same moment as [downloadedBytes]: the screens divide
     * one by the other, and the saved total can be from a different moment than the live count.
     */
    val totalBytes: Long? = null,
    /** How far each connection is, from the same moment too: what is saved is some seconds old. */
    val segments: List<com.tailrace.app.domain.model.SegmentProgress>? = null,
    /** Its speeds of the last minute, a second apart, oldest first. */
    val recentSpeeds: List<Long> = emptyList(),
)

/**
 * The download queue. Reconciles the stored downloads with what is actually running whenever
 * downloads, connectivity or settings change: stops tasks that were paused or removed, parks
 * downloads that lack the network they need, and starts queued ones up to the simultaneous
 * limit. Background hosts are requested whenever work is pending (see "Background work" in ARCHITECTURE.md).
 */
@Singleton
class DownloadEngine @Inject constructor(
    private val store: DownloadStore,
    private val client: OkHttpClient,
    private val prober: HttpProber,
    private val files: PartFiles,
    private val network: NetworkMonitor,
    private val config: EngineConfig,
    private val host: TransferHost,
    private val scheduler: StartScheduler,
    private val time: TimeSource,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val loader: StreamLoader = StreamLoader(client),
    private val remuxer: Remuxer = Remuxer { _, _ -> throw java.io.IOException("No remuxer") },
    /** What runs once a download is complete (unpacking an archive); nothing when not given (tests). */
    private val completion: CompletionActions = CompletionActions { },
    /** The battery, for the rules in Settings; always charging when not given (tests). */
    private val power: PowerMonitor = object : PowerMonitor {
        override val state: StateFlow<PowerState> = MutableStateFlow(PowerState.Plugged)
    },
    /** Where torrents run; none in tests that have no torrents. */
    private val torrents: com.tailrace.app.engine.torrent.TorrentSession? = null,
    /** The VPN, for "Only over a VPN"; always on when not given (tests). */
    private val vpn: VpnMonitor = object : VpnMonitor {
        override val state: StateFlow<com.tailrace.app.domain.model.VpnState> = MutableStateFlow(com.tailrace.app.domain.model.VpnState(connected = true))
    },
) {
    private enum class StopReason { USER, NETWORK, POWER, VPN, PROXY, REMOVED }

    /** What the running torrents are doing (files, peers, pieces), for the screens. */
    private val _torrentLive = MutableStateFlow<Map<Long, com.tailrace.app.domain.model.TorrentState>>(emptyMap())
    val torrentLive: StateFlow<Map<Long, com.tailrace.app.domain.model.TorrentState>> = _torrentLive.asStateFlow()

    private inner class Running(val id: Long) {
        val meter = SpeedMeter()
        val history = SpeedHistory()

        /** Its time left, counting down steadily (see [EtaSmoother]). */
        val eta = EtaSmoother()

        /** This download's own cap, followed from its row while it runs. */
        val ownLimit = SpeedLimiter()
        lateinit var task: TransferTask
        lateinit var job: Job

        @Volatile var stopReason: StopReason? = null
        @Volatile var desiredStatus: DownloadStatus? = null
        val statusMutex = Mutex()

        /** Up to when its row counts how long it ran (see [countTime]). */
        var countedTo = time.nowMs()

        fun stop(reason: StopReason) {
            if (stopReason == null) stopReason = reason
            job.cancel()
        }
    }

    var retryPolicy = RetryPolicy()
        internal set

    /** What files and streams are fetched with: each of a download's connections is a real one. */
    private val transfers = client.withSeparateConnections()

    private var lastNetwork: NetworkState? = null

    /** What downloads have open on each server together, and what servers have shown they allow. */
    private val hostConnections = HostConnections()

    /** Settings' speed limit as it is now, for everything together; 0 is none. */
    @Volatile
    private var speedLimit = 0L

    /** The speed cap file and stream downloads share: their part of [speedLimit]. */
    private val limiter = SpeedLimiter()

    /** Each running torrent's part of [speedLimit], shared out again every second ([shareSpeedLimit]). */
    private val torrentShares = ConcurrentHashMap<Long, Long>()

    private val running = ConcurrentHashMap<Long, Running>()
    private val mutex = Mutex()
    private val wake = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val hostCounts = ConcurrentHashMap<NetworkKind, AtomicInteger>()
    private val lastHostRequest = ConcurrentHashMap<NetworkKind, Long>()
    private val started = AtomicBoolean(false)
    private val initialized = CompletableDeferred<Unit>()
    private var scheduledWake: Job? = null
    /** The time [scheduledWake] waits for; null once it has fired (or when none is armed). */
    @Volatile private var scheduledWakeAt: Long? = null

    private val _ticks = MutableSharedFlow<Long>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Starts the clock again after it stopped, with nothing to do (see [start]). */
    private val clockNeeded = Channel<Unit>(Channel.CONFLATED)

    /**
     * Once a second, right after [live] (and [torrentLive]) were brought up to date, while anything
     * runs and for [IDLE_BEATS] after a download changed; none while the app only sits there.
     */
    val ticks: kotlinx.coroutines.flow.SharedFlow<Long> = _ticks

    private val _live = MutableStateFlow<Map<Long, LiveStats>>(emptyMap())
    val live: StateFlow<Map<Long, LiveStats>> = _live.asStateFlow()

    /** The speeds of all downloads together over the last minute, a second apart, oldest first. */
    private val _recentSpeeds = MutableStateFlow<List<Long>>(emptyList())
    val recentSpeeds: StateFlow<List<Long>> = _recentSpeeds.asStateFlow()
    private val totalHistory = SpeedHistory()

    /** Verify / publish steps after a transfer, and manual hash runs, keyed by download. */
    private val finishing = ConcurrentHashMap<Long, Job>()

    /** How many of [finishing] run: a finished archive is still being unpacked, say. */
    private val finishingNow = MutableStateFlow(0)
    private val hashJobs = ConcurrentHashMap<Long, Job>()

    /** Checking and saving a finished transfer, and hashing a file on request. */
    private val finisher = Finisher(store, files, time) { id -> torrents?.storedMeta(id)?.partsFile }

    private val _busy = MutableStateFlow(false)

    /** Something is running: a transfer (or its waits between retries), a combine, a check or a save. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** 0..1 while a file is being hashed (automatic check or manual verify). */
    val hashProgress: StateFlow<Map<Long, Float>> = finisher.hashProgress

    /** Starts watching the queue. Safe to call more than once. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            config.speedLimit.collect {
                speedLimit = it
                shareSpeedLimit()
            }
        }
        torrents?.let { session -> scope.launch { session.rerouted.collect { restartTorrents() } } }
        scope.launch {
            // Before anything starts: old leftovers go, and data an older version kept elsewhere
            // moves to where downloads are written now.
            try {
                purgeDeleted()
                migrateLegacyParts()
                pickUpAfterStop()
            } finally {
                initialized.complete(Unit)
            }
            // The emitted list is only a trigger: reconcile re-reads fresh state under the lock,
            // because a snapshot taken before a task finished would restart that task.
            val powerHold = combine(power.state, config.powerRules) { state, rules -> rules.holdFor(state) }
            // "Only over a VPN" with none connected holds torrents back.
            val vpnHold = combine(vpn.state, config.torrentVpnOnly) { v, only -> only && !v.connected }
            // "Only at certain hours": only the sign that they began or ended; reconcile looks at the clock itself.
            val hours = config.downloadHours.whileClosed(time)
            val hold = combine(powerHold, vpnHold, hours) { p, v, closed -> Triple(p, v, closed) }.distinctUntilChanged()
            val scheduling = store.observeAll()
                .onEach { clockNeeded.trySend(Unit) }
                .map { list ->
                    list.map {
                        ScheduleKey(it.id, it.status, it.kind, it.queueOrder, it.wifiOnly, it.scheduledAt, it.speedLimit)
                    }
                }
                .distinctUntilChanged()
            combine(scheduling, network.state, config.maxSimultaneous, hold, wake.onStart { emit(Unit) }) { _, net, max, held, _ ->
                Triple(net, max, held)
            }.conflate().collect { (net, max, held) -> reconcile(net, max, held.first, held.second) }
        }
        // One clock for every live figure (speeds, time left, upload, peers, pieces): a tick every
        // second, kept on its beat (the time a tick takes comes off the wait for the next one), so
        // what is on screen and in the notifications changes once a second, regularly. With nothing to
        // do it stops, so an app that only sits there doesn't wake the phone every second; it runs
        // for a few beats after any row changed, for those that redraw on the beat.
        scope.launch {
            var next = System.nanoTime()
            var idleBeats = 0
            while (true) {
                if (idleBeats >= IDLE_BEATS) {
                    clockNeeded.receive()
                    idleBeats = 0
                    next = System.nanoTime()
                }
                next += LIVE_INTERVAL_MS * NANOS_PER_MS
                delay(((next - System.nanoTime()) / NANOS_PER_MS).coerceIn(0, LIVE_INTERVAL_MS))
                // Fallen behind (the device slept): start the beat again from now.
                if (System.nanoTime() - next > LIVE_INTERVAL_MS * NANOS_PER_MS) next = System.nanoTime()
                publishLive()
                val nowMs = time.nowMs()
                val toCount = running.values.filter { nowMs - it.countedTo >= COUNT_TIME_MS }
                // Beside the clock, which waits for nobody.
                if (toCount.isNotEmpty()) scope.launch { toCount.forEach { r -> mutex.withLock { if (running[r.id] === r) countTime(r) } } }
                _ticks.tryEmit(time.nowMs())
                // A sign that came while it ran counts from here, and isn't left to start it once more when it stops.
                if (clockNeeded.tryReceive().isSuccess || _busy.value) idleBeats = 0 else idleBeats++
            }
        }
    }

    /** What the app's end left behind that nothing else would put right. */
    private suspend fun pickUpAfterStop() {
        store.observeAll().first().forEach { d ->
            // A check the user asked for that never ended: nothing would take "Checking" away.
            if (d.verifyState == VerifyState.VERIFYING && d.status != DownloadStatus.VERIFYING && !hashJobs.containsKey(d.id)) {
                store.update(d.id) {
                    if (it.verifyState == VerifyState.VERIFYING && it.status != DownloadStatus.VERIFYING) {
                        it.copy(verifyState = Finisher.verdict(it.expectedHash, it.computedHash))
                    } else {
                        it
                    }
                }
            }
            // "Force stop" takes the app's alarms with it. One that is still there is only set again.
            val at = d.scheduledAt
            if (d.status == DownloadStatus.SCHEDULED && at != null && at > time.nowMs()) scheduler.schedule(d.id, at, d.networkKind)
        }
    }

    /** Runs one reconciliation pass after startup initialization completes (e.g. on background wake). */
    suspend fun reconcileNow() {
        start()
        initialized.await()
        val powerHold = config.powerRules.first().holdFor(power.state.value)
        val vpnHold = config.torrentVpnOnly.first() && !vpn.state.value.connected
        reconcile(network.state.value, config.maxSimultaneous.first(), powerHold, vpnHold)
    }

    /** Called by a background host; returns once nothing of [kind] (or any kind when null) is pending. */
    suspend fun runHost(kind: NetworkKind? = null) {
        start()
        val kinds = if (kind != null) listOf(kind) else NetworkKind.entries
        val counts = kinds.map { k -> k to hostCounts.getOrPut(k) { AtomicInteger() } }
        counts.forEach { (_, count) -> count.incrementAndGet() }
        clockNeeded.trySend(Unit)
        try {
            reconcileNow()
            // Also until what follows a download is over (an archive unpacks): without a host the app may be stopped in it.
            combine(store.observeAll(), finishingNow) { list, finishing ->
                finishing == 0 && list.none { it.status in Admission.pending && (kind == null || it.networkKind == kind) }
            }.first { it }
        } finally {
            var released = false
            counts.forEach { (k, count) ->
                if (count.decrementAndGet() <= 0) {
                    lastHostRequest.remove(k)
                    released = true
                }
            }
            if (released) wake.tryEmit(Unit)
        }
    }

    // region Commands

    suspend fun enqueue(download: DownloadEntity, torrentMeta: com.tailrace.app.engine.torrent.TorrentMeta? = null, useExisting: Boolean = false): Long {
        start()
        // Under the queue's lock: it would otherwise start a torrent before its file list is kept,
        // and ask peers for what is already here.
        val id = mutex.withLock {
            store.insertWithNextOrder(download).also { id ->
                withContext(Dispatchers.IO) {
                    // A torrent's file list (and trackers), so it never has to be asked for again.
                    torrentMeta?.let { meta -> torrents?.store(id, meta) }
                    if (useExisting) torrents?.useExisting(id)
                }
            }
        }
        store.addLink(LinkHistoryEntity(downloadId = id, url = download.url, addedAt = time.nowMs(), reason = LinkReason.INITIAL, etag = download.etag, size = download.totalBytes))
        val at = download.scheduledAt
        if (download.status == DownloadStatus.SCHEDULED && at != null) scheduler.schedule(id, at, download.networkKind)
        userAction(download.networkKind)
        return id
    }

    suspend fun pause(id: Long) {
        unschedule(id)
        val now = store.update(id) { if (it.status in pausable) it.copy(status = DownloadStatus.PAUSED) else it }
        // A tap that came too late (a stream already being combined): stopped, it would only start over.
        if (now == null || now.status == DownloadStatus.PAUSED) running[id]?.stop(StopReason.USER)
    }

    /**
     * Pauses every one of [ids] that is running or about to. Without [ids], every download that is,
     * except a finished torrent waiting to share again: [resumeAll] wouldn't bring it back.
     */
    suspend fun pauseAll(ids: Collection<Long>? = null) {
        store.observeAll().first()
            .filter { it.status.canPause && if (ids == null) !it.hasOnlySharingLeft else it.id in ids }
            // Those in line first: a slot freed by a running one would start them for a moment.
            .sortedBy { it.status.isTransferring }
            .forEach { pause(it.id) }
    }

    /** Starts every paused download again, the first in line first. A finished torrent that is paused stays so: it has only sharing to do. */
    suspend fun resumeAll() {
        store.observeAll().first()
            .filter { it.status == DownloadStatus.PAUSED && !it.hasOnlySharingLeft }
            .sortedWith(compareBy({ it.queueOrder }, { it.id }))
            .forEach { resume(it.id) }
    }

    /** Starts [ids] again, the first in line first: the paused ones go on, the failed ones are retried. */
    suspend fun resumeAll(ids: Collection<Long>) {
        store.observeAll().first()
            .filter { it.id in ids }
            .sortedWith(compareBy({ it.queueOrder }, { it.id }))
            .forEach {
                when (it.status) {
                    DownloadStatus.PAUSED -> resume(it.id)
                    DownloadStatus.FAILED -> retry(it.id)
                    else -> Unit
                }
            }
    }

    /** A scheduled download that is paused or changed has no start time any more: its alarm goes too. */
    private suspend fun unschedule(id: Long) {
        var wasScheduled = false
        store.update(id) {
            wasScheduled = it.status == DownloadStatus.SCHEDULED
            if (wasScheduled) it.copy(status = DownloadStatus.PAUSED, scheduledAt = null) else it
        }
        if (wasScheduled) scheduler.cancel(id)
    }

    /** Resumes a paused, failed or waiting download; for a scheduled one, starts it now. */
    suspend fun resume(id: Long) {
        // A file a page made is here in full: only saving it can have failed, and is what is tried again.
        if (store.get(id)?.isPageMade == true) {
            if (id in copying) return
            val saving = store.update(id) { if (it.status in resumable) it.copy(status = DownloadStatus.PUBLISHING, error = null, errorDetail = null) else it }
            if (saving?.status == DownloadStatus.PUBLISHING) launchFinish(id, verify = false)
            return
        }
        var wasScheduled = false
        val d = store.update(id) {
            wasScheduled = it.status == DownloadStatus.SCHEDULED
            if (it.status in resumable) {
                it.copy(status = DownloadStatus.QUEUED, error = null, errorDetail = null, scheduledAt = null)
            } else {
                it
            }
        } ?: return
        if (wasScheduled) scheduler.cancel(id)
        userAction(d.networkKind)
    }

    /** Retries a failed download. A changed file starts over; anything else resumes. */
    suspend fun retry(id: Long) {
        val d = store.get(id) ?: return
        if (d.error == DownloadError.FILE_CHANGED || d.error == DownloadError.HASH_MISMATCH) restart(id) else resume(id)
    }

    /**
     * Saves [source], a file already here in full (one a web page made), as the finished download
     * [download]: into its folder, checked, sorted and announced like any other. [source] is deleted.
     */
    suspend fun addFile(download: DownloadEntity, source: File): Long {
        start()
        // Under the queue's lock: it would take a row no copy is known for as one left by a process that ended.
        val id = mutex.withLock { store.insertWithNextOrder(download.copy(downloadedBytes = 0)).also { copying += it } }
        try {
            val row = store.get(id) ?: throw IOException("The download is gone")
            withContext(Dispatchers.IO) {
                val location = files.prepare(row)
                store.update(id) { it.copy(partLocation = location) }
                files.openPart(location).use { part ->
                    part.setLength(0)
                    source.inputStream().channel.use { from -> part.channel.appendAll(from, at = 0) { ensureActive() } }
                    part.channel.force(false)
                }
            }
            store.update(id) { it.copy(status = DownloadStatus.PUBLISHING, downloadedBytes = download.totalBytes ?: 0, startedAt = it.createdAt) }
        } catch (e: Throwable) {
            // Nothing of it stays: the page can be asked for it again.
            withContext(NonCancellable + Dispatchers.IO) {
                store.get(id)?.let { files.delete(it) }
                store.delete(id)
            }
            throw e
        } finally {
            copying -= id
            withContext(NonCancellable + Dispatchers.IO) { source.delete() }
        }
        launchFinish(id, verify = false)
        return id
    }

    /** Files of [addFile] being copied into their part now. */
    private val copying: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /**
     * Throws away downloaded data and starts from byte 0. Like [cancel] and [changeLink] not cut
     * short with its caller (the screen that asked): half done, the download would be left paused,
     * without its file but counting it.
     */
    suspend fun restart(id: Long) = withContext(NonCancellable) { restartNow(id) }

    private suspend fun restartNow(id: Long) {
        // A file a page made can't be fetched again: what there is of it stays.
        if (store.get(id)?.isPageMade == true) return resume(id)
        // A torrent checks its pieces itself: there is nothing to throw away, only to go on.
        if (store.get(id)?.kind == DownloadKind.TORRENT) return resume(id)
        unschedule(id)
        // One being checked or saved too: a reconcile in between would start that again.
        store.update(id) { if (it.status in finishingTransfer) it.copy(status = DownloadStatus.PAUSED) else it }
        holdAndStop(id)
        // A save in flight (the transfer ended just now) must not finish a download that starts over.
        finishing.remove(id)?.cancelAndJoin()
        // A published copy that failed its check is replaced, not kept beside the new one.
        store.get(id)?.let { d ->
            withContext(Dispatchers.IO) {
                d.finalPath?.let { path -> runCatching { files.deleteFinal(path, d.fileName) } }
                d.subtitlePath?.let { path -> runCatching { files.deleteFinal(path, askUser = false) } }
            }
        }
        store.update(id) { it.copy(finalPath = null, subtitlePath = null) }
        store.get(id)?.let { d -> withContext(Dispatchers.IO) { files.delete(d) } }
        store.replaceSegments(id, emptyList())
        val d = store.update(id) {
            it.copy(
                partLocation = null,
                status = DownloadStatus.QUEUED,
                downloadedBytes = 0,
                error = null,
                errorDetail = null,
                completedAt = null,
                activeMs = 0,
                verifyState = VerifyState.NONE,
                computedHash = null,
            )
        } ?: return
        userAction(d.networkKind)
    }

    /**
     * Stops the download and deletes it with its data, including a published file. Throws
     * [ConsentRequiredException] (before anything is removed) when the user must approve
     * deleting a file the app no longer owns; call again after they do.
     */
    suspend fun cancel(id: Long, askUser: Boolean = true, deleteFile: Boolean = true): FileRemoval =
        withContext(NonCancellable) { cancelNow(id, askUser, deleteFile) }

    private suspend fun cancelNow(id: Long, askUser: Boolean, deleteFile: Boolean): FileRemoval {
        // First, so a consent request leaves everything in place.
        val d = store.get(id)
        // With [deleteFile] false a finished file stays where it was saved: only the download goes.
        // A torrent's content (a file, or a folder of them) is removed below, as a whole.
        var removal = d?.takeIf { it.kind != DownloadKind.TORRENT }?.finalPath?.takeIf { deleteFile }?.let { path ->
            try {
                withContext(Dispatchers.IO) { files.deleteFinal(path, d.fileName, askUser) }
            } catch (e: ConsentRequiredException) {
                throw e
            } catch (e: Exception) {
                // No longer reachable (folder access revoked): the entry still goes, and the
                // caller says the file stayed.
                FileRemoval.LEFT_ON_DEVICE
            }
        } ?: FileRemoval.DELETED
        // Parked first, as for any stop: a reconcile in between would otherwise start it again
        // (a torrent so restarted wrote its data back after it was deleted), or save it once more.
        store.update(id) { if (it.status in wantsToRun || it.status in parked || it.status in finishingTransfer) it.copy(status = DownloadStatus.PAUSED) else it }
        stopAndWait(id, StopReason.REMOVED)
        finishing.remove(id)?.cancelAndJoin()
        hashJobs.remove(id)?.cancelAndJoin()
        recheckOnStart -= id
        restoreOnStart -= id
        finishAfterCheck -= id
        scheduler.cancel(id)
        // Read again: the task may have placed the part since, and a save stopped just now may
        // have renamed it to its finished name already.
        store.get(id)?.let { now ->
            withContext(Dispatchers.IO) {
                val path = now.finalPath
                if (deleteFile && path != null && removal != FileRemoval.LEFT_ON_DEVICE && now.kind != DownloadKind.TORRENT) {
                    val late = runCatching { files.deleteFinal(path, now.fileName, askUser = false) }.getOrNull()
                    if (late == FileRemoval.DELETED) removal = FileRemoval.DELETED
                }
                // Subtitles saved beside the video go with it.
                if (deleteFile) now.subtitlePath?.let { sub -> runCatching { files.deleteFinal(sub, askUser = false) } }
                if (now.kind == DownloadKind.TORRENT) {
                    // Its files go unless the user said to keep them, whatever its state: a paused, failed
                    // or checking torrent may hold whole files too (its copy in app storage always goes).
                    runCatching { deleteTorrentContent(now, filesToo = deleteFile) }.onSuccess { removal = it }
                    torrents?.discard(id)
                }
                // A torrent's "part" is the folder it writes into (the Download folder itself, maybe): never deleted.
                files.delete(if (now.kind == DownloadKind.TORRENT) now.copy(partLocation = null) else now)
            }
        }
        store.delete(id)
        return removal
    }

    /**
     * Points the download at a new URL. Finished segments are kept unless [restart]; the new
     * server's validators replace the old ones so `If-Range` matches the mirror. [privateSession]
     * gives the session of private tabs the new link is asked for with, from the download's; null is none.
     */
    suspend fun changeLink(id: Long, url: String, probe: ProbeResult?, restart: Boolean, privateSession: (String) -> String? = { it }) =
        withContext(NonCancellable) { changeLinkNow(id, url, probe, restart, privateSession) }

    private suspend fun changeLinkNow(id: Long, url: String, probe: ProbeResult?, restart: Boolean, privateSession: (String) -> String?) {
        unschedule(id)
        holdAndStop(id)
        // The transfer ended while the sheet was open: the file is being checked or saved, or is
        // finished, and there is nothing left to fetch from another link.
        if (finishing.containsKey(id) || store.get(id)?.status in finishedTransfer) return
        store.addLink(
            LinkHistoryEntity(
                downloadId = id,
                url = url,
                addedAt = time.nowMs(),
                reason = if (restart) LinkReason.RESTARTED else LinkReason.CHANGED,
                etag = probe?.etag,
                size = probe?.totalBytes,
            ),
        )
        if (restart) {
            store.get(id)?.let { d -> withContext(Dispatchers.IO) { files.delete(d) } }
            store.replaceSegments(id, emptyList())
        }
        // One update: the queue never sees the new URL with stale segments, or vice versa.
        val d = store.update(id) {
            it.copy(
                url = url,
                privateSession = it.privateSession?.let(privateSession),
                partLocation = if (restart) null else it.partLocation,
                etag = probe?.etag,
                lastModified = probe?.lastModified,
                resumable = probe?.resumable ?: it.resumable,
                status = DownloadStatus.QUEUED,
                error = null,
                errorDetail = null,
                downloadedBytes = if (restart) 0 else it.downloadedBytes,
                totalBytes = if (restart) probe?.totalBytes else it.totalBytes,
                verifyState = if (restart) VerifyState.NONE else it.verifyState,
                computedHash = if (restart) null else it.computedHash,
            )
        } ?: return
        userAction(d.networkKind)
    }

    /**
     * Puts the waiting downloads [ids] in this order: they swap the places in line they hold now,
     * so downloads not named keep theirs.
     */
    suspend fun reorderQueue(ids: List<Long>) {
        mutex.withLock {
            val rows = ids.distinct().mapNotNull { store.get(it) }
            val places = rows.map { it.queueOrder }.sorted()
            rows.forEachIndexed { i, d -> store.update(d.id) { it.copy(queueOrder = places[i]) } }
        }
        wake.tryEmit(Unit)
    }

    /** Puts [id] first in line: it starts as soon as a download slot is free. */
    suspend fun startNext(id: Long) {
        mutex.withLock {
            val first = store.observeAll().first().minOfOrNull { it.queueOrder } ?: 0
            store.update(id) { it.copy(queueOrder = first - 1) }
        }
        wake.tryEmit(Unit)
    }

    /** This download's own speed cap in bytes per second (0: none), under the global one. */
    suspend fun setSpeedLimit(id: Long, bytesPerSecond: Long) {
        store.update(id) { it.copy(speedLimit = bytesPerSecond.coerceAtLeast(0)) }
        wake.tryEmit(Unit)
    }

    /** A sharing torrent stops uploading: its task ends and the download is finished. */
    suspend fun stopSharing(id: Long) {
        val task = running[id]?.task as? SharingTask
        if (task != null) return task.stopSharing()
        // Not running (just restarted, or waiting for a slot): its files are all in, so it is finished here.
        var finish = false
        mutex.withLock {
            store.update(id) {
                if (it.status == DownloadStatus.SEEDING && it.finalPath != null && !running.containsKey(id)) {
                    finish = true
                    it.copy(status = DownloadStatus.PUBLISHING)
                } else {
                    it
                }
            }
        }
        if (finish) launchFinish(id, verify = false)
    }

    /**
     * "Share" on a finished torrent: it starts again and shares from its files until Stop sharing
     * (its own goal becomes "until stopped"). A sharing torrent takes no download slot.
     */
    suspend fun startSharing(id: Long) {
        val restartable = setOf(DownloadStatus.COMPLETED)
        val sharing = mutex.withLock {
            store.update(id) {
                if (it.kind == DownloadKind.TORRENT && it.status in restartable && !running.containsKey(id)) {
                    it.copy(status = DownloadStatus.SEEDING, torrentSeedGoal = com.tailrace.app.domain.model.SeedGoal.ALWAYS.name, error = null, errorDetail = null)
                } else {
                    it
                }
            }
        } ?: return
        if (sharing.status == DownloadStatus.SEEDING) userAction(sharing.networkKind)
    }

    /**
     * Where torrent [id]'s file [index] can be opened from now, finished or not: where libtorrent
     * writes it (a part not yet fetched reads as zeros; the app that opens it copes), or its copy
     * in a picked folder. Null when nothing of it is on disk yet.
     */
    suspend fun torrentFileToOpen(id: Long, index: Int): String? = withContext(Dispatchers.IO) {
        val d = store.get(id)?.takeIf { it.kind == DownloadKind.TORRENT } ?: return@withContext null
        val meta = torrents?.storedMeta(id) ?: return@withContext null
        val file = meta.files.firstOrNull { it.index == index } ?: return@withContext null
        // The folder it is saved in: where it started (or was moved), else beside its content.
        val dir = d.partLocation?.takeUnless { it.startsWith("content://") }?.let { java.io.File(it) }
            ?: d.finalPath?.takeUnless { it.startsWith("content://") }?.let { java.io.File(it) }?.parentFile
            ?: files.torrentScratch(id)
        val onDisk = java.io.File(dir, meta.onDisk(file))
        if (onDisk.isFile && onDisk.length() > 0) return@withContext files.openableTorrentFile(onDisk)
        // Copied out to a picked folder (and gone from app storage): the copy.
        val copy = d.finalPath?.takeIf { it.startsWith("content://") } ?: return@withContext null
        files.torrentFileLocation(copy, file.path.takeIf { meta.rootIsFolder })
    }

    // region Torrent details: trackers, peers, limits, moving and saving

    private fun torrentTask(id: Long) = running[id]?.task as? com.tailrace.app.engine.torrent.TorrentTask

    /**
     * A torrent's trackers, peers and what its file says, once a second while collected: from its
     * running task, or (stopped) its resume data. Ends with null for anything but a torrent.
     */
    fun torrentLive(id: Long): kotlinx.coroutines.flow.Flow<com.tailrace.app.domain.model.TorrentLive?> = kotlinx.coroutines.flow.flow {
        while (true) {
            val d = store.get(id)
            if (d == null || d.kind != DownloadKind.TORRENT) {
                emit(null)
                return@flow
            }
            val task = torrentTask(id)
            val running = withContext(Dispatchers.IO) { task?.live() }
            // Stopped: its resume data says where it was last run, which a move since has changed.
            val base = running ?: withContext(Dispatchers.IO) { torrents?.liveFromResume(id) ?: com.tailrace.app.domain.model.TorrentLive() }.let { stopped ->
                val where = d.partLocation?.takeUnless { it.startsWith("content://") }
                    ?: d.finalPath?.takeUnless { it.startsWith("content://") }?.let { java.io.File(it).parent }
                stopped.copy(savePath = where)
            }
            emit(
                base.copy(
                    // App storage (waiting to be copied to a picked folder) says nothing to the user: the folder's name does.
                    savePath = base.savePath?.takeUnless { files.isTorrentScratch(java.io.File(it)) },
                    downloadLimit = d.speedLimit,
                    uploadLimit = d.torrentUploadLimit,
                    seedGoal = d.torrentSeedGoal?.let { g -> com.tailrace.app.domain.model.SeedGoal.entries.firstOrNull { it.name == g } },
                ),
            )
            // On the engine's beat, right after the download's own figures change: the details
            // screen then redraws once a second, not once for each.
            kotlinx.coroutines.withTimeoutOrNull(2 * LIVE_INTERVAL_MS) { ticks.first() }
        }
    }

    /** Trackers added to a torrent: http(s) and udp links only, each once. */
    suspend fun addTrackers(id: Long, urls: List<String>) {
        val valid = urls.map { it.trim() }.filter(::isTrackerUrl).distinct()
        if (valid.isEmpty()) return
        torrentTask(id)?.let { return it.addTrackers(valid) }
        withContext(Dispatchers.IO) {
            torrents?.editResume(id) { params ->
                val now = params.trackers.orEmpty()
                val added = valid.filter { it !in now }
                if (added.isEmpty()) return@editResume false
                val tiers = params.trackerTiers.orEmpty()
                val next = (tiers.maxOrNull() ?: -1) + 1
                params.trackers = now + added
                if (tiers.size == now.size) params.trackerTiers = tiers + added.map { next }
                true
            }
        }
    }

    /** A tracker taken off a torrent, or changed to [replacement]. A magnet link's own copy goes too, or it would come back. */
    suspend fun removeTracker(id: Long, url: String, replacement: String? = null) {
        val swap = replacement?.trim()?.takeIf(::isTrackerUrl)
        if (replacement != null && swap == null) return
        store.update(id) { d ->
            if (!com.tailrace.app.domain.model.MagnetLinks.isMagnet(d.url)) return@update d
            // Changed: the new address takes the old one's place in the link too.
            val kept = withoutTracker(d.url, url)
            d.copy(url = swap?.let { kept + (if ('?' in kept) "&" else "?") + "tr=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: kept)
        }
        torrentTask(id)?.let { return it.removeTracker(url, swap) }
        withContext(Dispatchers.IO) {
            torrents?.editResume(id) { params ->
                val now = params.trackers.orEmpty()
                val i = now.indexOf(url)
                if (i < 0) return@editResume false
                val tiers = params.trackerTiers.orEmpty().takeIf { it.size == now.size }
                if (swap != null) {
                    params.trackers = now.toMutableList().also { it[i] = swap }
                } else {
                    params.trackers = now.filterIndexed { j, _ -> j != i }
                    if (tiers != null) params.trackerTiers = tiers.filterIndexed { j, _ -> j != i }
                }
                true
            }
        }
    }

    fun reannounce(id: Long) {
        torrentTask(id)?.reannounce()
    }

    /** Connects a running torrent to "address:port" ("[v6]:port" for IPv6). */
    fun addPeer(id: Long, address: String): Boolean {
        val (host, port) = parsePeer(address) ?: return false
        return torrentTask(id)?.addPeer(host, port) ?: false
    }

    suspend fun setTorrentUploadLimit(id: Long, bytesPerSecond: Long) {
        torrentSettings(id) { it.copy(torrentUploadLimit = bytesPerSecond.coerceAtLeast(0)) }
    }

    /** Torrents whose files are being moved: none of them starts until its move is over. */
    private val moving = ConcurrentHashMap.newKeySet<Long>()

    /**
     * Moves a torrent's files to [folder]: stopped first, its files (and libtorrent's part file)
     * renamed or copied there, then going on as before. Only a torrent written by path into a
     * folder it can also write by path; never over files of the same name. False when it can't,
     * with everything left where it was.
     *
     * Not cancelled with its caller (the screen that asked): files half moved and a row that
     * still says the old folder would lose the torrent.
     */
    suspend fun moveTorrent(id: Long, folder: String): Boolean = withContext(NonCancellable) {
        if (!moving.add(id)) return@withContext false
        try {
            moveTorrentNow(id, folder)
        } finally {
            moving -= id
            // Resumed while it moved: it waited in line, and starts now (in its new folder).
            store.get(id)?.let { userAction(it.networkKind) }
        }
    }

    private suspend fun moveTorrentNow(id: Long, folder: String): Boolean {
        val d = store.get(id)?.takeIf { it.kind == DownloadKind.TORRENT } ?: return false
        if (finishing.containsKey(id) || d.status == DownloadStatus.VERIFYING || d.status == DownloadStatus.PUBLISHING) return false
        val session = torrents ?: return false
        val meta = session.storedMeta(id) ?: return false
        if (d.finalPath?.startsWith("content://") == true) return false
        // Where it is written: its folder while it downloads, or (finished) the one its content is in.
        val from = (d.partLocation?.let { java.io.File(it) } ?: d.finalPath?.let { java.io.File(it).parentFile })
            ?.takeIf { it.isDirectory && !files.isTorrentScratch(it) }
            ?: return false.also { android.util.Log.w("DownloadEngine", "move $id: not written by path (${d.partLocation})") }
        val target = files.mappedTorrentDir(d.copy(folder = folder, partLocation = null, finalPath = null))
            ?: return false.also { android.util.Log.w("DownloadEngine", "move $id: $folder can't be written by path") }
        if (target.absoluteFile == from.absoluteFile) return true
        val names = listOf(meta.root, meta.partsFile)
        if (withContext(Dispatchers.IO) { names.any { java.io.File(target, it).exists() } }) return false
        val before = d.status
        holdAndStop(id)
        val moved = withContext(Dispatchers.IO) {
            if (!target.isDirectory && !target.mkdirs()) return@withContext false
            val done = ArrayList<Pair<java.io.File, java.io.File>>()
            for (source in names.map { java.io.File(from, it) }.filter { it.exists() }) {
                val dest = java.io.File(target, source.name)
                if (!moveEntry(source, dest)) {
                    android.util.Log.w("DownloadEngine", "move $id: ${source.path} to ${dest.path} failed, moving back")
                    // All or nothing: what went already comes back, so the torrent stays whole where it was.
                    done.asReversed().forEach { (s, t) -> moveEntry(t, s) }
                    return@withContext false
                }
                done += source to dest
            }
            files.removeOwnTorrentDir(from, meta.root)
            true
        }
        if (moved) {
            store.update(id) { now ->
                now.copy(
                    folder = folder,
                    partLocation = target.absolutePath,
                    finalPath = now.finalPath?.let { java.io.File(target, java.io.File(it).name).absolutePath },
                )
            }
        }
        // Going on as it was: running or sharing again, or left as it is.
        when (before) {
            DownloadStatus.SEEDING -> store.update(id) { if (it.status == DownloadStatus.PAUSED) it.copy(status = DownloadStatus.SEEDING) else it }
            in wantsToRun, in parked -> resume(id)
            else -> Unit
        }
        if (moved) store.get(id)?.finalPath?.let { files.announceFiles(meta.files.map { f -> meta.locationIn(it, f) }) }
        return moved
    }

    /** A file or folder renamed to [dest], or (another volume) copied and then deleted; a failed copy leaves nothing at [dest]. */
    private fun moveEntry(source: java.io.File, dest: java.io.File): Boolean {
        if (source.renameTo(dest)) return true
        return runCatching {
            if (!source.copyRecursively(dest, overwrite = false)) error("copy failed")
            if (!source.deleteRecursively()) android.util.Log.w("DownloadEngine", "left behind: ${source.path}")
        }.onFailure {
            android.util.Log.w("DownloadEngine", "moving ${source.path} to ${dest.path}", it)
            dest.deleteRecursively()
        }.isSuccess
    }

    /** Writes the torrent's `.torrent` file (with its trackers as they are now) to the document [uri]. */
    suspend fun saveTorrentFile(id: Long, uri: String): Boolean {
        torrentTask(id)?.saveResumeNow()
        val session = torrents ?: return false
        return withContext(Dispatchers.IO) { session.writeDocument(uri, session.torrentFile(id)) }
    }

    private fun isTrackerUrl(url: String): Boolean = url.substringBefore("://").lowercase() in setOf("http", "https", "udp") && url.contains("://")

    // endregion

    /** A torrent's own sharing goal (null: as Settings says); a running torrent goes by it at once. */
    suspend fun setTorrentSeedGoal(id: Long, goal: com.tailrace.app.domain.model.SeedGoal?) {
        store.update(id) { it.copy(torrentSeedGoal = goal?.name) }
    }

    /** A torrent's file choices; a running torrent applies them at once. */
    suspend fun setTorrentFiles(id: Long, priorities: Map<Int, com.tailrace.app.domain.model.FilePriority>) {
        val skip = com.tailrace.app.domain.model.FilePriority.SKIP
        var more = false
        var beingSaved = false
        torrentSettings(id) { old ->
            // Decided from the row the change is made to (in the same transaction), not one read before it.
            val wants = priorities.any { (i, p) -> p != skip && old.priorityOf(i) == skip }
            more = wants && old.status == DownloadStatus.COMPLETED
            beingSaved = wants && old.status in finishingTransfer
            old.withPriorities(priorities)
        }
        // A finished torrent asked for a file it had left out: it goes on to fetch it. (One that
        // shares takes it up itself: its task is running, and its status isn't Completed.)
        if (more) fetchMore(id)
        if (beingSaved) {
            // It finished a moment ago and is being saved: it goes on once it is ([launchFinish]).
            // Saved meanwhile: that check is past, so it goes on from here (only one of the two does).
            moreAfterFinish += id
            if (store.get(id)?.status == DownloadStatus.COMPLETED && moreAfterFinish.remove(id)) fetchMore(id)
        }
    }

    /**
     * Torrents asked for a file they had left out as they finished (between their task deciding
     * so and their row saying it): they fetch it once they are saved.
     */
    private val moreAfterFinish = ConcurrentHashMap.newKeySet<Long>()

    /**
     * A finished torrent starts again for files it now wants, and ends finished again (it doesn't
     * start sharing). A copy in a picked folder comes back first, checked, as for Check files.
     */
    private suspend fun fetchMore(id: Long) {
        val d = store.get(id) ?: return
        if (d.finalPath?.startsWith("content://") == true) {
            restoreOnStart += id
            recheckOnStart += id
        }
        finishAfterCheck += id
        val queued = store.update(id) {
            // It fetches something new: finished anew (with today's date) once it has it.
            if (it.status == DownloadStatus.COMPLETED) it.copy(status = DownloadStatus.QUEUED, error = null, errorDetail = null, completedAt = null) else it
        } ?: return
        if (queued.status != DownloadStatus.QUEUED) {
            recheckOnStart -= id
            restoreOnStart -= id
            finishAfterCheck -= id
            return
        }
        userAction(queued.networkKind)
    }

    /** A torrent's pieces in order or not; a running torrent applies it at once. */
    suspend fun setSequential(id: Long, sequential: Boolean) {
        torrentSettings(id) { it.copy(torrentSequential = sequential) }
    }

    /** A torrent's files: their first and last pieces first, or not; a running torrent applies it at once. */
    suspend fun setFirstLastFirst(id: Long, on: Boolean) {
        torrentSettings(id) { it.copy(torrentFirstLast = on) }
    }

    /** Torrents to check against their hashes as soon as they start (Check files while not running). */
    private val recheckOnStart = ConcurrentHashMap.newKeySet<Long>()

    /** Of those, ones whose files are a copy in a picked folder: brought back to app storage first. */
    private val restoreOnStart = ConcurrentHashMap.newKeySet<Long>()

    /** Of those, finished ones: checked (and mended), then finished again, not shared. */
    private val finishAfterCheck = ConcurrentHashMap.newKeySet<Long>()

    /**
     * "Check files": a running torrent re-reads its pieces now; a stopped or finished one starts
     * and does that first, fetches what fails, and is finished again (a finished one isn't shared
     * for it). One copied to a picked folder is checked there when it can be written by path, or
     * copied back to app storage for it.
     */
    suspend fun recheck(id: Long) {
        val task = running[id]?.task as? com.tailrace.app.engine.torrent.TorrentTask
        if (task != null) return task.recheck()
        val d = store.get(id)?.takeIf { it.kind == DownloadKind.TORRENT } ?: return
        // Copied to a picked folder: libtorrent can't read it there, so it is copied back to check.
        if (d.finalPath?.startsWith("content://") == true) restoreOnStart += id
        // Checking a finished torrent doesn't make it a sharing one: it ends as it began.
        if (d.status == DownloadStatus.COMPLETED) finishAfterCheck += id else finishAfterCheck -= id
        recheckOnStart += id
        val restartable = setOf(DownloadStatus.COMPLETED, DownloadStatus.PAUSED, DownloadStatus.FAILED) + parked
        val queued = store.update(id) {
            if (it.status in restartable) it.copy(status = DownloadStatus.QUEUED, error = null, errorDetail = null) else it
        } ?: return
        if (queued.status != DownloadStatus.QUEUED) {
            // Not one that starts for it (being saved, say): nothing waits for its next start.
            recheckOnStart -= id
            restoreOnStart -= id
            finishAfterCheck -= id
            return
        }
        userAction(queued.networkKind)
    }

    /** A web server's copy of one of torrent [id]'s files; a running torrent starts fetching from it at once. */
    suspend fun addWebSeed(id: Long, url: String, fileIndex: Int) {
        store.addWebSeed(com.tailrace.app.data.db.WebSeedEntity(downloadId = id, fileIndex = fileIndex, url = url, addedAt = time.nowMs()))
        (running[id]?.task as? com.tailrace.app.engine.torrent.TorrentTask)?.webSeedsChanged()
    }

    /** Adds multiple web sources to torrent [id] in one transaction and notifies its running task once. */
    suspend fun addWebSeeds(id: Long, seeds: List<Pair<String, Int>>) {
        if (seeds.isEmpty()) return
        val now = time.nowMs()
        store.addWebSeeds(
            seeds.map { (url, fileIndex) ->
                com.tailrace.app.data.db.WebSeedEntity(downloadId = id, fileIndex = fileIndex, url = url, addedAt = now)
            },
        )
        (running[id]?.task as? com.tailrace.app.engine.torrent.TorrentTask)?.webSeedsChanged()
    }

    suspend fun removeWebSeed(id: Long, seedId: Long) {
        val row = store.webSeeds(id).firstOrNull { it.id == seedId }
        store.removeWebSeed(id, seedId)
        // A mirror of a torrent not running: out of its saved state too (a running one drops it itself).
        if (row != null && row.fileIndex == com.tailrace.app.domain.model.WebSeed.ALL_FILES && !running.containsKey(id)) {
            withContext(Dispatchers.IO) { runCatching { torrents?.dropUrlSeed(id, row.url) } }
        }
        (running[id]?.task as? com.tailrace.app.engine.torrent.TorrentTask)?.webSeedsChanged()
    }

    /** A web source of torrent [id] that failed is tried again (at once, if the torrent runs). */
    suspend fun retryWebSeed(id: Long, seedId: Long) {
        (running[id]?.task as? com.tailrace.app.engine.torrent.TorrentTask)?.retryWebSeed(seedId)
    }

    private suspend fun torrentSettings(id: Long, change: (DownloadEntity) -> DownloadEntity) {
        val meta = torrents?.storedMeta(id)
        store.update(id) { old ->
            if (old.kind != DownloadKind.TORRENT) return@update old
            val changed = change(old)
            // The size is what is ticked: the list and the time left follow a file skipped or added.
            val total = meta?.files?.filter { changed.priorityOf(it.index) != com.tailrace.app.domain.model.FilePriority.SKIP }?.sumOf { it.sizeBytes }
            if (total != null) changed.copy(totalBytes = total) else changed
        } ?: return
        // The task reads the row again itself: what the last change left, whatever order they finished in.
        (running[id]?.task as? SharingTask)?.settingsChanged()
    }

    /** Publishes a quarantined file even though its hash didn't match. */
    fun keepAnyway(id: Long) {
        releaseQuarantine(id)
    }

    /**
     * Hashes the file with the download's algorithm and stores the result. With an expected
     * hash this is a verification; a quarantined file that now matches is published.
     */
    fun verify(id: Long) {
        if (finishing.containsKey(id) || hashJobs.containsKey(id)) return
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            var d = store.update(id) { it.copy(verifyState = VerifyState.VERIFYING) } ?: return@launch
            try {
                var after: DownloadEntity?
                while (true) {
                    val algorithm = d.hashAlgorithm ?: HashAlgorithm.Default
                    val computed = finisher.hashFile(d, algorithm)
                    after = store.update(id) {
                        // Another algorithm was picked while this one ran: its result says nothing now.
                        if ((it.hashAlgorithm ?: HashAlgorithm.Default) != algorithm) return@update it
                        it.copy(computedHash = computed, verifyState = Finisher.verdict(it.expectedHash, computed))
                    }
                    if (after?.verifyState != VerifyState.VERIFYING) break
                    d = after
                }
                if (after?.status == DownloadStatus.QUARANTINED && after.verifyState == VerifyState.VERIFIED) {
                    releaseQuarantine(id)
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) { store.update(id) { it.copy(verifyState = Finisher.verdict(it.expectedHash, it.computedHash)) } }
                throw e
            } catch (e: Exception) {
                // Unreadable file (moved, deleted, access revoked): no result rather than a crash.
                store.update(id) { it.copy(verifyState = VerifyState.NONE, computedHash = null) }
            } finally {
                hashJobs.remove(id, job)
                finisher.clearProgress(id)
            }
        }
        if (hashJobs.putIfAbsent(id, job) != null) {
            job.cancel()
            return
        }
        clockNeeded.trySend(Unit)
        job.start()
    }

    /** Hashes a download's file with any algorithm, without storing anything (Files screen). */
    suspend fun hashOf(id: Long, algorithm: HashAlgorithm, onProgress: (Float) -> Unit): String? {
        val d = store.get(id) ?: return null
        val (open, size) = finisher.source(d) ?: return null
        return FileHasher.hash(open, size, algorithm, onProgress)
    }

    /**
     * Changes the hash settings. A new algorithm invalidates the computed hash; a new expected
     * value is compared with the existing result without hashing again.
     */
    suspend fun updateHash(id: Long, algorithm: HashAlgorithm, expected: String?, auto: Boolean) {
        val d = store.update(id) {
            val sameAlgorithm = (it.hashAlgorithm ?: HashAlgorithm.Default) == algorithm
            val computed = if (sameAlgorithm) it.computedHash else null
            val state = if (it.verifyState == VerifyState.VERIFYING) VerifyState.VERIFYING else Finisher.verdict(expected, computed)
            it.copy(hashAlgorithm = algorithm, expectedHash = expected, autoVerify = auto, computedHash = computed, verifyState = state)
        } ?: return
        // A corrected expected hash can clear a quarantine.
        if (d.status == DownloadStatus.QUARANTINED && d.verifyState == VerifyState.VERIFIED) releaseQuarantine(id)
    }

    /** Called when the app wakes for a scheduled start (alarm, worker, reboot). */
    fun onWake() {
        start()
        lastHostRequest.clear()
        // Spent, or lost: a reboot, or the clock or the permission for exact alarms changed.
        hoursWakeAt = NOT_ASKED
        wake.tryEmit(Unit)
    }

    // endregion

    private fun userAction(kind: NetworkKind) {
        start()
        // A user action happens while the app is visible: the best moment to start a host.
        lastHostRequest.remove(kind)
        wake.tryEmit(Unit)
    }

    /** Whether the charger wake-up was asked for since a battery rule began to hold downloads. */
    private var chargingRequested = false

    /** The opening of the download hours the app is woken for, as last asked for; [NOT_ASKED] to ask again. */
    @Volatile
    private var hoursWakeAt: Long? = NOT_ASKED

    private suspend fun reconcile(net: NetworkState, max: Int, powerHold: DownloadStatus? = null, vpnHold: Boolean = false) = mutex.withLock {
        // Read from the clock here, not passed in: after a sleep, what was known of it can be a minute old,
        // and the alarm for the hours comes exactly when they begin.
        val now = time.localNow()
        val closedHours = config.downloadHours.first()?.takeUnless { now in it }
        val hold = if (closedHours != null) DownloadStatus.WAITING_FOR_HOURS else powerHold
        // Read before the list: a copy that ends in between is finished in the list then, not torn.
        val copyingNow = copying.toSet()
        var list = store.observeAll().first()
        // "Combining" that isn't running and hasn't all its parts (the app was stopped at the wrong
        // moment): it needs the network again, so it waits in line like any other.
        val stale = list.filter { it.status == DownloadStatus.PROCESSING && !running.containsKey(it.id) && !hasAllParts(it) }
        if (stale.isNotEmpty()) {
            stale.forEach { d -> store.update(d.id) { if (it.status == DownloadStatus.PROCESSING) it.copy(status = DownloadStatus.QUEUED) else it } }
            list = store.observeAll().first()
        }
        // A page's file whose copy the app was stopped in: what there is of it is of no use, and can't be completed.
        val torn = list.filter { it.isPageMade && it.status == DownloadStatus.PAUSED && it.downloadedBytes != it.totalBytes && it.id !in copyingNow }
        if (torn.isNotEmpty()) {
            torn.forEach { d ->
                withContext(Dispatchers.IO) { files.delete(d) }
                store.delete(d.id)
            }
            list = store.observeAll().first()
        }
        val byId = list.associateBy { it.id }
        // A connection that is waiting to retry may work now that the network is different.
        if (net != lastNetwork) running.values.forEach { it.task.retryNow() }
        lastNetwork = net
        for ((id, r) in running) {
            val d = byId[id]
            // A limit changed while it runs takes effect within a moment.
            d?.let { r.ownLimit.bytesPerSecond = it.speedLimit }
            when {
                d == null -> r.stop(StopReason.REMOVED)
                d.status !in keepRunning -> r.stop(StopReason.USER)
                // The VPN dropped: torrents stop at once (the session is bound to it as well).
                vpnHold && d.kind == DownloadKind.TORRENT -> {
                    r.stop(StopReason.VPN)
                    store.update(id) { if (it.status in keepRunning) it.copy(status = DownloadStatus.WAITING_FOR_VPN) else it }
                }
                // A battery rule or the time of day holds transfers (not the combining of a stream's parts).
                hold != null && (d.status == DownloadStatus.CONNECTING || d.status == DownloadStatus.DOWNLOADING || d.status == DownloadStatus.SEEDING) -> {
                    r.stop(StopReason.POWER)
                    store.update(id) { if (it.status in keepRunning) it.copy(status = hold) else it }
                }
                // Combining a stream's parts needs no network: losing it changes nothing.
                !net.allows(d) && !d.needsNoNetwork && !hasAllParts(d) -> {
                    r.stop(StopReason.NETWORK)
                    // Paused at this very moment: the user's choice stands.
                    store.update(id) { if (it.status in keepRunning) it.copy(status = DownloadStatus.WAITING_FOR_NETWORK) else it }
                }
            }
        }
        // A transfer that ended but whose check or save was interrupted (e.g. process death).
        list.filter { (it.status == DownloadStatus.VERIFYING || it.status == DownloadStatus.PUBLISHING) && !running.containsKey(it.id) && !finishing.containsKey(it.id) }
            .forEach { launchFinish(it.id, verify = it.status == DownloadStatus.VERIFYING) }
        // A stream with every part on disk only has to combine them: no network needed.
        val noNetwork = list.filter { !running.containsKey(it.id) && it.status in startable && !net.allows(it) && hasAllParts(it) }.mapTo(HashSet()) { it.id }
        val sharing = list.filter { it.status == DownloadStatus.SEEDING && running.containsKey(it.id) }.mapTo(HashSet()) { it.id }
        val plan = Admission.plan(list, running.keys, max, net, time.nowMs(), noNetwork, hold, vpnHold, sharing)
        plan.waitForVpn.forEach { id ->
            store.update(id) { if (it.status in wantsToRun || it.status in parked) it.copy(status = DownloadStatus.WAITING_FOR_VPN) else it }
        }
        plan.promoteScheduled.forEach { id ->
            store.update(id) { if (it.status == DownloadStatus.SCHEDULED) it.copy(status = DownloadStatus.QUEUED, scheduledAt = null) else it }
        }
        plan.waitForNetwork.forEach { id ->
            store.update(id) { if (it.status in wantsToRun || it.status in parked) it.copy(status = DownloadStatus.WAITING_FOR_NETWORK) else it }
        }
        plan.powerHold?.let { held ->
            plan.waitForPower.forEach { id ->
                store.update(id) { if (it.status in wantsToRun || it.status in parked) it.copy(status = held) else it }
            }
        }
        plan.resumeFromWaiting.filterNot { it in plan.start }.forEach { id ->
            store.update(id) { if (it.status in parked) it.copy(status = DownloadStatus.QUEUED) else it }
        }
        // Held for a charger: the app may be stopped meanwhile, so the system wakes it when one is plugged in.
        val held = plan.waitForPower.isNotEmpty() || list.any { it.status in Admission.powerWaits }
        if (powerHold == null || closedHours != null) {
            // Outside the hours a charger may come and go: it is asked for again when they begin.
            chargingRequested = false
        } else if (!chargingRequested && held) {
            chargingRequested = true
            host.resumeWhenCharging()
        }
        // Held until the hours begin: the same, with an alarm.
        val opening = if (held) closedHours?.nextOpening(now)?.toInstant()?.toEpochMilli() else null
        if (opening != hoursWakeAt) {
            when {
                opening != null -> scheduler.schedule(HOURS_WAKE_ID, opening, NetworkKind.ANY)
                // One left from before the app was stopped finds nothing to do, and that is all it does.
                hoursWakeAt != NOT_ASKED -> scheduler.cancel(HOURS_WAKE_ID)
            }
            hoursWakeAt = opening
        }
        plan.start.forEach { launchTask(it) }
        scheduleWake(plan.nextScheduledAt)
        // As they are after this pass: what was let go just now (the hours began) needs a host at once,
        // before the worker that woke the app finds nothing of its own kind to stay for.
        requestHosts(store.observeAll().first())
    }

    private suspend fun launchTask(id: Long) {
        // Its files are on their way to another folder: it starts once they are there.
        if (id in moving) return
        val now = time.nowMs()
        var startable = false
        val started = store.update(id) {
            if (it.status !in wantsToRun && it.status !in parked) return@update it
            startable = true
            // A stream interrupted while combining carries on combining; a torrent that was sharing
            // goes on sharing; anything else connects first.
            val status = when (it.status) {
                DownloadStatus.PROCESSING, DownloadStatus.SEEDING -> it.status
                else -> DownloadStatus.CONNECTING
            }
            it.copy(status = status, error = null, errorDetail = null, startedAt = it.startedAt ?: now)
        }
        val host = started?.url?.toHttpUrlOrNull()?.host
        // Checked atomically with the status change: never start something that has moved on.
        if (!startable) return
        val r = Running(id)
        r.ownLimit.bytesPerSecond = started?.speedLimit ?: 0
        val limits = limiter.and(r.ownLimit)
        // Data is arriving (again): "Connecting" was only shown while nothing was. Serialized per task so rapid
        // reconnects never apply an older CONNECTING after a newer DOWNLOADING.
        fun requestTransferStatus(target: DownloadStatus) {
            r.desiredStatus = target
            scope.launch {
                r.statusMutex.withLock {
                    if (running[id] !== r) return@withLock
                    val wanted = r.desiredStatus ?: return@withLock
                    val from = if (wanted == DownloadStatus.DOWNLOADING) DownloadStatus.CONNECTING else DownloadStatus.DOWNLOADING
                    store.update(id) { if (it.status == from) it.copy(status = wanted) else it }
                }
            }
        }
        val onFirstBytes = { requestTransferStatus(DownloadStatus.DOWNLOADING) }
        val onConnecting = { requestTransferStatus(DownloadStatus.CONNECTING) }
        val session = torrents
        r.task = if (started?.kind == DownloadKind.TORRENT && session != null) {
            com.tailrace.app.engine.torrent.TorrentTask(
                id = id,
                store = store,
                session = session,
                files = files,
                // Its own goal, else Settings'; read when it finishes.
                seedGoal = {
                    store.get(id)?.torrentSeedGoal?.let { g -> com.tailrace.app.domain.model.SeedGoal.entries.firstOrNull { it.name == g } }
                        ?: config.seedGoal.first()
                },
                ownLimit = { torrentLimit(id, r.ownLimit.bytesPerSecond) },
                onFirstBytes = onFirstBytes,
                client = client,
                recheckFirst = recheckOnStart.remove(id),
                restoreFirst = restoreOnStart.remove(id),
                finishAfterCheck = finishAfterCheck.remove(id),
            )
        } else if (started?.kind == DownloadKind.STREAM) {
            StreamTask(
                id = id,
                store = store,
                client = transfers,
                loader = loader,
                files = files,
                remuxer = remuxer,
                retry = retryPolicy,
                limiter = limits,
                onFirstBytes = onFirstBytes,
                onConnecting = onConnecting,
            )
        } else {
            val share = host?.let(hostConnections::of) ?: HostConnections.Host()
            DownloadTask(
                id = id,
                store = store,
                client = transfers,
                prober = prober,
                files = files,
                retry = retryPolicy,
                limiter = limits,
                onFirstBytes = onFirstBytes,
                knownConnectionLimit = share.limit,
                onConnectionLimit = share::learn,
                host = share,
                onConnecting = onConnecting,
            )
        }
        // The job is in place before the task is visible to pause, cancel or reconcile. Atomic: stopped
        // before its first line ran, it still says that it ended; otherwise it would count as running for good.
        val visible = CompletableDeferred<Unit>()
        r.job = scope.launch(start = CoroutineStart.ATOMIC) {
            val result = runCatching {
                visible.await()
                r.task.run()
            }
            withContext(NonCancellable) { onTaskEnded(r, result) }
        }
        running[id] = r
        // Started again (a save that failed, retried): any "more" asked for as it last finished is in its row.
        moreAfterFinish.remove(id)
        _busy.value = true
        clockNeeded.trySend(Unit)
        visible.complete(Unit)
    }

    /**
     * Deletes what a torrent kept in app storage (always: it is the download's own) and, when
     * [filesToo], its files where they were written or copied: its own files by its list (and its
     * part file of skipped pieces), then the folders they leave empty, or the document made for it
     * in a picked folder. A folder of the same name that held other files keeps them. Without its
     * list (one that came with a backup) its files can't be told from others: they stay.
     */
    private fun deleteTorrentContent(d: DownloadEntity, filesToo: Boolean): FileRemoval {
        val scratch = files.torrentScratch(d.id)
        scratch.deleteRecursively()
        if (!filesToo) return FileRemoval.DELETED
        val final = d.finalPath
        if (final != null && final.startsWith("content://")) {
            files.deleteTorrentDocument(final)
            return FileRemoval.DELETED
        }
        val meta = torrents?.storedMeta(d.id)
            ?: return if (final != null && java.io.File(final).exists()) FileRemoval.LEFT_ON_DEVICE else FileRemoval.DELETED
        if (final != null && !java.io.File(final).startsWith(scratch)) {
            val root = java.io.File(final)
            val parent = root.parent ?: return FileRemoval.LEFT_ON_DEVICE
            files.deleteTorrentFiles(parent, meta.files.map { f -> if (meta.rootIsFolder) "${root.name}/${f.path}" else root.name } + meta.partsFile)
            files.removeOwnTorrentDir(java.io.File(parent), meta.root)
        } else {
            // Not finished: in the folder it is being written in.
            val dir = d.partLocation?.takeIf { !java.io.File(it).startsWith(scratch) } ?: return FileRemoval.DELETED
            // Those that were there before it started are the user's: cancelling it leaves them.
            files.deleteTorrentFiles(dir, meta.allOnDisk() - torrents?.existingBefore(d.id).orEmpty())
            files.removeOwnTorrentDir(java.io.File(dir), meta.root)
        }
        return FileRemoval.DELETED
    }

    /**
     * Torrents go another way now (the proxy): the running ones stop and start again as they were,
     * so no peer stays connected the old way. One checking its files has no peers to drop.
     */
    private fun restartTorrents() {
        running.values.forEach { r ->
            val task = r.task as? com.tailrace.app.engine.torrent.TorrentTask ?: return@forEach
            if (task.state?.checking != null) return@forEach
            if (task.finishAfterCheck) finishAfterCheck += r.id
            r.stop(StopReason.PROXY)
        }
    }

    private fun hasAllParts(d: DownloadEntity): Boolean = d.kind == DownloadKind.STREAM && StreamTask.hasAllParts(files.streamDir(d.id))

    /**
     * Moves the download to its next state *before* forgetting the task. Otherwise a reconcile in
     * between would see a "downloading" item that isn't running and start it a second time.
     */
    private suspend fun onTaskEnded(r: Running, result: Result<DownloadEntity>) {
        val id = r.id
        mutex.withLock {
            countTime(r)
            result.onSuccess { done ->
                if (r.stopReason == StopReason.REMOVED) return@onSuccess
                val next = if (needsVerify(done)) DownloadStatus.VERIFYING else DownloadStatus.PUBLISHING
                // The files it finished by, against the row's now: a file asked for again since then
                // (its change came too late for the task) is fetched once it is saved.
                val finished = (r.task as? com.tailrace.app.engine.torrent.TorrentTask)?.finished
                var wantsMore = false
                val updated = store.update(id) {
                    if (it.status !in keepRunning) return@update it
                    wantsMore = finished != null &&
                        com.tailrace.app.engine.torrent.PriorityPlan.wantsMore(finished.priorities, it.torrentFilePriorities)
                    if (next == DownloadStatus.VERIFYING) {
                        it.copy(status = DownloadStatus.VERIFYING, verifyState = VerifyState.VERIFYING)
                    } else {
                        it.copy(status = DownloadStatus.PUBLISHING)
                    }
                }
                if (updated?.status == next) {
                    if (wantsMore) moreAfterFinish += id
                    launchFinish(id, verify = next == DownloadStatus.VERIFYING)
                }
                // A stream's pieces stay until the download is finished ([publish]) or removed: if
                // the save fails, a retry combines them again instead of downloading them again.
            }
            result.onFailure { e ->
                when {
                    e is CancellationException -> if (r.stopReason == null) {
                        // The engine itself was shut down: leave it queued so it resumes next time.
                        store.update(id) { if (it.status in keepRunning) it.copy(status = DownloadStatus.QUEUED) else it }
                    }
                    // The silent retries ran out. With no usable network that isn't the download's
                    // fault: wait for it (see below). Otherwise it fails and the user decides.
                    e is TransferException && e.retryable -> failOrWaitForNetwork(id, e)
                    // Paused or removed at the same moment: the user's choice stands (as in failOrWaitForNetwork).
                    e is TransferException -> {
                        store.update(id) {
                            if (it.status in keepRunning) it.copy(status = DownloadStatus.FAILED, error = e.error, errorDetail = e.message) else it
                        }
                    }
                    else -> {
                        store.update(id) {
                            if (it.status in keepRunning) {
                                it.copy(status = DownloadStatus.FAILED, error = DownloadError.UNKNOWN, errorDetail = e.toString())
                            } else {
                                it
                            }
                        }
                    }
                }
            }
            running.remove(id)
        }
        _live.update { it - id }
        _torrentLive.update { it - id }
        wake.tryEmit(Unit)
    }

    /**
     * Adds to its row how long [r] ran since the last time: when it ends, and now and then while it
     * runs, as the app may be stopped. A torrent that shares has its files already: that isn't counted.
     */
    private suspend fun countTime(r: Running) {
        val now = time.nowMs()
        val from = r.countedTo
        r.countedTo = now
        store.update(r.id) {
            val ran = (minOf(now, it.completedAt ?: now) - from).coerceAtLeast(0)
            if (it.activeMs == null || ran == 0L) it else it.copy(activeMs = it.activeMs + ran)
        }
    }

    /**
     * A connection problem outlasted the silent retries. A dropped Wi-Fi can fail a request before
     * the network monitor has said so, so look at the network now: without one (or without the
     * unmetered one a Wi-Fi-only download needs) the download waits for it and resumes by itself;
     * with one, the download failed and the user presses Retry.
     */
    private suspend fun failOrWaitForNetwork(id: Long, e: TransferException) {
        val net = network.state.value
        store.update(id) {
            // Paused or removed at the same moment: the user's choice stands.
            if (it.status !in keepRunning) return@update it
            if (!net.allows(it)) {
                it.copy(status = DownloadStatus.WAITING_FOR_NETWORK, error = null, errorDetail = null)
            } else {
                it.copy(status = DownloadStatus.FAILED, error = e.error, errorDetail = e.message)
            }
        }
    }

    private fun needsVerify(d: DownloadEntity): Boolean =
        d.autoVerify && d.hashAlgorithm != null && !d.expectedHash.isNullOrBlank()

    /**
     * A quarantine lifted by the user (Keep anyway, a corrected hash): publishes the file. The check
     * that quarantined it may still be winding up (its job ends a moment after the status is
     * written, and the user, or a test, can act on the status at once): [launchFinish] would see
     * that job and do nothing, so the file stayed quarantined for good. Waits for it first instead,
     * and for any other: as it ends, [reconcile] can start one more check from a list that still says
     * "verifying" (it finds nothing to do, but it is there). [Finisher.publish] then saves the file
     * only if it is still waiting to be saved, so a release that comes after the file was saved
     * anyway does nothing.
     */
    private fun releaseQuarantine(id: Long) {
        if (launchFinish(id, verify = false)) return
        scope.launch {
            do {
                finishing[id]?.join()
            } while (!launchFinish(id, verify = false))
        }
    }

    /**
     * Runs the after-transfer steps once per download: verify (optional), then publish. False when
     * they already run for it, and nothing was started.
     */
    private fun launchFinish(id: Long, verify: Boolean): Boolean {
        if (finishing.containsKey(id)) return false
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (verify && !finisher.verifyBeforePublish(id)) return@launch
                // Only the call that completed it: a second Keep anyway, or a reconcile that read
                // the list before the first save ended, would unpack an archive twice.
                if (!finisher.publish(id)) return@launch
                // A torrent asked for more as it finished: it goes on for it, and says it is done then.
                if (moreAfterFinish.remove(id)) return@launch fetchMore(id)
                // Still "busy" meanwhile, so the host and its wake lock stay while an archive unpacks.
                store.get(id)?.takeIf { it.status == DownloadStatus.COMPLETED }?.let { done ->
                    try {
                        completion.onCompleted(done)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // An action that failed says so itself; the download is complete all the same.
                    }
                }
            } finally {
                finishing.remove(id, job)
                finisher.clearProgress(id)
                wake.tryEmit(Unit)
            }
        }
        if (finishing.putIfAbsent(id, job) != null) {
            job.cancel()
            return false
        }
        finishingNow.update { it + 1 }
        job.invokeOnCompletion { finishingNow.update { it - 1 } }
        clockNeeded.trySend(Unit)
        job.start()
        return true
    }

    /**
     * Parks a download (so reconcile won't restart it) and waits for its task to stop, before
     * changing its segments or URL.
     */
    private suspend fun holdAndStop(id: Long) {
        store.update(id) { if (it.status in wantsToRun || it.status in parked) it.copy(status = DownloadStatus.PAUSED) else it }
        stopAndWait(id, StopReason.USER)
        // A manual check still reading the file would write its result onto the changed download.
        hashJobs.remove(id)?.cancelAndJoin()
    }

    private suspend fun stopAndWait(id: Long, reason: StopReason) {
        val r = running[id] ?: return
        r.stop(reason)
        r.job.join()
    }

    private fun requestHosts(list: List<DownloadEntity>) {
        for (kind in NetworkKind.entries) {
            val pendingOfKind = list.filter { it.status in Admission.pending && it.networkKind == kind }
            if (pendingOfKind.isEmpty()) continue
            if ((hostCounts[kind]?.get() ?: 0) > 0) continue
            val now = time.nowMs()
            if (now - (lastHostRequest[kind] ?: Long.MIN_VALUE / 2) < HOST_REQUEST_INTERVAL_MS) continue
            lastHostRequest[kind] = now
            val estimate = if (pendingOfKind.all { it.totalBytes != null }) {
                pendingOfKind.sumOf { (it.totalBytes ?: 0) - it.downloadedBytes }.coerceAtLeast(0)
            } else {
                null
            }
            host.ensureRunning(kind, estimate)
        }
    }

    private fun scheduleWake(atMs: Long?) {
        // The same time again is left alone only while its timer still waits. A timer that fired
        // a little early (it counts on the monotonic clock, the plan on the wall clock) found
        // nothing due yet, and the start would otherwise wait for the alarm.
        if (atMs == scheduledWakeAt) return
        scheduledWake?.cancel()
        scheduledWakeAt = atMs
        if (atMs == null) return
        scheduledWake = scope.launch {
            delay((atMs - time.nowMs()).coerceAtLeast(0))
            // Spent before it says so: the plan it sets off may run at once on another thread, and
            // if this timer still counted as waiting, the same time planned again would arm nothing.
            if (scheduledWakeAt == atMs) scheduledWakeAt = null
            wake.tryEmit(Unit)
        }
    }

    /**
     * Gives file downloads (together) and each torrent their part of Settings' speed limit, by what
     * each used of its last one. A torrent that has all it wants only shares: it takes no part.
     */
    private fun shareSpeedLimit() {
        val limit = speedLimit
        val torrents = running.values.filter { r -> (r.task as? com.tailrace.app.engine.torrent.TorrentTask)?.wantsMore == true }
        torrentShares.keys.retainAll(torrents.mapTo(HashSet()) { it.id })
        if (limit <= 0 || torrents.isEmpty()) {
            torrentShares.clear()
            limiter.bytesPerSecond = limit
            return
        }
        val files = running.values.filter { it.task !is com.tailrace.app.engine.torrent.TorrentTask }
        val uses = listOf(SpeedShare.Use(files.sumOf { it.meter.bytesPerSecond() }, limiter.bytesPerSecond.takeIf { files.isNotEmpty() } ?: limit)) +
            torrents.map { SpeedShare.Use((it.task as com.tailrace.app.engine.torrent.TorrentTask).downloadBytesPerSecond, torrentShares[it.id] ?: 0) }
        val shares = SpeedShare.split(limit, uses)
        limiter.bytesPerSecond = shares.first()
        torrents.forEachIndexed { i, r -> torrentShares[r.id] = shares[i + 1] }
    }

    /** What torrent [id] may take: its part of Settings' limit, or its own limit ([own], 0: none) when that is lower. */
    private fun torrentLimit(id: Long, own: Long): Long {
        val shared = when {
            speedLimit <= 0 -> 0
            // Just started: an equal part until it is counted, within a second.
            else -> torrentShares[id] ?: (speedLimit / (torrentShares.size + 2)).coerceAtLeast(1)
        }
        return listOf(shared, own).filter { it > 0 }.minOrNull() ?: 0
    }

    private fun publishLive() {
        _busy.value = running.isNotEmpty() || finishing.isNotEmpty() || hashJobs.isNotEmpty()
        shareSpeedLimit()
        if (running.isEmpty()) {
            if (_live.value.isNotEmpty()) _live.value = emptyMap()
            if (_torrentLive.value.isNotEmpty()) _torrentLive.value = emptyMap()
            return
        }
        val now = time.nowMs()
        // One that still reads how far it was is left out: the screens show what was saved until then.
        _live.value = running.values.filter { it.task.isCounted }.associate { r ->
            val done = r.task.downloadedBytes
            r.meter.record(now, done)
            val remaining = r.task.totalBytes?.let { it - done }
            val torrent = r.task as? com.tailrace.app.engine.torrent.TorrentTask
            // A torrent's speed is libtorrent's own: its byte count only moves when the task polls it,
            // out of step with this clock, and measured from it the speed would jump up and down.
            val speed = torrent?.downloadBytesPerSecond ?: r.meter.bytesPerSecond()
            val eta = r.eta.update(now, speed, remaining)
            r.id to LiveStats(speed, eta, done, torrent?.uploadBytesPerSecond ?: 0, torrent?.totalBytes, r.task.segments, r.history.record(now, speed))
        }
        _recentSpeeds.value = totalHistory.record(now, _live.value.values.sumOf { it.bytesPerSecond })
        // The torrents' files, peers and pieces change on the same beat.
        _torrentLive.value = running.values.mapNotNull { r -> (r.task as? com.tailrace.app.engine.torrent.TorrentTask)?.state?.let { r.id to it } }.toMap()
    }

    /**
     * Early versions hid a swiped row for 30 seconds before deleting it; one that was hidden
     * when the app was updated or killed is cleaned up here. A finished file stays where it was saved.
     */
    private suspend fun purgeDeleted() {
        store.deletedBefore(time.nowMs() - LEGACY_UNDO_WINDOW_MS).forEach { d ->
            files.delete(d)
            store.delete(d.id)
        }
    }

    /** Versions before 0.6 kept unfinished data in app storage; it moves into the destination once. */
    private suspend fun migrateLegacyParts() {
        store.observeAll().first().filter { it.status != DownloadStatus.COMPLETED && it.partLocation == null }.forEach { d ->
            val location = try {
                withContext(Dispatchers.IO) { files.migrateLegacy(d) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nowhere to put it (folder access revoked, no space): the download starts over.
                null
            } ?: return@forEach
            store.update(d.id) { it.copy(partLocation = location) }
        }
    }

    companion object {
        /** [hoursWakeAt] before anything was asked for: no time there is. */
        private const val NOT_ASKED = Long.MIN_VALUE

        /** The scheduler's id for the opening of the download hours: no download's. */
        internal const val HOURS_WAKE_ID = -1L
        private const val LIVE_INTERVAL_MS = 1_000L
        private const val IDLE_BEATS = 5

        /** How often the time a download runs is written down while it does. */
        private const val COUNT_TIME_MS = 30_000L
        private const val NANOS_PER_MS = 1_000_000L
        private const val HOST_REQUEST_INTERVAL_MS = 15_000L
        private const val LEGACY_UNDO_WINDOW_MS = 30_000L

        private val keepRunning = setOf(
            DownloadStatus.CONNECTING,
            DownloadStatus.DOWNLOADING,
            DownloadStatus.SEEDING,
            DownloadStatus.PROCESSING,
            DownloadStatus.VERIFYING,
            DownloadStatus.PUBLISHING,
        )

        /** The transfer is over: only checking, saving or nothing is left. */
        private val finishedTransfer = setOf(DownloadStatus.VERIFYING, DownloadStatus.PUBLISHING, DownloadStatus.COMPLETED)

        /** Transferred and being checked or saved: not running, not finished yet. */
        private val finishingTransfer = setOf(DownloadStatus.VERIFYING, DownloadStatus.PUBLISHING)
        private val wantsToRun = setOf(DownloadStatus.QUEUED, DownloadStatus.CONNECTING, DownloadStatus.DOWNLOADING, DownloadStatus.PROCESSING, DownloadStatus.SEEDING)

        /** "address:port" or "[v6 address]:port" as (address, port); null for anything else. */
        fun parsePeer(text: String): Pair<String, Int>? {
            val t = text.trim()
            val (host, port) = if (t.startsWith("[")) {
                val end = t.indexOf(']').takeIf { it > 0 } ?: return null
                t.substring(1, end) to t.substring(end + 1).removePrefix(":")
            } else {
                if (t.count { it == ':' } != 1) return null
                t.substringBefore(':') to t.substringAfter(':')
            }
            val p = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return if (host.isNotBlank()) host to p else null
        }

        /** A magnet link without tracker [url] (its `tr=` parameter, however it was encoded). */
        fun withoutTracker(magnet: String, url: String): String {
            val query = magnet.substringAfter('?', "")
            if (query.isEmpty()) return magnet
            val kept = query.split('&').filterNot { part ->
                part.startsWith("tr=", ignoreCase = true) &&
                    runCatching { java.net.URLDecoder.decode(part.substring(3), "UTF-8") }.getOrDefault(part.substring(3)) == url
            }
            return magnet.substringBefore('?') + "?" + kept.joinToString("&")
        }

        /** What the queue may start: wanting to run, or waiting for a network. */
        private val startable = wantsToRun + DownloadStatus.WAITING_FOR_NETWORK + Admission.powerWaits

        /** Waiting on something other than the queue: the network. */
        private val parked = setOf(DownloadStatus.WAITING_FOR_NETWORK, DownloadStatus.WAITING_FOR_VPN) + Admission.powerWaits
        private val pausable = setOf(
            DownloadStatus.SCHEDULED,
            DownloadStatus.QUEUED,
            DownloadStatus.CONNECTING,
            DownloadStatus.DOWNLOADING,
            DownloadStatus.WAITING_FOR_NETWORK,
            DownloadStatus.WAITING_FOR_CHARGER,
            DownloadStatus.WAITING_FOR_BATTERY,
            DownloadStatus.WAITING_FOR_HOURS,
            DownloadStatus.WAITING_FOR_VPN,
            DownloadStatus.SEEDING,
        )
        private data class ScheduleKey(
            val id: Long,
            val status: DownloadStatus,
            val kind: DownloadKind,
            val queueOrder: Long,
            val wifiOnly: Boolean,
            val scheduledAt: Long?,
            val speedLimit: Long,
        )

        private val resumable = setOf(
            DownloadStatus.PAUSED,
            DownloadStatus.FAILED,
            DownloadStatus.WAITING_FOR_NETWORK,
            DownloadStatus.WAITING_FOR_CHARGER,
            DownloadStatus.WAITING_FOR_BATTERY,
            DownloadStatus.WAITING_FOR_HOURS,
            DownloadStatus.WAITING_FOR_VPN,
            DownloadStatus.SCHEDULED,
        )
    }
}
