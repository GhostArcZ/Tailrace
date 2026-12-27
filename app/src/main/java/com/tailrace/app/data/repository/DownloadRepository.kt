package com.tailrace.app.data.repository

import com.tailrace.app.engine.stream.SubtitleTrack
import android.content.IntentSender
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.LinkCheck
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQuality
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.time.Instant

sealed interface DeleteResult {
    /** Deleted; [fileLeftOnDevice] when Android didn't let the app delete the file itself. */
    data class Done(val fileLeftOnDevice: Boolean = false) : DeleteResult

    /** Launch [request] (an IntentSender) and call [DownloadRepository.delete] again on approval. */
    data class NeedsConsent(val request: IntentSender) : DeleteResult
}

/** The outcome of deleting several downloads at once. */
data class BatchDeleteResult(
    val deleted: Int,
    /** Of [deleted], how many left their file on the device (Android refused). */
    val filesLeftOnDevice: Int = 0,
    /** Downloads whose files need the user's OK first; delete them again once approved. */
    val needConsent: List<Long> = emptyList(),
    /** The system dialog asking for that OK (an IntentSender), when [needConsent] isn't empty. */
    val consentRequest: IntentSender? = null,
)

data class NewDownloadRequest(
    val url: String,
    val fileName: String,
    val folder: String,
    val connections: Int,
    val wifiOnly: Boolean,
    val hashCheck: HashCheck?,
    val startAt: Instant? = null,
    /** What the server said when the link was checked, so size and validators are known up front. */
    val probe: ProbeResult? = null,
    /** Set when the link came from a page in the Browser tab (user agent, referrer, cookies). */
    val session: BrowserSession? = null,
    /** Set for a streaming video: the quality chosen of what the playlist offered. */
    val stream: StreamChoice? = null,
    /** Set for a torrent: [url] is its magnet link. */
    val torrent: TorrentChoice? = null,
)

/**
 * A torrent and what to fetch of it. [meta] is null when a magnet link is added before the peers
 * sent its file list: then every file is fetched once it arrives.
 */
data class TorrentChoice(
    val infoHash: String,
    val meta: com.tailrace.app.engine.torrent.TorrentMeta?,
    /** One character per file, as [com.tailrace.app.data.db.DownloadEntity.torrentFilePriorities]. */
    val priorities: String?,
    val sequential: Boolean,
    val firstLastFirst: Boolean = false,
    /** Go on from the files already in the folder under the torrent's name (else it gets a folder of its own). */
    val useExisting: Boolean = false,
)

/** A streaming link and the quality picked for it. */
data class StreamChoice(val info: StreamInfo, val quality: StreamQuality, val subtitle: SubtitleTrack? = null)

interface DownloadRepository {
    val downloads: Flow<List<Download>>

    /** The speeds of all downloads together over the last minute, a second apart, oldest first. */
    val recentSpeeds: Flow<List<Long>> get() = flowOf(emptyList())

    fun download(id: Long): Flow<Download?>

    suspend fun enqueue(request: NewDownloadRequest): Long

    /**
     * Saves [source] (a file in the app's own storage, which it takes) as a finished download named
     * [fileName], in [folder]. [link] is what it is listed under, [page] where it came from.
     */
    suspend fun addFile(source: java.io.File, fileName: String, mimeType: String?, link: String, page: String?, folder: String): Long =
        throw UnsupportedOperationException()

    suspend fun pause(id: Long)

    suspend fun resume(id: Long)

    suspend fun retry(id: Long)

    /** Pauses those of [ids] that are running or waiting to; every such download when null. */
    suspend fun pauseAll(ids: Collection<Long>? = null) {}

    /** Resumes the paused ones of [ids] and retries the failed ones; when null, resumes every paused download. */
    suspend fun resumeAll(ids: Collection<Long>? = null) {}

    suspend fun cancel(id: Long)

    /**
     * Deletes the download and, unless [deleteFile] is false, its file too (false keeps a finished
     * file where it was saved, and never needs consent). May need the user's consent for a shared file the
     * app no longer owns; after they approve, call again with [askUser] false, so a file the
     * system still didn't delete is reported as left rather than asked about again.
     */
    suspend fun delete(id: Long, askUser: Boolean = true, deleteFile: Boolean = true): DeleteResult

    /**
     * Deletes each download and, unless [deleteFile] is false, its file, one after another. Files the app may no longer delete
     * are left for a single consent request covering all of them (one per file on Android 10).
     */
    suspend fun deleteAll(ids: List<Long>, askUser: Boolean = true, deleteFile: Boolean = true): BatchDeleteResult

    suspend fun updateHashCheck(id: Long, hashCheck: HashCheck)

    /** Hashes the finished (or quarantined) file and compares it with the expected hash. */
    suspend fun verify(id: Long)

