package com.tailrace.app.engine.torrent

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.code
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.TorrentState
import com.tailrace.app.engine.DiskErrors
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.PartFiles
import com.tailrace.app.engine.SharingTask
import com.tailrace.app.engine.TransferException
import com.tailrace.app.engine.TransferTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.Priority
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.swig.status_flags_t
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One torrent download: added to the shared [TorrentSession] when it starts, taken out (with its
 * resume data saved) when it stops, so the engine pauses, queues and cancels it like any other.
 *
 * It ends when every wanted piece is in and, if its sharing goal (its own, else Settings') says to
 * share, once it has sent enough (status [DownloadStatus.SEEDING] meanwhile) or the user says stop.
 * It writes in its folder by path; a picked folder it can't write in gets a copy when it is
 * finished (it shares from its own copy in app storage meanwhile).
 */
class TorrentTask(
    private val id: Long,
    private val store: DownloadStore,
    private val session: TorrentSession,
    private val files: PartFiles,
    /** How long to share once finished (Settings → Torrents), read when it finishes. */
    private val seedGoal: suspend () -> SeedGoal,
    /** This download's own speed cap, bytes per second; 0 is none. */
    private val ownLimit: () -> Long,
    private val onFirstBytes: () -> Unit,
    /** For web sources (HTTP); none in tests. */
    private val client: okhttp3.OkHttpClient? = null,
    /** Check its files against the hashes as soon as it starts ("Check files" while it wasn't running). */
    recheckFirst: Boolean = false,
    /** Its files are a copy in a picked folder: copied back to app storage first, to check them there. */
    private val restoreFirst: Boolean = false,
    /** Started only to check a finished torrent: once whole again it finishes, whatever the sharing goal. */
    val finishAfterCheck: Boolean = false,
) : TransferTask, SharingTask {
    private val recheckRequested = AtomicBoolean(recheckFirst)
    private val storage = TorrentStorage(id, store, session, files)
    private val webSeedsChanged = AtomicBoolean(true)
    /** Links to single files: libtorrent fetches from them through the local web server ([LocalLinks]). */
    private val localLinks = LocalLinks(session)
    private var seedRows: List<com.tailrace.app.data.db.WebSeedEntity> = emptyList()

    /** "Check files": libtorrent reads every piece on disk again and fetches what fails. */
    fun recheck() = recheckRequested.set(true)

    /** Web sources were added or removed. */
    fun webSeedsChanged() = webSeedsChanged.set(true)

    /** What it is doing now (files, peers, pieces), read by the engine on its once-a-second beat. */
    @Volatile
    var state: TorrentState? = null
        private set

    /** libtorrent's download rate (payload, smoothed), bytes per second. */
    @Volatile
    var downloadBytesPerSecond: Long = 0
        private set

    @Volatile
    override var downloadedBytes: Long = 0
        private set

    @Volatile
    override var isCounted: Boolean = false
        private set

    @Volatile
    override var totalBytes: Long? = null
        private set

    /** Not all it wants is here (or how much that is isn't known yet): it takes part in the speed limit. */
    val wantsMore: Boolean get() = totalBytes?.let { downloadedBytes < it } ?: true

    @Volatile
    var uploadBytesPerSecond: Long = 0
        private set

    private val stopSharing = AtomicBoolean(false)
    /** The row changed (priorities, order, caps): read again on the next beat, never handed in. */
    private val settingsDirty = AtomicBoolean(false)

    override fun retryNow() {
        // Peers are found again by libtorrent itself; a new network is announced at once.
        handle?.takeIf { it.isValid }?.let { runCatching { it.forceReannounce() } }
    }

    override fun stopSharing() {
        stopSharing.set(true)
        // Now, not at the next beat (up to a second): Pause answers at once.
        wake.trySend(Unit)
    }

    /** Trackers or peers were changed: the resume data is saved on the next beat, so they last. */
    private val resumeSoon = AtomicBoolean(false)

    /** What its file says of itself (comment, maker, date), read once from its resume data. */
    @Volatile
    private var fileFacts: com.tailrace.app.domain.model.TorrentLive? = null

    /**
     * Its trackers, peers and file details now, for the details screen (read only while that is
     * shown); null while it isn't in the session.
     */
    fun live(): com.tailrace.app.domain.model.TorrentLive? {
        val h = handle?.takeIf { it.isValid } ?: return null
        val status = runCatching { h.status() }.getOrNull() ?: return null
        val facts = fileFacts ?: session.records.liveFromResume(id)?.also { fileFacts = it }
        val private = runCatching { h.torrentFile()?.isPrivate }.getOrNull() ?: facts?.isPrivate ?: false
        val sources = session.peerSources
        return com.tailrace.app.domain.model.TorrentLive(
            trackers = runCatching { h.trackers() }.getOrDefault(emptyList()).map(TorrentPeers::trackerOf),
            peers = runCatching { h.peerInfo() }.getOrDefault(emptyList()).filter { !session.isLocalPeer(it.ip()) }.map(TorrentPeers::peerOf),
            dht = sources.dht && !private,
            pex = sources.pex && !private,
            lsd = sources.lsd && !private,
            comment = facts?.comment,
            createdBy = facts?.createdBy,
            createdAt = facts?.createdAt,
            isPrivate = private,
            savePath = runCatching { h.savePath() }.getOrNull(),
            availability = status.distributedCopies().takeIf { it >= 0 },
            // libtorrent4j gives these in milliseconds (a stopped torrent's resume data has seconds).
            activeSeconds = status.activeDuration() / 1000,
            seedingSeconds = status.seedingDuration() / 1000,
            running = true,
        )
    }

    /** Trackers added (each link once). */
    fun addTrackers(urls: List<String>) {
        val h = handle?.takeIf { it.isValid } ?: return
        val known = runCatching { h.trackers().map { it.url() } }.getOrDefault(emptyList()).toSet()
        urls.filter { it !in known }.forEach { runCatching { h.addTracker(org.libtorrent4j.AnnounceEntry(it)) } }
        resumeSoon.set(true)
    }

    /** A tracker taken off, or changed to [replacement] (in its tier). */
    fun removeTracker(url: String, replacement: String?) {
        val h = handle?.takeIf { it.isValid } ?: return
        val now = runCatching { h.trackers() }.getOrNull() ?: return
        val kept = now.mapNotNull { entry ->
            when {
                entry.url() != url -> entry
                replacement == null -> null
                else -> org.libtorrent4j.AnnounceEntry(replacement).also { it.tier(entry.tier().toShort()) }
            }
        }
        runCatching { h.replaceTrackers(kept) }
        resumeSoon.set(true)
    }

    /** Saves its resume data now (for its `.torrent` file, with the trackers as they are). */
    suspend fun saveResumeNow() {
        handle?.takeIf { it.isValid }?.let { saveResume(it) }
    }

    /** Every tracker asked for peers now. */
    fun reannounce() {
        handle?.takeIf { it.isValid }?.let { runCatching { it.forceReannounce() } }
    }

    /** Connects to the peer at [host]:[port]. False when the address isn't one. */
    fun addPeer(host: String, port: Int): Boolean {
        val h = handle?.takeIf { it.isValid } ?: return false
        return connect(h, host, port)
    }

    private fun connect(h: TorrentHandle, host: String, port: Int): Boolean {
        val error = org.libtorrent4j.swig.error_code()
        val address = org.libtorrent4j.swig.address.from_string(host, error)
        if (error.value() != 0) return false
        return runCatching { h.swig().connect_peer(org.libtorrent4j.swig.tcp_endpoint(address, port)) }.isSuccess
    }

    override fun settingsChanged() {
        settingsDirty.set(true)
        // Taken up now, not at the next beat: peers and web sources switch pieces at once.
        wake.trySend(Unit)
    }

    /** Cuts the wait between two beats short (a setting changed). */
    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    @Volatile
    private var handle: TorrentHandle? = null

    /** What it ended finished by, once it has: the file priorities libtorrent had then. */
    class Finished(val priorities: String?)

    /**
     * Set as it ends finished. A file asked for again in the moment between that and the engine
     * marking it finished is still fetched: the engine compares these priorities with the row's.
     * They are the ones libtorrent was given (the plan's), not the row's as it was last read: a
     * row read later (the folder copy's save reads it again) may already hold the newer choice.
     */
    @Volatile
    var finished: Finished? = null
        private set

    override suspend fun run(): DownloadEntity {
        var d = store.get(id) ?: throw CancellationException("download $id is gone")
        // Until the first status is read, what was saved: the screens never see a count from zero
        // against a total (a resume would show 0%, or a stale total another figure).
        downloadedBytes = d.downloadedBytes
        totalBytes = d.totalBytes
        isCounted = true
        // Decided before its folder: the copy may be checked where it is, or in app storage.
        if (restoreFirst) d = storage.restoreCopy(d) { state = TorrentState(infoHash = d.torrentInfoHash.orEmpty(), checking = 0f) }
        d = storage.moveIntoFolder(d)
        val firstStart = d.partLocation == null && d.finalPath == null || session.records.isFolderUndecided(id)
        var dir = files.torrentDir(d)
        // Decided before libtorrent sees the folder: files there under its name aren't its own.
        if (firstStart) dir = storage.startingDir(dir)
        if (d.partLocation != dir.absolutePath) d = store.update(id) { it.copy(partLocation = dir.absolutePath) } ?: d
        // Settings changed while it got ready (a copy restored, a folder moved into) count from the
        // moment it is added, not a beat later.
        settingsDirty.set(false)
        d = store.get(id) ?: d
        val params = paramsFor(d, dir)
        val info = params.torrentInfo
        if (info == null) {
            session.records.setFolderUndecided(id, true)
        } else if (session.records.isFolderUndecided(id)) {
            // Stopped just as its file list came: its name and size weren't taken from it, its folder was above.
            d = metadataArrived(info, d)
            session.records.setFolderUndecided(id, false)
        }
        var h = session.add(params)
        handle = h
        addedWith(params, d)
        // One left from its last run (an alert that came as it stopped) isn't this run's.
        session.takeFileError(h)
        session.takeLocalSeedBans(h)
        var hadMetadata = params.torrentInfo != null
        // Its files were opened just now: a check asked for at the start needs no re-adding.
        var freshHandle = true
        var firstBytes = false
        var lastResume = System.currentTimeMillis()
        var finishedAt: Long? = null
        // It had everything before (it shares, or was finished when a check was asked for): if it
        // turns out not to any more, that is a download again.
        var hadAll = d.status == DownloadStatus.SEEDING
        // Since when every file has been left out.
        var idleSince: Long? = null
        var markedSeeding = d.status == DownloadStatus.SEEDING
        // Asked for a check: libtorrent starts it a moment later, and until it is seen to run its
        // "finished" is the one from before the check.
        var checkAskedAt: Long? = null
        // Web sources fetch alongside the task, and stop with it.
        val fetchScope = kotlinx.coroutines.CoroutineScope(
            kotlin.coroutines.coroutineContext + kotlinx.coroutines.SupervisorJob(kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]) +
                // A web source's failure is its own: never the app's.
                kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("TorrentTask", "web source of $id failed", e) },
        )
        try {
            // In here, as it can be stopped while it saves: the torrent is then taken out of the session below.
            d = withItsRealHash(params, d)
            applyFlags(h, d)
            while (true) {
                if (recheckRequested.get() && hadMetadata && h.torrentFile() != null) {
                    recheckRequested.set(false)
                    // Taken out of the session and added again: libtorrent closes its files and
                    // opens them anew, so the check reads what is on disk now (files it kept open
                    // can read as they were on shared storage, and damage would go unseen).
                    if (!freshHandle) {
                        saveResume(h)
                        session.remove(h)
                        val again = paramsFor(d, dir)
                        h = session.add(again)
                        handle = h
                        addedWith(again, d)
                        // The links' seed is given to the new handle afresh.
                        localLinks.handleReplaced()
                    }
                    applyFlags(h, d)
                    session.takeChecked(h)
                    withContext(Dispatchers.IO) { h.forceRecheck() }
                    if (finishedAt != null) hadAll = true
                    finishedAt = null
                    checkAskedAt = System.currentTimeMillis()
                }
                freshHandle = false
                val status = withContext(Dispatchers.IO) { h.status(if (piecesKnown) status_flags_t() else TorrentHandle.QUERY_PIECES) }
                val checkingNow = status.state().isChecking
                if (checkingNow || checkAskedAt != null && session.takeChecked(h)) checkAskedAt = null
                val awaitingCheck = checkAskedAt?.let { System.currentTimeMillis() - it < CHECK_START_MS } == true
                if (!awaitingCheck) checkAskedAt = null
                val checking = checkingNow || awaitingCheck
                val failed = status.errorCode()?.takeIf { it.isError }?.let { TorrentSession.FileError(it.value, it.message) }
                    ?: session.takeFileError(h)
                failed?.let { error ->
                    val full = error.code == ENOSPC || com.tailrace.app.engine.DiskErrors.isOutOfSpace(error.message)
                    // Android's storage says EPERM, as often as EACCES, for a file it won't let the app make.
                    val denied = error.code == EACCES || error.code == EPERM ||
                        error.message.contains("Permission denied", ignoreCase = true) || error.message.contains("not permitted", ignoreCase = true)
                    val reason = when {
                        full -> DownloadError.STORAGE_FULL
                        denied && files.lostFolderAccess(d) -> DownloadError.FOLDER_NOT_ALLOWED
                        else -> DownloadError.SAVE_FAILED
                    }
                    throw TransferException(reason, retryable = false, message = error.message)
                }
                if (status.hasMetadata() && !hadMetadata) {
                    hadMetadata = true
                    d = h.torrentFile()?.let { metadataArrived(it, d) } ?: d
                    applyFlags(h, d)
                    saveResume(h)
                    // Its name is known only now. Nothing was written so far (see [paramsFor]).
                    val own = storage.startingDir(dir)
                    if (own == dir) {
                        session.records.setFolderUndecided(id, false)
                        withContext(Dispatchers.IO) { h.unsetFlags(TorrentSession.TorrentFlagsUploadMode) }
                    } else {
                        session.remove(h)
                        dir = own
                        d = store.update(id) { it.copy(partLocation = own.absolutePath) } ?: d
                        session.records.setFolderUndecided(id, false)
                        val again = paramsFor(d, dir)
                        h = session.add(again)
                        handle = h
                        addedWith(again, d)
                        localLinks.handleReplaced()
                        hadMetadata = again.torrentInfo != null
                        applyFlags(h, d)
                        continue
                    }
                }
                if (settingsDirty.getAndSet(false)) {
                    goal = null
                    // The row as it is now: settings changed quickly one after another are taken
                    // as the last one left them, whatever order their writes finished in.
                    d = store.get(id) ?: d
                    applyFlags(h, d)
                }
                // Whether this beat's status already goes by the row's file priorities: until it
                // does, it says nothing of finished or not (a file skipped and wanted again in quick
                // succession could otherwise end the torrent without it).
                val settled = reconcile(h, d, checking = checking, seeding = status.isSeeding) && !settingsDirty.get()
                val limit = ownLimit().coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                if (limitGiven != h to limit) {
                    withContext(Dispatchers.IO) { h.setDownloadLimit(limit) }
                    limitGiven = h to limit
                }
                publishProgress(status, checking)
                uploadBytesPerSecond = status.uploadPayloadRate().toLong()
                // libtorrent counts the web sources' bytes with the peers' (they are peers to it).
                downloadBytesPerSecond = status.downloadPayloadRate().toLong()
                localLinks.measure(System.currentTimeMillis())
                localLinks.banned(session.takeLocalSeedBans(h))
                if (!firstBytes && status.downloadPayloadRate() > 0) {
                    firstBytes = true
                    onFirstBytes()
                }
                // Nothing to fetch: every file asked for is empty (it is finished as it is), or none is asked for.
                val nothingToFetch = settled && !checking && status.hasMetadata() && status.totalWanted() == 0L
                val onlyEmptyFiles = nothingToFetch && makeEmptyFiles(d, dir)
                val doneNow = status.hasMetadata() && (status.isFinished && status.totalWanted() > 0 || onlyEmptyFiles)
                if (nothingToFetch && !onlyEmptyFiles) {
                    val since = idleSince ?: System.currentTimeMillis().also { idleSince = it }
                    // Not at once: files are often unticked and others ticked in turn.
                    if (System.currentTimeMillis() - since >= NOTHING_WANTED_MS) {
                        store.update(id) { if (it.status in sharingFrom) it.copy(status = DownloadStatus.PAUSED) else it }
                    }
                } else {
                    idleSince = null
                }
                peersAcrossFinish(h, d, status, checking)
                syncWebSeeds(h, fetchScope, run = status.hasMetadata() && !doneNow && !checking)
                state = withContext(Dispatchers.IO) { stateOf(h, status, d, checking = checking, checkingNow = checkingNow) }

                val done = !checking && settled && doneNow
                if (!doneNow && !checking && settled && status.hasMetadata() && (finishedAt != null || hadAll)) {
                    // A check found damage (or more was asked for): it downloads again, and is
                    // finished (announced, shared) again once it has it all.
                    finishedAt = null
                    hadAll = false
                    markedSeeding = false
                    d = storage.copyAgain(h, d)
                    // Downloading again: it is finished anew (and listed by then) once it has it all.
                    store.update(id) { if (it.status == DownloadStatus.SEEDING) it.copy(status = DownloadStatus.DOWNLOADING, completedAt = null) else it }
                }
                if (done) {
                    if (finishedAt == null) {
                        finishedAt = System.currentTimeMillis()
                        hadAll = false
                        saveResume(h)
                        d = storage.exportOnce(h, d)
                    }
                    // It shares from the files it wrote (a picked folder's: from its own copy in app storage).
                    val goal = if (finishAfterCheck) SeedGoal.OFF else goalNow()
                    val ratio = status.allTimeUpload().toFloat() / status.totalWanted().coerceAtLeast(1)
                    if (goal == SeedGoal.OFF || onlyEmptyFiles || goal.reached(ratio) || stopSharing.get()) {
                        // A change that came in during this beat is taken up first: it may want more.
                        if (settingsDirty.get()) continue
                        finished = Finished(planFrom?.first ?: d.torrentFilePriorities)
                        break
                    }
                    // Finished from here on (its row stays with the finished ones while it shares).
                    if (!markedSeeding) {
                        val finished = finishedAt
                        store.update(id) { if (it.status in sharingFrom) it.copy(status = DownloadStatus.SEEDING, completedAt = it.completedAt ?: finished) else it }
                        markedSeeding = true
                    }
                }
                if (resumeSoon.getAndSet(false) || System.currentTimeMillis() - lastResume > RESUME_EVERY_MS) {
                    lastResume = System.currentTimeMillis()
                    saveResume(h)
                }
                kotlinx.coroutines.withTimeoutOrNull(POLL_MS) { wake.receive() }
            }
            return store.update(id) {
                it.copy(downloadedBytes = downloadedBytes, totalBytes = totalBytes ?: it.totalBytes)
            } ?: throw CancellationException("download $id is gone")
        } finally {
            withContext(NonCancellable) {
                localLinks.close(h)
                fetchScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                runCatching { saveResume(h) }
                session.remove(h)
                handle = null
                state = null
                downloadBytesPerSecond = 0
                uploadBytesPerSecond = 0
            }
        }
    }

    /** The download limit last given, and the handle it was given to. */
    private var limitGiven: Pair<TorrentHandle, Int>? = null

    /** The sharing goal, and when it was read: it lies in the database and the settings, and is asked for on every beat. */
    private var goal: SeedGoal? = null
    private var goalReadAt = 0L

    private suspend fun goalNow(): SeedGoal {
        val now = System.nanoTime()
        goal?.takeIf { now - goalReadAt < GOAL_EVERY_NS }?.let { return it }
        return seedGoal().also {
            goal = it
            goalReadAt = now
        }
    }

    private val TorrentStatus.State.isChecking: Boolean
        get() = this == TorrentStatus.State.CHECKING_FILES || this == TorrentStatus.State.CHECKING_RESUME_DATA

    /** Whether all files asked for are empty ones (and at least one is): they are made, if libtorrent hasn't. */
    private suspend fun makeEmptyFiles(d: DownloadEntity, dir: File): Boolean = withContext(Dispatchers.IO) {
        val meta = session.records.storedMeta(id) ?: return@withContext false
        val wanted = meta.files.filter { d.priorityOf(it.index) != FilePriority.SKIP }
        if (wanted.isEmpty() || wanted.any { it.sizeBytes > 0 }) return@withContext false
        try {
            wanted.forEach { f -> File(dir, meta.onDisk(f)).run { parentFile?.mkdirs(); createNewFile() } }
        } catch (e: IOException) {
            val reason = if (DiskErrors.isOutOfSpace(e)) DownloadError.STORAGE_FULL else DownloadError.SAVE_FAILED
            throw TransferException(reason, retryable = false, message = e.message ?: e.toString(), cause = e)
        }
        true
    }

    /** Peers it dialed while it wanted something ("host" to port), newest last; a few dozen at most. */
    private val dialedPeers = LinkedHashSet<Pair<String, Int>>()
    private var peersSampledAt = 0L

    /** Whether libtorrent called it finished at the last beat not spent checking. */
    private var wasFinished = false

    /** When it went from finished back to downloading and its peers were dialed again; null once settled. */
    private var rejoinedAt: Long? = null

    /** The peers dialed again then. */
    private var rejoinPeers: List<Pair<String, Int>> = emptyList()

    /**
     * libtorrent closes its connections to seeds when a torrent has all it wants (or wants nothing:
     * every file skipped), and once it wants more it may not dial them again: its peer list counts
     * which peers are worth dialing as peers come and go, and that count, made while it was
     * finished, leaves the seeds out (`connect_peer` on a known peer doesn't count it again). With
     * no tracker or DHT to bring a new peer (which makes it count again) it waited for good.
     *
     * So the peers it dials are noted while it downloads. When it goes from finished back to
     * downloading they are dialed again, with those of its saved resume data and magnet link, and
     * its trackers asked. If none of them is connected [REJOIN_WAIT_MS] later, its peer list is
     * cleared and they are added afresh, counted as new. Clearing closes what connections it has
     * and forgets the peers libtorrent banned, so it is only done when libtorrent didn't dial them.
     * (Whether anything comes in says nothing: a stray peer, or the rate's last average, can
     * show a few bytes a second while the seeds stay away.)
     */
    private suspend fun peersAcrossFinish(h: TorrentHandle, d: DownloadEntity, status: TorrentStatus, checking: Boolean) = withContext(Dispatchers.IO) {
        val finished = status.hasMetadata() && status.isFinished
        val now = System.currentTimeMillis()
        val rejoin = !checking && wasFinished && !finished
        if (rejoin || (!finished && status.numPeers() > 0 && now - peersSampledAt >= PEERS_EVERY_MS)) {
            peersSampledAt = now
            notePeers(h)
        }
        if (checking) return@withContext
        wasFinished = finished
        if (rejoin) {
            rejoinPeers = (dialedPeers + knownPeers(d.url)).distinct()
            rejoinPeers.forEach { (host, port) -> connect(h, host, port) }
            runCatching { h.forceReannounce() }
            rejoinedAt = now.takeIf { rejoinPeers.isNotEmpty() }
            return@withContext
        }
        val since = rejoinedAt ?: return@withContext
        if (finished) {
            rejoinedAt = null
            return@withContext
        }
        if (now - since < REJOIN_WAIT_MS) return@withContext
        rejoinedAt = null
        // Connected to one of them (either way: one that dialed it comes from another port).
        val hosts = rejoinPeers.mapTo(HashSet()) { it.first }
        val connected = runCatching { h.peerInfo() }.getOrDefault(emptyList())
            .filter { !session.isLocalPeer(it.ip()) }
            .any { p -> p.ip()?.substringAfter("://")?.substringBeforeLast(':')?.removePrefix("[")?.removeSuffix("]") in hosts }
        if (connected) return@withContext
        // Its peer list as it is now (the seeds it dropped among them), kept before it is cleared.
        runCatching { saveResume(h) }
        notePeers(h)
        val again = (rejoinPeers + dialedPeers + knownPeers(d.url)).distinct()
        runCatching { h.swig().clear_peers() }
        again.forEach { (host, port) -> connect(h, host, port) }
    }

    /** The peers its saved resume data and its magnet link hold ("host" to port), not the local link seed. */
    private fun knownPeers(link: String): List<Pair<String, Int>> {
        val saved = runCatching { session.records.resumeFile(id).takeIf { it.isFile }?.readBytes()?.let(TorrentReader::readResume) }.getOrNull()
        val magnet = runCatching { AddTorrentParams.parseMagnetUri(link) }.getOrNull()
        // Copied out at once: the endpoints point into libtorrent's own memory.
        return listOfNotNull(saved, magnet)
            .flatMap { params -> runCatching { params.peers().map { e -> e.address().toString() to e.port() } }.getOrDefault(emptyList()) }
            .filter { (host, port) -> port in 1..65535 && !session.isLocalPeer(if (':' in host) "[$host]:$port" else "$host:$port") }
    }

    private fun notePeers(h: TorrentHandle) {
        runCatching { h.peerInfo() }.getOrDefault(emptyList())
            .filter { !session.isLocalPeer(it.ip()) }
            .mapNotNull(TorrentPeers::dialable)
            .forEach { peer ->
                dialedPeers.remove(peer)
                dialedPeers.add(peer)
            }
        while (dialedPeers.size > MAX_DIALED_PEERS) dialedPeers.remove(dialedPeers.first())
    }

    /** One added by an older version may have been given another hash than its magnet link's (see [TorrentReader.hashOf]). */
    private suspend fun withItsRealHash(params: AddTorrentParams, d: DownloadEntity): DownloadEntity {
        val hash = params.torrentInfo?.let { info -> runCatching { TorrentReader.hashOf(info) }.getOrNull() } ?: return d
        if (hash.equals(d.torrentInfoHash, ignoreCase = true)) return d
        session.records.storedMeta(id)?.takeIf { it.infoHash != hash }?.let { session.records.remember(id, it.copy(infoHash = hash)) }
        return store.update(id) { it.copy(torrentInfoHash = hash) } ?: d
    }

    /** From the saved resume data when there is some (it holds the file list), else the magnet link. */
    private fun paramsFor(d: DownloadEntity, dir: File): AddTorrentParams {
        val saved = session.records.resumeFile(id).takeIf { it.isFile }?.readBytes()?.let(TorrentReader::readResume)
        val params = saved ?: try {
            AddTorrentParams.parseMagnetUri(d.url)
        } catch (e: Exception) {
            throw TransferException(DownloadError.TORRENT_INVALID, retryable = false, message = e.message ?: e.toString(), cause = e)
        }
        // The magnet link's own trackers and peers (x.pe) count too: resume data may not hold them.
        if (saved != null) runCatching { AddTorrentParams.parseMagnetUri(d.url) }.getOrNull()?.let { magnet ->
            val trackers = (params.trackers + magnet.trackers).distinct()
            if (trackers.size != params.trackers.size) params.trackers = trackers
            val peers = magnet.peers()
            if (peers.isNotEmpty()) params.peers(params.peers() + peers)
        }
        params.savePath = dir.absolutePath
        // Piece priorities come from the files (and first-and-last) once added, never from resume data.
        if (saved != null) params.piecePriorities(emptyArray())
        // The local server's seed of an earlier run (older versions kept it in resume data): another port now.
        params.urlSeeds = params.urlSeeds.orEmpty().filter { !LocalWebServer.isLocalSeed(it) }
        var flags = params.flags
            .and_(TorrentSession.TorrentFlagsAutoManaged.inv())
            .and_(TorrentSession.TorrentFlagsPaused.inv())
            .and_(TorrentSession.TorrentFlagsUploadMode.inv())
        flags = if (d.torrentSequential) flags.or_(TorrentSession.TorrentFlagsSequential) else flags.and_(TorrentSession.TorrentFlagsSequential.inv())
        params.flags = flags
        // Files left out are never fetched, not even for a moment after it is added. A magnet link
        // without its file list yet gets them too: libtorrent applies them when the list comes,
        // before it asks for a piece (by file index, one character each; padding it leaves out itself).
        val info = params.torrentInfo
        // Without its file list yet, nothing is written until its name is known: there may be other files under it.
        if (info == null) params.flags = params.flags.or_(TorrentSession.TorrentFlagsUploadMode)
        if (info != null) {
            params.filePriorities(planFor(d, info).files.toPriorities())
        } else {
            d.torrentFilePriorities?.let { chosen ->
                params.filePriorities(Array(chosen.length) { i -> Priority.fromSwig(PriorityPlan.valueOf(d.priorityOf(i))) })
            }
        }
        return params
    }

    private suspend fun applyFlags(h: TorrentHandle, d: DownloadEntity) = withContext(Dispatchers.IO) {
        // Its own upload cap (0: none, Settings' still holds for the whole session).
        runCatching { h.setUploadLimit(d.torrentUploadLimit.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()) }
        if (d.torrentSequential) h.setFlags(TorrentSession.TorrentFlagsSequential) else h.unsetFlags(TorrentSession.TorrentFlagsSequential)
    }

    // region File and piece priorities

    /** Where its files lie, read once: a torrent's layout never changes. */
    private var spans: List<FileSpan>? = null
    private var layoutPieces = 0

    /** File priorities last given to libtorrent for this handle (null: give them again). */
    private var sentFiles: IntArray? = null

    /** Piece priorities libtorrent has, or will have once [sentFiles] are applied (null: set them again). */
    private var sentPieces: IntArray? = null

    /** [sentFiles] given but not yet applied: libtorrent applies them through its disk thread. */
    private var filesPendingSince: Long? = null
    private var verifiedAt = 0L

    /** How long until the next look: longer each time all was as given, as each reads the priority of every piece. */
    private var verifyEveryMs = VERIFY_EVERY_MS

    /** The last plan, and the choices it was made from: worked out again only when they change. */
    private var lastPlan: PriorityPlan? = null
    private var planFrom: Pair<String?, Boolean>? = null

    /** Checks in a row that found libtorrent's file priorities other than given (see [reconcile]). */
    private var fileMismatches = 0

    private fun planFor(d: DownloadEntity, info: org.libtorrent4j.TorrentInfo): PriorityPlan {
        val from = d.torrentFilePriorities to d.torrentFirstLast
        lastPlan?.takeIf { planFrom == from }?.let { return it }
        val known = spans ?: info.files().let { fs ->
            layoutPieces = info.numPieces()
            List(fs.numFiles()) { i ->
                FileSpan(fs.pieceIndexAtFile(i), fs.lastPieceIndexAtFile(i), fs.padFileAt(i), fs.fileSize(i))
            }
        }.also { spans = it }
        return PriorityPlan.of(d.torrentFilePriorities, known, layoutPieces, d.torrentFirstLast).also {
            lastPlan = it
            planFrom = from
            fileMismatches = 0
        }
    }

    /** A handle was just added with [params]: libtorrent has their file priorities, and the pieces those give. */
    private fun addedWith(params: AddTorrentParams, d: DownloadEntity) {
        val plan = params.torrentInfo?.let { planFor(d, it) }
        sentFiles = plan?.files
        sentPieces = plan?.derived
        filesPendingSince = plan?.let { System.currentTimeMillis() }
        verifiedAt = 0L
        verifyEveryMs = VERIFY_EVERY_MS
    }

    /**
     * Moves libtorrent toward what the row says, on every beat. The row is the only truth: what
     * libtorrent has is never read back to build on. File priorities first; piece priorities (the
     * first and last pieces raised) only once libtorrent has applied those, as applying them sets
     * every piece's priority anew. Now and then what libtorrent has is checked against the plan
     * and given again if it differs.
     *
     * True when libtorrent already had the plan's file priorities before this beat (so the status
     * read at its start goes by them); false while they are being given or applied.
     */
    private suspend fun reconcile(h: TorrentHandle, d: DownloadEntity, checking: Boolean, seeding: Boolean): Boolean = withContext(Dispatchers.IO) {
        val info = h.torrentFile()?.takeIf { it.isValid } ?: return@withContext true
        val plan = planFor(d, info)
        val now = System.currentTimeMillis()
        var settled = filesPendingSince == null
        if (!plan.files.contentEquals(sentFiles)) {
            h.prioritizeFiles(plan.files.toPriorities())
            sentFiles = plan.files
            sentPieces = plan.derived
            filesPendingSince = now
            verifyEveryMs = VERIFY_EVERY_MS
            settled = false
        }
        filesPendingSince?.let { since ->
            // Not applied yet: pieces set now would be undone when they are. (Given up on after a
            // while: the check below puts right whatever is still off.)
            if (!h.filePriorities().matches(plan.files) && now - since < FILES_APPLY_MS) return@withContext false
            filesPendingSince = null
        }
        if (!plan.pieces.contentEquals(sentPieces)) {
            h.prioritizePieces(plan.pieces.toPriorities())
            sentPieces = plan.pieces
        }
        if (checking || now - verifiedAt < verifyEveryMs) return@withContext settled
        verifiedAt = now
        verifyEveryMs = (verifyEveryMs * 2).coerceAtMost(VERIFY_AT_LEAST_EVERY_MS)
        if (!h.filePriorities().matches(plan.files)) {
            // Given again, a few times: were libtorrent to keep other values for good, neither is
            // it asked forever nor does the torrent wait on it to finish.
            if (++fileMismatches <= MAX_FILE_RESENDS) {
                android.util.Log.w("TorrentTask", "torrent $id: file priorities differ from the plan, giving them again")
                sentFiles = null
                wake.trySend(Unit)
                return@withContext false
            }
        } else {
            fileMismatches = 0
        }
        if (!seeding && !h.piecePriorities().matches(plan.pieces)) {
            // (A torrent that has every piece reads as all normal: libtorrent drops its picker then.)
            android.util.Log.w("TorrentTask", "torrent $id: piece priorities differ from the plan, setting them again")
            sentPieces = null
            verifyEveryMs = VERIFY_EVERY_MS
            wake.trySend(Unit)
        }
        settled
    }

    private fun IntArray.toPriorities(): Array<Priority> = Array(size) { Priority.fromSwig(this[it]) }

    /** Whether libtorrent's priorities are [want] (any it leaves off the end are normal). */
    private fun Array<Priority>.matches(want: IntArray): Boolean =
        want.indices.all { i -> (getOrNull(i)?.swig()?.toInt() ?: PriorityPlan.NORMAL) == want[i] }

    // endregion

    /** A magnet link's file list came: the download takes the torrent's name, size and kind. */
    private suspend fun metadataArrived(info: TorrentInfo, d: DownloadEntity): DownloadEntity {
        val meta = TorrentReader.metaOf(info, AddTorrentParams().apply { setTorrentInfo(info) })
        session.records.remember(id, meta)
        val main = meta.files.maxByOrNull { it.sizeBytes }
        return store.update(id) {
            it.copy(
                fileName = meta.name.ifBlank { it.fileName },
                totalBytes = meta.files.filter { f -> it.priorityOf(f.index) != FilePriority.SKIP }.sumOf { f -> f.sizeBytes },
                category = main?.let { f -> FileCategory.of(null, f.name) } ?: it.category,
                torrentInfoHash = meta.infoHash,
                // The link stays as given: it may name peers (x.pe) and trackers libtorrent's own leaves out.
            )
        } ?: d
    }

    private suspend fun saveResume(h: TorrentHandle) {
        val bytes = session.resumeData(h) ?: return
        // Removed meanwhile: nothing of it may come back.
        if (store.get(id) == null) return
        withContext(Dispatchers.IO) { session.records.saveResume(id, bytes) }
        // What is on disk now, for the list while the torrent is stopped (and what it has sent).
        val status = withContext(Dispatchers.IO) { runCatching { h.status() }.getOrNull() }
        // While its files are checked what is done climbs from zero: what was known before stays.
        val figures = status?.takeIf { s -> s.hasMetadata() && s.totalWanted() > 0 && !s.state().isChecking }
        store.update(id) {
            it.copy(
                uploadedBytes = maxOf(it.uploadedBytes, status?.allTimeUpload() ?: 0),
                // Both from the one status: what is done against what is wanted of the same moment.
                downloadedBytes = figures?.totalWantedDone() ?: it.downloadedBytes,
                totalBytes = figures?.totalWanted() ?: it.totalBytes,
            )
        }
    }

    /**
     * The figures for the screens, both from the one [status] (what is done, against what is
     * wanted at the same moment). Not while the torrent is being checked (they climb from zero
     * then, and the screens show the check), nor before it has a file list: what the download had
     * is kept until then, so a pause and a resume never shows a figure of another moment.
     */
    private fun publishProgress(status: TorrentStatus, checking: Boolean) {
        if (checking || !status.hasMetadata() || status.totalWanted() <= 0) return
        val wanted = status.totalWanted()
        totalBytes = wanted
        downloadedBytes = status.totalWantedDone().coerceIn(0, wanted)
    }

    /**
     * Gives libtorrent the web sources: links to a folder that mirrors the torrent (its own
     * web seeds), and the one seed on the local server that carries the links to single files
     * ([LocalLinks]). They go while there is nothing to fetch or web sources may not run.
     */
    private suspend fun syncWebSeeds(h: TorrentHandle, scope: kotlinx.coroutines.CoroutineScope, run: Boolean) {
        if (webSeedsChanged.getAndSet(false)) seedRows = store.webSeeds(id)
        mirrors.sync(h, seedRows.filter { it.fileIndex == com.tailrace.app.domain.model.WebSeed.ALL_FILES }.map { it.url }, scope)
        // "VPN only" with the VPN gone: web sources wait with the peers.
        val allowed = run && session.webSeedsAllowed()
        localLinks.sync(h, seedRows.filter { it.fileIndex >= 0 }, session.webSeedConnections(), client?.let(session::webSeedClient), allowed, scope)
    }

    /** "Try again" on web source [seedId] that failed (a mirror, or a link to one file). */
    suspend fun retryWebSeed(seedId: Long) {
        localLinks.retry(seedId)
        val row = seedRows.firstOrNull { it.id == seedId } ?: store.webSeeds(id).firstOrNull { it.id == seedId } ?: return
        if (row.fileIndex == com.tailrace.app.domain.model.WebSeed.ALL_FILES) {
            handle?.let { h -> runCatching { h.infoHash().toHex() }.getOrNull()?.let { session.forgetUrlSeed(it, row.url) } }
        }
    }

    /** Links to a folder that mirrors the torrent: libtorrent's own web seeds (BEP 19). */
    private val mirrors = MirrorLinks(session)

    /** The magnet link libtorrent makes (once it has the file list), and the trackers it knows: asked now and then, not each second. */
    private var magnet: String? = null
    private var trackerCount = 0
    private var trackersReadAt = 0L

    /** Cached piece map buckets so seeding/unchanged ticks skip scanning every piece bit. */
    private var cachedBuckets: List<Float> = emptyList()
    private var cachedPiecesDone = -1
    private var cachedPieceCount = -1
    private var cachedBucketsFinished = false

    /** The map can't change any more (everything wanted is here): the next beat needn't ask for every piece again. */
    private var piecesKnown = false

    private fun stateOf(h: TorrentHandle, status: TorrentStatus, d: DownloadEntity, checking: Boolean = false, checkingNow: Boolean = false): TorrentState {
        val now = System.currentTimeMillis()
        if (now - trackersReadAt >= TRACKERS_EVERY_MS) {
            trackersReadAt = now
            trackerCount = runCatching { h.trackers().size }.getOrDefault(trackerCount)
            if (magnet == null && status.hasMetadata()) magnet = runCatching { shareableMagnet(h.makeMagnetUri()) }.getOrNull()
        }
        val info = if (status.hasMetadata()) h.torrentFile() else null
        val meta = info?.let { session.records.cachedMeta(id) { TorrentReader.metaOf(it, AddTorrentParams().apply { setTorrentInfo(it) }) } }
        val progress = if (meta != null) runCatching { h.fileProgress(TorrentHandle.PIECE_GRANULARITY) }.getOrNull() else null
        // A whole file opens where it is: where libtorrent writes it (also while the rest still
        // downloads), or where it was copied to; not while it is only in app storage.
        val root = storage.contentRoot(h, d)
        val torrentFiles = meta?.files.orEmpty().map { f ->
            val done = progress?.getOrNull(f.index) ?: 0L
            f.copy(
                downloadedBytes = done,
                priority = d.priorityOf(f.index),
                // An empty file left out is as long as it should be, but isn't there.
                location = if (root != null && done >= f.sizeBytes && (f.sizeBytes > 0 || d.priorityOf(f.index) != FilePriority.SKIP)) files.torrentFileLocation(root, f.path.takeIf { meta?.rootIsFolder == true }) else null,
            )
        }
        val filesByIndex = if (seedRows.isEmpty()) emptyMap() else torrentFiles.associateBy { it.index }
        val pieceCount = info?.numPieces() ?: 0
        val piecesDone = status.numPieces()
        val settled = status.isFinished && !checking
        val pieceBuckets = if (piecesKnown && settled && piecesDone == cachedPiecesDone) {
            cachedBuckets
        } else {
            // The status of this beat may have come without its pieces: then on the next one.
            val pieces = if (piecesKnown) null else status.pieces()
            if (pieces == null) cachedBuckets else cachedBuckets(pieces, pieceCount, piecesDone, settled)
        }
        piecesKnown = settled && cachedBuckets.isNotEmpty() && cachedPiecesDone == piecesDone
        val mirrorCtx = if (seedRows.any { it.fileIndex == com.tailrace.app.domain.model.WebSeed.ALL_FILES }) {
            mirrors.captureContext(h)
        } else {
            null
        }
        return TorrentState(
            infoHash = d.torrentInfoHash ?: runCatching { h.infoHash().toHex() }.getOrDefault(""),
            hasMetadata = status.hasMetadata(),
            files = torrentFiles,
            // The local server's connections carry the links to single files: not peers.
            peers = (status.numPeers() - localLinks.connections).coerceAtLeast(0),
            seeds = (status.numSeeds() - localLinks.connections).coerceAtLeast(0),
            swarmPeers = status.listPeers().takeIf { it > 0 },
            swarmSeeds = status.listSeeds().takeIf { it > 0 },
            uploadBytesPerSecond = status.uploadPayloadRate().toLong(),
            uploadedBytes = status.allTimeUpload(),
            pieceBuckets = pieceBuckets,
            pieceCount = pieceCount,
            piecesDone = piecesDone,
            pieceSize = info?.pieceLength()?.toLong() ?: 0,
            trackers = trackerCount,
            sequential = d.torrentSequential,
            firstLastFirst = d.torrentFirstLast,
            // Until libtorrent is seen checking, its progress is the one from before (often 100%).
            checking = if (checking) (if (checkingNow) status.progress().coerceIn(0f, 1f) else 0f) else null,
            webSeeds = seedRows.map { row ->
                if (row.fileIndex == com.tailrace.app.domain.model.WebSeed.ALL_FILES) {
                    return@map mirrors.snapshot(mirrorCtx!!, row, status.isFinished)
                }
                val file = filesByIndex[row.fileIndex]
                localLinks.snapshot(row, fileDone = file != null && file.downloadedBytes >= file.sizeBytes, finished = status.isFinished, allowed = session.webSeedsAllowed())
            },
            magnet = magnet ?: d.url,
            rootFolder = meta?.takeIf { it.rootIsFolder }?.name,
        )
    }

    private fun cachedBuckets(
        pieces: org.libtorrent4j.PieceIndexBitfield?,
        pieceCount: Int,
        piecesDone: Int,
        finished: Boolean,
    ): List<Float> {
        if (cachedBuckets.isNotEmpty() &&
            cachedPieceCount == pieceCount &&
            cachedPiecesDone == piecesDone &&
            cachedBucketsFinished == finished
        ) {
            return cachedBuckets
        }
        val next = buckets(pieces)
        cachedBuckets = next
        cachedPieceCount = pieceCount
        cachedPiecesDone = piecesDone
        cachedBucketsFinished = finished
        return next
    }

    private fun buckets(pieces: org.libtorrent4j.PieceIndexBitfield?): List<Float> {
        val size = pieces?.size() ?: return emptyList()
        if (size == 0) return emptyList()
        val n = minOf(BUCKETS, size)
        return List(n) { b ->
            val from = (b.toLong() * size / n).toInt()
            val to = ((b + 1L) * size / n).toInt()
            var have = 0
            for (i in from until to) if (pieces.getBit(i)) have++
            have.toFloat() / (to - from).coerceAtLeast(1)
        }
    }

    companion object {
        /**
         * libtorrent's magnet link for a torrent, to copy and share: which torrent, its name and its
         * trackers. Not its web sources: the user's own links, and this phone's address for them.
         */
        internal fun shareableMagnet(magnet: String): String? {
            if (!magnet.startsWith("magnet:?")) return null
            val kept = magnet.removePrefix("magnet:?").split('&').filter { it.substringBefore('=').substringBefore('.') in setOf("xt", "dn", "tr") }
            return kept.takeIf { all -> all.any { it.startsWith("xt") } }?.joinToString("&", prefix = "magnet:?")
        }

        /** errno "Operation not permitted", "Permission denied" and "No space left on device". */
        private const val EPERM = 1
        private const val EACCES = 13
        private const val ENOSPC = 28

        /** What a finished torrent may go on from as sharing. */
        private val sharingFrom = setOf(DownloadStatus.CONNECTING, DownloadStatus.DOWNLOADING, DownloadStatus.PUBLISHING)

        /** How long a check asked for may take to begin before "finished" is believed again. */
        private const val CHECK_START_MS = 5_000L
        private const val POLL_MS = 1_000L
        /** How long a torrent may run with every file left out before it is paused. */
        private const val NOTHING_WANTED_MS = 60_000L
        private const val RESUME_EVERY_MS = 60_000L
        private const val TRACKERS_EVERY_MS = 10_000L
        /** How soon libtorrent's priorities are checked against the plan, and how seldom once they keep matching. */
        private const val VERIFY_EVERY_MS = 5_000L
        private const val VERIFY_AT_LEAST_EVERY_MS = 60_000L
        private const val GOAL_EVERY_NS = 5_000_000_000L
        /** How long file priorities given may take to be applied before pieces are set anyway. */
        private const val FILES_APPLY_MS = 10_000L
        /** How many times file priorities libtorrent doesn't keep are given again. */
        private const val MAX_FILE_RESENDS = 3
        /** Peers kept to dial again when it wants more after finishing. */
        private const val MAX_DIALED_PEERS = 50
        /** How often the peers it dialed are noted while it downloads. */
        private const val PEERS_EVERY_MS = 5_000L
        /** How long peers dialed again after finishing have to start sending before its peer list is cleared. */
        private const val REJOIN_WAIT_MS = 5_000L
        /** Cells of the pieces map: one piece each, or a run of them on a bigger torrent. */
        private const val BUCKETS = 400
    }
}
