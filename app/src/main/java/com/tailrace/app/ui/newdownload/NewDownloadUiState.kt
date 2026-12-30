package com.tailrace.app.ui.newdownload

import androidx.compose.ui.graphics.ImageBitmap
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.data.repository.isWebPage
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.Duplicate
import com.tailrace.app.domain.model.DuplicateKind
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.engine.hash.HashInput
import com.tailrace.app.engine.http.FoundChecksum
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamRefusal
import java.time.Instant

sealed interface ProbeState {
    data object Idle : ProbeState
    data object Probing : ProbeState
    data class Ready(val result: ProbeResult) : ProbeState
    data object InvalidUrl : ProbeState
    data object Unreachable : ProbeState
    data class HttpError(val code: Int) : ProbeState

    /** A streaming video that can be saved as a file. */
    data class Stream(val info: StreamInfo) : ProbeState

    /** A streaming video that can't be saved. */
    data class StreamRefused(val reason: StreamRefusal) : ProbeState

    /**
     * A torrent, among several links (one alone has its own sheet): [meta] for a `.torrent` file's,
     * null for a magnet link, whose files the peers tell once it runs.
     */
    data class Torrent(val magnet: String, val infoHash: String, val meta: com.tailrace.app.engine.torrent.TorrentMeta? = null) : ProbeState
}

/** The download that this one would repeat, waiting for the user to say what to do. */
data class DuplicatePrompt(val duplicate: Duplicate, val startAt: Instant?) {
    /** Starting the finished download over, in place of the old one. Not for a "Later" download. */
    val canReplace: Boolean
        get() = duplicate.kind == DuplicateKind.SAME_LINK && duplicate.download.status == DownloadStatus.COMPLETED && startAt == null
}

data class NewDownloadUiState(
    val link: String = "",
    val probe: ProbeState = ProbeState.Idle,
    /** The paste chip was tapped and what was copied holds no link. */
    val pastedNoLink: Boolean = false,
    val fileName: String = "",
    val folder: String = "",
    val connections: Int = 8,
    val verifyExpanded: Boolean = false,
    val hashAlgorithm: HashAlgorithm = HashAlgorithm.Default,
    val expectedHash: String = "",
    val wifiOnly: Boolean = false,
    val autoVerify: Boolean = true,
    val submitting: Boolean = false,
    val notificationPromptShown: Boolean = true,
    val duplicate: DuplicatePrompt? = null,
    /** Which of a stream's qualities is picked. */
    val qualityIndex: Int = 0,
    /** A checksum published next to the file, offered as the expected hash. */
    val foundChecksum: FoundChecksum? = null,
    /** Which of a stream's subtitles are saved beside the video; -1 for none. */
    val subtitleIndex: Int = -1,
    /** The video picked in the Browser: shown in place of the link. */
    val video: BrowserSession.VideoCard? = null,
    val picture: ImageBitmap? = null,
    /** How many other videos its page has. */
    val others: Int = 0,
    /** The qualities the video comes in, the best first; none or one: nothing to choose. */
    val options: List<VideoOption> = emptyList(),
    /** The one of [options] the page's player is on. */
    val playing: VideoOption? = null,
    /** The video is one of the downloads already. */
    val existing: Download? = null,
) {
    /** The one of [options] that is picked. */
    val option: VideoOption? get() = options.firstOrNull { it.url == link && it.index == qualityIndex }

    /** How long the video is: the stream says it best, else the page. */
    val videoSeconds: Double? get() = (probe as? ProbeState.Stream)?.info?.durationSec?.takeIf { it > 0 } ?: video?.seconds

    /** How much room it takes, as far as is known. */
    val bytes: Long? get() = (probe as? ProbeState.Ready)?.result?.totalBytes ?: option?.bytes

    val isStream: Boolean get() = probe is ProbeState.Stream

    /** The link leads to a page to read rather than to a file: it can be saved, but is rarely what was meant. */
    val isWebPage: Boolean get() = video == null && (probe as? ProbeState.Ready)?.result?.isWebPage() == true

    /** The link is one, but asking about it failed: it may work the next time. */
    val canRetry: Boolean get() = probe is ProbeState.Unreachable || probe is ProbeState.HttpError

    /** An empty hash means "don't verify"; anything else must be valid for the algorithm. */
    val hashCheck: HashInput.Check get() = HashInput.check(expectedHash, hashAlgorithm)

    val hashUsable: Boolean
        get() = isStream || !verifyExpanded || hashCheck is HashInput.Check.Empty || hashCheck is HashInput.Check.Valid

    val canStart: Boolean get() = (probe is ProbeState.Ready || probe is ProbeState.Stream) && fileName.isNotBlank() && !submitting && hashUsable
}