    /** Publishes a quarantined file despite the mismatch. */
    suspend fun keepAnyway(id: Long)

    /** Discards the data and downloads again from the start. */
    suspend fun redownload(id: Long)

    /** Hashes the file with any algorithm without storing the result. Null if there's no file. */
    suspend fun computeHash(id: Long, algorithm: HashAlgorithm, onProgress: (Float) -> Unit): String?

    /** Change-link checklist for [probe] against what is being downloaded. */
    suspend fun checkNewLink(id: Long, probe: ProbeResult): List<LinkCheck>

    /** Puts the waiting downloads [ids] in this order (see [com.tailrace.app.engine.DownloadEngine.reorderQueue]). */
    suspend fun reorderQueue(ids: List<Long>)

    /** Puts [id] first in line among the downloads waiting to start. */
    suspend fun startNext(id: Long)

    /** This download's own speed cap in bytes per second; 0 removes it. */
    suspend fun setSpeedLimit(id: Long, bytesPerSecond: Long)

    /** Swaps the source URL. Keeps finished segments unless [restart] is true. */
    /**
     * As whom a new link of [download] is asked for: as the Browser tab it was started from. Of a
     * private tab that is closed since nothing is left, so then as the Browser is signed in now.
     */
    fun newLinkSession(download: Download): BrowserSession? = download.browserSession

    suspend fun changeLink(id: Long, url: String, probe: ProbeResult?, restart: Boolean)

    /** A torrent that is sharing stops and is finished. */
    suspend fun stopSharing(id: Long)

    /**
     * A torrent's trackers, peers and what its file says of itself, every second while collected
     * (a stopped one: what its saved data says); null for anything but a torrent.
     */
    fun torrentLive(id: Long): kotlinx.coroutines.flow.Flow<com.tailrace.app.domain.model.TorrentLive?> = kotlinx.coroutines.flow.flowOf(null)

    /** Trackers added to a torrent (one or several links). */
    suspend fun addTrackers(id: Long, urls: List<String>) {}

    /** A tracker taken off a torrent ([replacement] given: changed to it). */
    suspend fun removeTracker(id: Long, url: String, replacement: String? = null) {}

    /** Asks every tracker (and the DHT) for peers now. */
    suspend fun reannounce(id: Long) {}

    /** Connects a torrent to a peer, "address:port" (IPv6 in brackets). False when it isn't one. */
    suspend fun addPeer(id: Long, address: String): Boolean = false

    /** A torrent's own upload cap in bytes per second; 0: none (Settings' still applies). */
    suspend fun setTorrentUploadLimit(id: Long, bytesPerSecond: Long) {}

    /** Moves a torrent's files to [folder] (a picked one it can write in by path). False when it can't. */
    suspend fun moveTorrent(id: Long, folder: String): Boolean = false

    /** Writes the torrent's `.torrent` file to [uri] (a document the user made). False when it has no file list yet. */
    suspend fun saveTorrentFile(id: Long, uri: String): Boolean = false

    /** A finished torrent shares again, until paused. */
    suspend fun startSharing(id: Long) {}

    /** Where a torrent's file opens from now, finished or not; null while nothing of it is on disk. */
    suspend fun torrentFileToOpen(id: Long, index: Int): String? = null

    /** A torrent's own sharing goal; null: as Settings → Torrents says. */
    suspend fun setTorrentSeedGoal(id: Long, goal: com.tailrace.app.domain.model.SeedGoal?) {}

    /** A torrent's files: which to fetch, and which first (by file index). */
    suspend fun setTorrentFiles(id: Long, priorities: Map<Int, com.tailrace.app.domain.model.FilePriority>)

    /** A torrent's pieces in order (a video plays before it is finished) or as the swarm offers them. */
    suspend fun setSequential(id: Long, sequential: Boolean)

    /** Each wanted file's first and last pieces before the rest (a player opens it sooner), or not. */
    suspend fun setFirstLastFirst(id: Long, on: Boolean)

    /** A torrent's files checked against its hashes again; what is damaged or missing is fetched again. */
    suspend fun recheck(id: Long)

    /** A web server's copy of file [fileIndex] of torrent [id], fetched alongside the peers. */
    suspend fun addWebSeed(id: Long, url: String, fileIndex: Int)

    /** Whether a torrent's web sources may be asked now: not without a VPN when torrents may only use one. */
    suspend fun webSourcesAllowed(): Boolean = true

    /** Adds multiple web sources to torrent [id] in one transaction. */
    suspend fun addWebSeeds(id: Long, seeds: List<Pair<String, Int>>) {
        seeds.forEach { (url, fileIndex) -> addWebSeed(id, url, fileIndex) }
    }

    suspend fun removeWebSeed(id: Long, seedId: Long)

    /** A web source that failed is tried again. */
    suspend fun retryWebSeed(id: Long, seedId: Long) {}
}
