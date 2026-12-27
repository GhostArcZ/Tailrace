package com.tailrace.app.domain.model

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant

/** One connection's byte range and how much of it is on disk. */
data class SegmentProgress(
    val start: Long,
    val endInclusive: Long,
    val written: Long,
) {
    val length: Long get() = endInclusive - start + 1
    val fraction: Float get() = if (length <= 0) 0f else (written.toFloat() / length).coerceIn(0f, 1f)
}

enum class LinkReason { INITIAL, CHANGED, RESTARTED }

data class LinkEntry(val url: String, val addedAt: Instant, val reason: LinkReason)

data class Download(
    val id: Long,
    val url: String,
    val fileName: String,
    val category: FileCategory,
    val status: DownloadStatus,
    val totalBytes: Long?,
    val downloadedBytes: Long,
    val bytesPerSecond: Long = 0,
    val etaSeconds: Long? = null,
    val connections: Int = 1,
    val resumable: Boolean = false,
    val segments: List<SegmentProgress> = emptyList(),
    val error: DownloadError? = null,
    /** Technical reason for [error], for the Details screen: "HTTP 403", "SocketTimeoutException: timeout". */
    val errorDetail: String? = null,
    val createdAt: Instant,
    val startedAt: Instant? = null,
    val completedAt: Instant? = null,
    /** How long it ran in all, pauses and waits left out; null when that wasn't counted. */
    val activeMs: Long? = null,
    val scheduledAt: Instant? = null,
    /** The whole path of the folder it is saved to. */
    val savedTo: String = "",
    val wifiOnly: Boolean = false,
    val hashCheck: HashCheck? = null,
    val linkHistory: List<LinkEntry> = emptyList(),
    /** 0..1 while the file is being hashed. */
    val hashProgress: Float? = null,
    /** Where the finished file is: a content URI, or a file path on Android 8–9. */
    val fileLocation: String? = null,
    val mimeType: String? = null,
    /** The destination as configured (relative path or SAF tree URI). */
    val folder: String = "",
    /** Set for a download started from the Browser tab. */
    val browserSession: BrowserSession? = null,
    val kind: DownloadKind = DownloadKind.FILE,
    /** This download's own speed cap, bytes per second; 0 is none. */
    val speedLimit: Long = 0,
    /** Place in line: of the downloads waiting to start, the lowest starts first. */
    val queueOrder: Long = 0,
    /** A torrent's files, peers and pieces; null for any other kind. */
    val torrent: TorrentState? = null,
    /** Its speeds of the last minute, a second apart, oldest first; only for the one download Details shows. */
    val recentSpeeds: List<Long> = emptyList(),
) {
    val isStream: Boolean get() = kind == DownloadKind.STREAM

    val isTorrent: Boolean get() = kind == DownloadKind.TORRENT

    /** A file a web page made itself: its link means nothing outside that page. */
    val isPageMade: Boolean get() = kind == DownloadKind.FILE && url.startsWith(PAGE_MADE_LINK)

    /**
     * A torrent that has finished, whether paused or sharing (its files all in): it stays where
     * finished downloads are, so Pause and Resume only change its button. Also while it saves its
     * files again after sharing ([DownloadStatus.PUBLISHING], over in a moment): no "Saving…" in
     * between. A torrent sharing for the first time has [completedAt] from when it finished.
     */
    val isFinishedTorrent: Boolean
        get() = isTorrent && completedAt != null &&
            (status == DownloadStatus.COMPLETED || status == DownloadStatus.SEEDING || status == DownloadStatus.PUBLISHING)

    /**
     * Listed with the finished downloads: one that is completed, a torrent that shares, or a finished
     * torrent that is paused, held back or starting again with everything still here (a pause from its
     * notification, the VPN dropping). It moves back up only when it has something to fetch.
     */
    val staysWithFinished: Boolean
        get() {
            if (status == DownloadStatus.COMPLETED || isFinishedTorrent) return true
            if (!isTorrent || completedAt == null || totalBytes == null || downloadedBytes < totalBytes) return false
            return status == DownloadStatus.PAUSED || status == DownloadStatus.QUEUED ||
                status == DownloadStatus.CONNECTING || status.isWaitingForCondition
        }

    /** A torrent has no link to swap for a mirror. */
    val canChangeLink: Boolean get() = !isTorrent && status.canChangeLink

    /** 0..1, or null when the size is unknown. */
    val progress: Float?
        get() = totalBytes?.takeIf { it > 0 }?.let { (downloadedBytes.toFloat() / it).coerceIn(0f, 1f) }

    val host: String
        get() = url.toHttpUrlOrNull()?.host.orEmpty()

    /** For a torrent: what it has sent for each byte it holds. */
    val shareRatio: Float get() = torrent?.ratio(downloadedBytes) ?: 0f
}

/** How the link of a file that a web page made in its own memory begins. */
const val PAGE_MADE_LINK = "blob:"