sealed interface NewDownloadEvent {
    data class LinkChanged(val link: String) : NewDownloadEvent
    data object ClearLink : NewDownloadEvent
    data class Rename(val fileName: String) : NewDownloadEvent

    /** One of [NewDownloadUiState.options] was picked, by its place in them. */
    data class QualityChanged(val index: Int) : NewDownloadEvent

    /** The link or the video couldn't be checked: once more. */
    data object Retry : NewDownloadEvent

    /** The subtitles to save with a stream (-1: none). */
    data class SubtitleChanged(val index: Int) : NewDownloadEvent
    data class FolderChanged(val folder: String) : NewDownloadEvent
    data class ConnectionsChanged(val connections: Int) : NewDownloadEvent
    data object ToggleVerify : NewDownloadEvent
    data class AlgorithmChanged(val algorithm: HashAlgorithm) : NewDownloadEvent
    /** [pasted] text picks the algorithm from its length. */
    data class HashChanged(val hash: String, val pasted: Boolean = false) : NewDownloadEvent
    data class WifiOnlyChanged(val wifiOnly: Boolean) : NewDownloadEvent
    data object DownloadNow : NewDownloadEvent
    data class Schedule(val startAt: Instant) : NewDownloadEvent
    data object NotificationPromptShown : NewDownloadEvent

    /** Checks the download against the checksum found next to it. */
    data object UseFoundChecksum : NewDownloadEvent

    /** Download it anyway: the new file gets its own name. */
    data object DuplicateKeepBoth : NewDownloadEvent

    /** Start the finished download over, replacing its file. */
    data object DuplicateReplace : NewDownloadEvent
    data object DuplicateShow : NewDownloadEvent

    /** Opens [NewDownloadUiState.existing]. */
    data object OpenExisting : NewDownloadEvent
    data object DuplicateDismiss : NewDownloadEvent
}

sealed interface NewDownloadEffect {
    /** The link is checked and was asked to start by itself: goes the way of the Download now button. */
    data object StartNow : NewDownloadEffect

    data class Started(val id: Long) : NewDownloadEffect

    /** The user chose to look at the download that this one would repeat. */
    data class ShowExisting(val id: Long) : NewDownloadEffect

    /** The user chose to open the finished file they already have. */
    data class OpenFile(val download: Download) : NewDownloadEffect

    /** The text pasted or shared holds several links: they go to the sheet for several at once. */
    data class SeveralLinks(val links: List<String>, val session: BrowserSession?) : NewDownloadEffect

    /** The link is a magnet link: it goes to the Add torrent sheet. */
    data class Torrent(val link: String) : NewDownloadEffect
}

/** The server is there, but gives something else, or nothing, for the link. */
internal fun hasRunOut(outcome: ProbeOutcome?): Boolean = when (outcome) {
    is ProbeOutcome.HttpError -> outcome.code in ACCESS_ERRORS || outcome.code == HTTP_NOT_FOUND
    is ProbeOutcome.Success -> outcome.result.isWebPage()
    else -> false
}

internal fun com.tailrace.app.data.repository.ProbeResult.isTorrentFile(): Boolean =
    com.tailrace.app.engine.torrent.TorrentFileFetcher.isTorrentLink(finalUrl, mimeType, null) || fileName.endsWith(".torrent", ignoreCase = true)

internal val ACCESS_ERRORS = setOf(401, 403, 410)
internal const val HTTP_NOT_FOUND = 404
