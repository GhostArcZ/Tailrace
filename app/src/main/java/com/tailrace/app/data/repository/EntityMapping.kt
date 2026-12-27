package com.tailrace.app.data.repository

import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.LinkHistoryEntity
import com.tailrace.app.data.db.SegmentEntity
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.LinkEntry
import com.tailrace.app.domain.model.SegmentProgress
import com.tailrace.app.engine.LiveStats
import com.tailrace.app.util.savedPath
import java.time.Instant

fun DownloadEntity.toDomain(
    live: LiveStats?,
    segments: List<SegmentEntity> = emptyList(),
    links: List<LinkHistoryEntity> = emptyList(),
    hashProgress: Float? = null,
    torrent: com.tailrace.app.domain.model.TorrentState? = null,
): Download = Download(
    id = id,
    url = url,
    fileName = fileName,
    category = category,
    status = status,
    totalBytes = live?.totalBytes ?: totalBytes,
    // While it runs, the engine's once-a-second figure (never behind what is saved, and a torrent's
    // can go down when a file is unticked): the amount changes on the same beat as the speed.
    downloadedBytes = live?.downloadedBytes ?: downloadedBytes,
    bytesPerSecond = live?.bytesPerSecond ?: 0,
    etaSeconds = live?.etaSeconds,
    // A stream saved before its number was capped still uses no more than the cap.
    connections = when {
        // A small file has fewer ranges than that; one whose ranges were split has more.
        segments.isNotEmpty() -> minOf(segments.size, connections)
        kind == DownloadKind.STREAM -> connections.coerceAtMost(AppSettings.MAX_STREAM_CONNECTIONS)
        else -> connections
    },
    resumable = resumable,
    // Asked for (Details): as the running task has them, else as they were saved.
    segments = if (segments.isEmpty()) {
        emptyList()
    } else {
        live?.segments ?: segments.filter { it.endInclusive < 0 || it.length > 0 }.map { SegmentProgress(it.start, it.endInclusive, it.written) }.sortedBy { it.start }
    },
    error = error,
    errorDetail = errorDetail,
    createdAt = Instant.ofEpochMilli(createdAt),
    startedAt = startedAt?.let(Instant::ofEpochMilli),
    completedAt = completedAt?.let(Instant::ofEpochMilli),
    activeMs = activeMs,
    scheduledAt = scheduledAt?.let(Instant::ofEpochMilli),
    savedTo = savedPath(folder, finalPath, partLocation),
    wifiOnly = wifiOnly,
    hashCheck = HashCheck(
        algorithm = hashAlgorithm ?: HashAlgorithm.Default,
        expected = expectedHash,
        auto = autoVerify,
        state = verifyState,
        computed = computedHash,
    ),
    linkHistory = links.map { LinkEntry(it.url, Instant.ofEpochMilli(it.addedAt), it.reason) },
    hashProgress = hashProgress,
    // A torrent of several files opens its biggest one; its folder is no file to open.
    fileLocation = torrent?.mainFile?.location ?: finalPath,
    mimeType = torrent?.mainFile?.takeIf { it.location != null }?.let { com.tailrace.app.engine.android.AndroidPartFiles.mimeTypeOf(it.name, null) } ?: mimeType,
    folder = folder,
    browserSession = session(),
    kind = kind,
    speedLimit = speedLimit,
    queueOrder = queueOrder,
    // Upload and download speeds both from the engine's once-a-second figures.
    torrent = torrent?.let { t -> if (live != null) t.copy(uploadBytesPerSecond = live.uploadBytesPerSecond) else t },
)

/** The Browser session this download was started with, if any. */
fun DownloadEntity.session(): BrowserSession? = if (browserSession) BrowserSession(userAgent, referer, privateSession = privateSession) else null
