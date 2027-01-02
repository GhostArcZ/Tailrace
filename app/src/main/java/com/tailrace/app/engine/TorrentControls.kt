package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.WebSeedEntity
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.TorrentLive
import com.tailrace.app.domain.model.WebSeed
import com.tailrace.app.engine.torrent.TorrentSession
import com.tailrace.app.engine.torrent.TorrentTask
import com.tailrace.app.engine.torrent.addTrackers
import com.tailrace.app.engine.torrent.isTrackerUrl
import com.tailrace.app.engine.torrent.parsePeer
import com.tailrace.app.engine.torrent.removeTracker
import com.tailrace.app.engine.torrent.withTracker
import com.tailrace.app.engine.torrent.withoutTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * What the screens ask and change of a torrent that has nothing to do with when it runs: its trackers,
 * peers, limits and web sources. A running torrent ([taskOf]) takes it up at once; of a stopped one the
 * saved data is changed. What starts, stops or moves a torrent is the [DownloadEngine]'s.
 */
class TorrentControls internal constructor(
    private val store: DownloadStore,
    private val files: PartFiles,
    private val torrents: TorrentSession?,
    private val time: TimeSource,
    private val ticks: SharedFlow<Long>,
    private val taskOf: (Long) -> TorrentTask?,
) {
    /**
     * Where torrent [id]'s file [index] can be opened from now, finished or not: where libtorrent
     * writes it (a part not yet fetched reads as zeros; the app that opens it copes), or its copy
     * in a picked folder. Null when nothing of it is on disk yet.
     */
    suspend fun fileToOpen(id: Long, index: Int): String? = withContext(Dispatchers.IO) {
        val d = store.get(id)?.takeIf { it.kind == DownloadKind.TORRENT } ?: return@withContext null
        val meta = torrents?.records?.storedMeta(id) ?: return@withContext null
        val file = meta.files.firstOrNull { it.index == index } ?: return@withContext null
        // The folder it is saved in: where it started (or was moved), else beside its content.
        val dir = d.partLocation?.takeUnless { it.startsWith("content://") }?.let { File(it) }
            ?: d.finalPath?.takeUnless { it.startsWith("content://") }?.let { File(it) }?.parentFile
            ?: files.torrentScratch(id)
        val onDisk = File(dir, meta.onDisk(file))
        if (onDisk.isFile && onDisk.length() > 0) return@withContext files.openableTorrentFile(onDisk)
        // Copied out to a picked folder (and gone from app storage): the copy.
        val copy = d.finalPath?.takeIf { it.startsWith("content://") } ?: return@withContext null
        files.torrentFileLocation(copy, file.path.takeIf { meta.rootIsFolder })
    }

    /**
     * A torrent's trackers, peers and what its file says, once a second while collected: from its
     * running task, or (stopped) its resume data. Ends with null for anything but a torrent.
     */
    fun live(id: Long): Flow<TorrentLive?> = flow {
        while (true) {
            val d = store.get(id)
            if (d == null || d.kind != DownloadKind.TORRENT) {
                emit(null)
                return@flow
            }
            val task = taskOf(id)
            val running = withContext(Dispatchers.IO) { task?.live() }
            // Stopped: its resume data says where it was last run, which a move since has changed.
            val base = running ?: withContext(Dispatchers.IO) { torrents?.records?.liveFromResume(id) ?: TorrentLive() }.let { stopped ->
                val where = d.partLocation?.takeUnless { it.startsWith("content://") }
                    ?: d.finalPath?.takeUnless { it.startsWith("content://") }?.let { File(it).parent }
                stopped.copy(savePath = where)
            }
            emit(
                base.copy(
                    // App storage (waiting to be copied to a picked folder) says nothing to the user: the folder's name does.
                    savePath = base.savePath?.takeUnless { files.isTorrentScratch(File(it)) },
                    downloadLimit = d.speedLimit,
                    uploadLimit = d.torrentUploadLimit,
                    seedGoal = d.torrentSeedGoal?.let { g -> SeedGoal.entries.firstOrNull { it.name == g } },
                ),
            )
            // On the engine's beat, right after the download's own figures change: the details
            // screen then redraws once a second, not once for each.
            withTimeoutOrNull(DownloadEngine.LIVE_INTERVAL_MS * 2) { ticks.first() }
        }
    }

    /** Trackers added to a torrent: http(s) and udp links only, each once. */
    suspend fun addTrackers(id: Long, urls: List<String>) {
        val valid = urls.map { it.trim() }.filter(::isTrackerUrl).distinct()
        if (valid.isEmpty()) return
        taskOf(id)?.let { return it.addTrackers(valid) }
        withContext(Dispatchers.IO) {
            torrents?.records?.editResume(id) { it.addTrackers(valid) }
        }
    }

    /** A tracker taken off a torrent, or changed to [replacement]. A magnet link's own copy goes too, or it would come back. */
    suspend fun removeTracker(id: Long, url: String, replacement: String? = null) {
        val swap = replacement?.trim()?.takeIf(::isTrackerUrl)
        if (replacement != null && swap == null) return
        store.update(id) { d ->
            if (!MagnetLinks.isMagnet(d.url)) return@update d
            // Changed: the new address takes the old one's place in the link too.
            val kept = withoutTracker(d.url, url)
            d.copy(url = swap?.let { withTracker(kept, it) } ?: kept)
        }
        taskOf(id)?.let { return it.removeTracker(url, swap) }
        withContext(Dispatchers.IO) {
            torrents?.records?.editResume(id) { it.removeTracker(url, swap) }
        }
    }

    fun reannounce(id: Long) {
        taskOf(id)?.reannounce()
    }

    /** Connects a running torrent to "address:port" ("[v6]:port" for IPv6). */
    fun addPeer(id: Long, address: String): Boolean {
        val (host, port) = parsePeer(address) ?: return false
        return taskOf(id)?.addPeer(host, port) ?: false
    }

    suspend fun setUploadLimit(id: Long, bytesPerSecond: Long) {
        change(id) { it.copy(torrentUploadLimit = bytesPerSecond.coerceAtLeast(0)) }
    }

    /** Writes the torrent's `.torrent` file (with its trackers as they are now) to the document [uri]. */
    suspend fun saveTorrentFile(id: Long, uri: String): Boolean {
        taskOf(id)?.saveResumeNow()
        val session = torrents ?: return false
        return withContext(Dispatchers.IO) { session.writeDocument(uri, session.records.torrentFile(id)) }
    }

    /** A torrent's own sharing goal (null: as Settings says); a running torrent goes by it at once. */
    suspend fun setSeedGoal(id: Long, goal: SeedGoal?) {
        store.update(id) { it.copy(torrentSeedGoal = goal?.name) }
    }

    /** A torrent's pieces in order or not; a running torrent applies it at once. */
    suspend fun setSequential(id: Long, sequential: Boolean) {
        change(id) { it.copy(torrentSequential = sequential) }
    }

    /** A torrent's files: their first and last pieces first, or not; a running torrent applies it at once. */
    suspend fun setFirstLastFirst(id: Long, on: Boolean) {
        change(id) { it.copy(torrentFirstLast = on) }
    }

    /** A web server's copy of one of torrent [id]'s files; a running torrent starts fetching from it at once. */
    suspend fun addWebSeed(id: Long, url: String, fileIndex: Int) {
        store.addWebSeed(WebSeedEntity(downloadId = id, fileIndex = fileIndex, url = url, addedAt = time.nowMs()))
        taskOf(id)?.webSeedsChanged()
    }

    /** Adds multiple web sources to torrent [id] in one transaction and notifies its running task once. */
    suspend fun addWebSeeds(id: Long, seeds: List<Pair<String, Int>>) {
        if (seeds.isEmpty()) return
        val now = time.nowMs()
        store.addWebSeeds(
            seeds.map { (url, fileIndex) ->
                WebSeedEntity(downloadId = id, fileIndex = fileIndex, url = url, addedAt = now)
            },
        )
        taskOf(id)?.webSeedsChanged()
    }

    suspend fun removeWebSeed(id: Long, seedId: Long) {
        val row = store.webSeeds(id).firstOrNull { it.id == seedId }
        store.removeWebSeed(id, seedId)
        // A mirror of a torrent not running: out of its saved state too (a running one drops it itself).
        if (row != null && row.fileIndex == WebSeed.ALL_FILES && taskOf(id) == null) {
            withContext(Dispatchers.IO) { runCatching { torrents?.records?.dropUrlSeed(id, row.url) } }
        }
        taskOf(id)?.webSeedsChanged()
    }

    /** A web source of torrent [id] that failed is tried again (at once, if the torrent runs). */
    suspend fun retryWebSeed(id: Long, seedId: Long) {
        taskOf(id)?.retryWebSeed(seedId)
    }

    /** What [to] makes of to torrent [id]'s row, saved and told to its task. */
    suspend fun change(id: Long, to: (DownloadEntity) -> DownloadEntity) {
        val meta = withContext(Dispatchers.IO) { torrents?.records?.storedMeta(id) }
        store.update(id) { old ->
            if (old.kind != DownloadKind.TORRENT) return@update old
            val changed = to(old)
            // The size is what is ticked: the list and the time left follow a file skipped or added.
            val total = meta?.files?.filter { changed.priorityOf(it.index) != FilePriority.SKIP }?.sumOf { it.sizeBytes }
            if (total != null) changed.copy(totalBytes = total) else changed
        } ?: return
        // The task reads the row again itself: what the last change left, whatever order they finished in.
        taskOf(id)?.settingsChanged()
    }
}
