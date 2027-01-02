package com.tailrace.app.ui.details

import com.tailrace.app.R
import com.tailrace.app.util.launchAction
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.IntentSender
import com.tailrace.app.data.repository.DeleteResult
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.CheckResult
import com.tailrace.app.domain.model.Download
import com.tailrace.app.engine.hash.HashInput
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.LinkCheck
import com.tailrace.app.domain.model.LinkCheckKind
import com.tailrace.app.domain.model.Links
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject

enum class ChangeLinkError { INVALID, UNREACHABLE }

data class ChangeLinkUiState(
    val newLink: String = "",
    val checking: Boolean = false,
    val checks: List<LinkCheck> = emptyList(),
    val error: ChangeLinkError? = null,
    /** The new link's probe; its validators replace the old ones on update. */
    val probe: ProbeResult? = null,
) {
    val canResume: Boolean
        get() = !checking && checks.isNotEmpty() && checks.none { it.result == CheckResult.FAIL || it.result == CheckResult.PENDING }

    val canRestart: Boolean get() = !checking && error == null && checks.isNotEmpty()
}

sealed interface DetailsUiState {
    data object Loading : DetailsUiState
    data object NotFound : DetailsUiState
    data class Ready(
        val download: Download,
        val changeLink: ChangeLinkUiState?,
        val webLink: WebLinkUiState? = null,
        /** A torrent's trackers, peers and file details, while the screen is shown. */
        val torrentLive: com.tailrace.app.domain.model.TorrentLive? = null,
    ) : DetailsUiState
}

sealed interface DetailsEvent {
    data object Pause : DetailsEvent
    data object Resume : DetailsEvent
    data object Retry : DetailsEvent
    data object Cancel : DetailsEvent
    /** Asks to delete (the screen confirms first). */
    data object Delete : DetailsEvent

    /** The user confirmed: delete the download, and its file too when [deleteFile]. */
    data class ConfirmDelete(val deleteFile: Boolean) : DetailsEvent

    /** The user approved the system's delete dialog: finish without asking again. */
    data object DeleteAfterConsent : DetailsEvent
    data class AlgorithmChanged(val algorithm: HashAlgorithm) : DetailsEvent
    /** [pasted] text picks the algorithm from its length; typed text doesn't flip it mid-way. */
    data class HashChanged(val hash: String, val pasted: Boolean = false) : DetailsEvent
    data object Verify : DetailsEvent
    data object KeepAnyway : DetailsEvent
    data object Redownload : DetailsEvent
    data class AutoVerifyChanged(val auto: Boolean) : DetailsEvent

    /** Puts this waiting download first in line. */
    data object StartNext : DetailsEvent

    /** This download's own speed cap, bytes per second; 0 removes it. */
    data class SpeedLimit(val bytesPerSecond: Long) : DetailsEvent
    data object OpenChangeLink : DetailsEvent

    /** A torrent stops uploading to others. */
    data object StopSharing : DetailsEvent

    /** A finished torrent shares (seeds) again. */
    data object StartSharing : DetailsEvent

    /** A torrent's file opened as it is now, finished or not. */
    data class OpenTorrentFile(val index: Int, val name: String) : DetailsEvent

    /** Trackers added to the torrent, one link each. */
    data class AddTrackers(val urls: List<String>) : DetailsEvent

    /** A tracker taken off ([replacement]: changed to it). */
    data class RemoveTracker(val url: String, val replacement: String? = null) : DetailsEvent

    /** Every tracker asked for peers now. */
    data object Reannounce : DetailsEvent

    /** A peer to connect to, "address:port". */
    data class AddPeer(val address: String) : DetailsEvent

    /** The torrent's own upload cap, bytes per second (0: none). */
    data class UploadLimit(val bytesPerSecond: Long) : DetailsEvent

    /** The torrent's own sharing goal (null: as Settings says). */
    data class SeedGoalChanged(val goal: com.tailrace.app.domain.model.SeedGoal?) : DetailsEvent

    /** The torrent's files move to a picked folder. */
    data class MoveTo(val folder: String) : DetailsEvent

    /** The torrent's `.torrent` file written to a document the user made. */
    data class SaveTorrentFile(val uri: String) : DetailsEvent

    /** A torrent file to fetch, skip, or fetch first. */
    data class TorrentFile(val index: Int, val priority: com.tailrace.app.domain.model.FilePriority) : DetailsEvent

    /** Several of a torrent's files (a folder's) set to one priority at once. */
    data class TorrentFiles(val indices: List<Int>, val priority: com.tailrace.app.domain.model.FilePriority) : DetailsEvent

    /** A torrent's pieces in order (a video plays before it is finished). */
    data class Sequential(val on: Boolean) : DetailsEvent

    /** A torrent's files are checked against its hashes again; what is damaged or missing is fetched. */
    data object Recheck : DetailsEvent

    /** The Add web link sheet, for [fileIndex] (or the biggest file the torrent fetches). */
    data class OpenWebLink(val fileIndex: Int? = null) : DetailsEvent
    data class WebLinkChanged(val link: String) : DetailsEvent
    data class WebLinkFile(val fileIndex: Int) : DetailsEvent
    data object AddWebLink : DetailsEvent
    data object DismissWebLink : DetailsEvent
    data class RemoveWebSeed(val seedId: Long) : DetailsEvent

    /** "Try again" on a web source that failed. */
    data class RetryWebSeed(val seedId: Long) : DetailsEvent

    /** A torrent's files: first and last pieces first. */
    data class FirstLastFirst(val on: Boolean) : DetailsEvent
    data object DismissChangeLink : DetailsEvent
    data class NewLinkChanged(val link: String) : DetailsEvent
    data class ApplyChangeLink(val restart: Boolean) : DetailsEvent
}

sealed interface DetailsEffect {
    data object Closed : DetailsEffect

    /** Deleted, but Android didn't let the app delete the file itself. */
    data class ClosedFileLeft(val fileName: String) : DetailsEffect

    /** The system must ask the user before a shared file can be deleted. */
    data class RequestConsent(val request: IntentSender) : DetailsEffect

    /** A short message for the snackbar. */
    data class Message(val text: Int) : DetailsEffect

    /** A file to open in another app ([location]: a path or a content URI). */
    data class OpenFile(val location: String, val name: String) : DetailsEffect
}

/**
 * Takes its download id directly (not from the nav route), so the same screen works as a
 * full-screen destination and as the detail pane next to the Downloads list.
 */
@HiltViewModel(assistedFactory = DetailsViewModel.Factory::class)
class DetailsViewModel @AssistedInject constructor(
    @Assisted private val id: Long,
    private val repository: DownloadRepository,
    private val prober: LinkProber,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(id: Long): DetailsViewModel
    }

    private val changeLink = MutableStateFlow<ChangeLinkUiState?>(null)
    private val effectChannel = Channel<DetailsEffect>(Channel.BUFFERED)
    private var probeJob: Job? = null

    val effects: Flow<DetailsEffect> = effectChannel.receiveAsFlow()

    /**
     * The user's latest hash edits, shown right away and saved in the background. The field must
     * not wait for the database to echo each keystroke back: fast typing would race the round trip
     * and drop or reorder characters. Cleared when the screen is left (see [onScreenLeft]).
     */
    private val hashEdit = MutableStateFlow<HashCheck?>(null)

    /** The newest edit that isn't saved yet. */
    private var hashToSave: HashCheck? = null

    /** Says there is one: typing may outpace the database, and only the newest is worth saving. */
    private val hashWrites = Channel<Unit>(Channel.CONFLATED)
    private val savingHash = Mutex()

    /**
     * A torrent's own settings (file priorities, order, caps), saved one at a time in the order
     * they were made: taps in quick succession each wait for the one before, so the last one is
     * what is kept. Saved on the app's scope, not the screen's: taps still waiting when the screen
     * closes are saved all the same (the queue is closed then, and ends once they are).
     */
    private val torrentWrites = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** The Add web link sheet while it is open. */
    private val webLink = MutableStateFlow<WebLinkUiState?>(null)
    private var webLinkCheck: Job? = null

    val state: StateFlow<DetailsUiState> = combine(repository.download(id), changeLink, hashEdit, webLink, repository.torrentLive(id)) { download, sheet, edit, link, live ->
        when {
            download == null -> DetailsUiState.NotFound
            edit == null -> DetailsUiState.Ready(download, sheet, link, live)
            else -> {
                val saved = download.hashCheck ?: HashCheck()
                val shown = saved.copy(algorithm = edit.algorithm, expected = edit.expected, auto = edit.auto)
                DetailsUiState.Ready(download.copy(hashCheck = shown), sheet, link, live)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DetailsUiState.Loading)

    private val current: Download? get() = (state.value as? DetailsUiState.Ready)?.download

    fun onEvent(event: DetailsEvent) {
        when (event) {
            DetailsEvent.Pause -> launch { repository.pause(id) }
            DetailsEvent.Resume -> launch { repository.resume(id) }
            DetailsEvent.Retry -> launch { repository.retry(id) }
            DetailsEvent.Cancel -> launch {
                repository.cancel(id)
                effectChannel.send(DetailsEffect.Closed)
            }
            // Delete is only the screen's question (it never gets here); consent continues a file delete.
            DetailsEvent.Delete -> Unit
            is DetailsEvent.ConfirmDelete, DetailsEvent.DeleteAfterConsent -> launch {
                // Read before deleting: afterwards the download is gone from the state.
                val name = current?.fileName.orEmpty()
                val deleteFile = (event as? DetailsEvent.ConfirmDelete)?.deleteFile ?: true
                when (val result = repository.delete(id, askUser = event is DetailsEvent.ConfirmDelete, deleteFile = deleteFile)) {
                    is DeleteResult.Done -> effectChannel.send(
                        if (result.fileLeftOnDevice) DetailsEffect.ClosedFileLeft(name) else DetailsEffect.Closed,
                    )
                    is DeleteResult.NeedsConsent -> effectChannel.send(DetailsEffect.RequestConsent(result.request))
                }
            }
            is DetailsEvent.AlgorithmChanged -> editHash { it.copy(algorithm = event.algorithm) }
            is DetailsEvent.HashChanged -> editHash { current ->
                val normalized = if (event.pasted) HashInput.normalize(event.hash) else event.hash
                val detected = if (event.pasted) HashInput.detect(normalized, current.algorithm) else null
                current.copy(expected = normalized.ifBlank { null }, algorithm = detected ?: current.algorithm)
            }
            DetailsEvent.Verify -> launch {
                // What was typed last goes first, and nothing older is saved over it afterwards.
                saveHash()
                repository.verify(id)
            }
            DetailsEvent.KeepAnyway -> launch { repository.keepAnyway(id) }
            DetailsEvent.Redownload -> launch { repository.redownload(id) }
            is DetailsEvent.AutoVerifyChanged -> editHash { it.copy(auto = event.auto) }
            DetailsEvent.StartNext -> launch { repository.startNext(id) }
            DetailsEvent.StopSharing -> launch { repository.stopSharing(id) }
            DetailsEvent.StartSharing -> launch { repository.startSharing(id) }
            is DetailsEvent.OpenTorrentFile -> launch {
                val at = repository.torrentFileToOpen(id, event.index)
                effectChannel.send(if (at != null) DetailsEffect.OpenFile(at, event.name) else DetailsEffect.Message(R.string.torrent_file_nothing_yet))
            }
            is DetailsEvent.AddTrackers -> launch { repository.addTrackers(id, event.urls) }
            is DetailsEvent.RemoveTracker -> launch { repository.removeTracker(id, event.url, event.replacement) }
            DetailsEvent.Reannounce -> launch { repository.reannounce(id) }
            is DetailsEvent.AddPeer -> launch { if (!repository.addPeer(id, event.address)) effectChannel.send(DetailsEffect.Message(R.string.torrent_peer_invalid)) }
            is DetailsEvent.UploadLimit -> torrentWrites.trySend { repository.setTorrentUploadLimit(id, event.bytesPerSecond) }
            is DetailsEvent.SeedGoalChanged -> launch { repository.setTorrentSeedGoal(id, event.goal) }
            is DetailsEvent.MoveTo -> launch {
                effectChannel.send(DetailsEffect.Message(R.string.torrent_moving_now))
                effectChannel.send(DetailsEffect.Message(if (repository.moveTorrent(id, event.folder)) R.string.torrent_moving else R.string.torrent_move_failed))
            }
            is DetailsEvent.SaveTorrentFile -> launch {
                effectChannel.send(DetailsEffect.Message(if (repository.saveTorrentFile(id, event.uri)) R.string.torrent_file_saved else R.string.torrent_file_save_failed))
            }
            is DetailsEvent.TorrentFile -> torrentWrites.trySend { repository.setTorrentFiles(id, mapOf(event.index to event.priority)) }
            is DetailsEvent.TorrentFiles -> torrentWrites.trySend { repository.setTorrentFiles(id, event.indices.associateWith { event.priority }) }
            is DetailsEvent.Sequential -> torrentWrites.trySend { repository.setSequential(id, event.on) }
            is DetailsEvent.FirstLastFirst -> torrentWrites.trySend { repository.setFirstLastFirst(id, event.on) }
            is DetailsEvent.SpeedLimit -> launch { repository.setSpeedLimit(id, event.bytesPerSecond) }
            DetailsEvent.Recheck -> launch { repository.recheck(id) }
            is DetailsEvent.OpenWebLink -> openWebLink(event.fileIndex)
            is DetailsEvent.WebLinkChanged -> webLinkChanged(event.link)
            is DetailsEvent.WebLinkFile -> {
                webLink.update { it?.copy(fileIndex = event.fileIndex) }
                checkWebLink()
            }
            DetailsEvent.AddWebLink -> addWebLink()
            DetailsEvent.DismissWebLink -> {
                webLinkCheck?.cancel()
                webLink.value = null
            }
            is DetailsEvent.RemoveWebSeed -> launch { repository.removeWebSeed(id, event.seedId) }
            is DetailsEvent.RetryWebSeed -> launch { repository.retryWebSeed(id, event.seedId) }
            DetailsEvent.OpenChangeLink -> openChangeLink()
            DetailsEvent.DismissChangeLink -> dismissChangeLink()
            is DetailsEvent.NewLinkChanged -> checkNewLink(event.link)
            is DetailsEvent.ApplyChangeLink -> applyChangeLink(event.restart)
        }
    }

    init {
        viewModelScope.launch {
            for (edit in hashWrites) {
                // One failed save must not end the loop: the next edit is saved as usual.
                launchAction("Saving the hash check") { saveHash() }.join()
            }
        }
        appScope.launch {
            for (write in torrentWrites) {
                // One failed save must not end the loop.
                launchAction("Download $id settings") { write() }.join()
            }
        }
    }

    override fun onCleared() {
        torrentWrites.close()
    }

    private fun editHash(transform: (HashCheck) -> HashCheck) {
        val download = current ?: return
        val edit = transform(hashEdit.value ?: download.hashCheck ?: HashCheck())
        hashEdit.value = edit
        hashToSave = edit
        hashWrites.trySend(Unit)
    }

    private suspend fun saveHash() = savingHash.withLock {
        withContext(NonCancellable) {
            hashToSave?.let { edit ->
                repository.updateHashCheck(id, edit)
                if (hashToSave === edit) hashToSave = null
            }
        }
    }

    /**
     * The screen showing this download went away. In the Downloads panes this ViewModel outlives
     * it, and the same download can be edited elsewhere meanwhile (Details from Files), so stop
     * showing the local edit; the next visit reads the saved value. Queued saves still run.
     */
    fun onScreenLeft() {
        hashEdit.value = null
    }

    private fun openChangeLink() {
        // It goes on meanwhile: the new link is compared with its size and version, which don't change as it runs.
        if (current != null) changeLink.value = ChangeLinkUiState()
    }

    private fun dismissChangeLink() {
        probeJob?.cancel()
        changeLink.value = null
    }

    private fun checkNewLink(link: String) {
        changeLink.update { it?.copy(newLink = link, checks = emptyList(), error = null, checking = false, probe = null) }
        probeJob?.cancel()
        if (link.isBlank()) return
        probeJob = viewModelScope.launch {
            delay(PROBE_DEBOUNCE_MS)
            if (Links.normalize(link) == null) {
                changeLink.update { it?.copy(error = ChangeLinkError.INVALID) }
                return@launch
            }
            changeLink.update { sheet ->
                sheet?.copy(checking = true, checks = LinkCheckKind.entries.map { LinkCheck(it, CheckResult.PENDING) })
            }
            when (val outcome = prober.probe(link, current?.let(repository::newLinkSession))) {
                is ProbeOutcome.Success -> {
                    val checks = repository.checkNewLink(id, outcome.result)
                    changeLink.update { it?.copy(checking = false, checks = checks, probe = outcome.result) }
                }
                else -> changeLink.update {
                    it?.copy(checking = false, checks = emptyList(), error = ChangeLinkError.UNREACHABLE)
                }
            }
        }
    }

    private fun applyChangeLink(restart: Boolean) {
        val sheet = changeLink.value ?: return
        val url = Links.normalize(sheet.newLink) ?: return
        probeJob?.cancel()
        changeLink.value = null
        launch { repository.changeLink(id, url, sheet.probe, restart) }
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launchAction("Download $id") { block() }
    }

    private companion object {
        const val WEB_LINK_DEBOUNCE_MS = 400L
        const val STOP_TIMEOUT_MS = 5_000L
        const val PROBE_DEBOUNCE_MS = 500L
    }

    // region Web links

    private fun openWebLink(fileIndex: Int?) {
        val torrent = current?.torrent ?: return
        val file = fileIndex ?: torrent.mainFile?.index ?: torrent.files.firstOrNull()?.index ?: return
        webLinkCheck?.cancel()
        webLink.value = WebLinkUiState(fileIndex = file)
    }

    /** A link typed or pasted: the file it names is picked when the torrent has one by that name, then it is checked. */
    private fun webLinkChanged(link: String) {
        val files = current?.torrent?.files.orEmpty()
        val name = com.tailrace.app.domain.model.Links.decodeSegment(link.trim().substringBefore('?').substringBefore('#').substringAfterLast('/'))
        val named = files.firstOrNull { name != null && it.name.equals(name, ignoreCase = true) }
        // A folder ("…/" or the torrent's own name): all files.
        val root = current?.torrent?.rootFolder
        val folder = root != null && (link.trim().endsWith("/") || name.equals(root, ignoreCase = true))
        val pick = when {
            named != null -> named.index
            folder -> com.tailrace.app.domain.model.WebSeed.ALL_FILES
            else -> null
        }
        webLink.update { it?.copy(link = link, fileIndex = pick ?: it.fileIndex, check = WebLinkCheck.None) }
        checkWebLink(debounce = true)
    }

    /** Asks the server for the file: it must be the size of the torrent's file, and send parts of it. */
    private fun checkWebLink(debounce: Boolean = false) {
        webLinkCheck?.cancel()
        val sheet = webLink.value ?: return
        val link = sheet.link.trim()
        if (link.isEmpty()) return
        if (sheet.fileIndex == com.tailrace.app.domain.model.WebSeed.ALL_FILES) return checkFolderLink(link, debounce)
        val file = current?.torrent?.files?.firstOrNull { it.index == sheet.fileIndex } ?: return
        webLinkCheck = viewModelScope.launch {
            if (debounce) kotlinx.coroutines.delay(WEB_LINK_DEBOUNCE_MS)
            val url = com.tailrace.app.domain.model.Links.normalize(link)
            if (url == null) {
                webLink.update { it?.copy(check = WebLinkCheck.Problem(com.tailrace.app.domain.model.WebSeedProblem.UNREACHABLE)) }
                return@launch
            }
            if (!repository.webSourcesAllowed()) {
                webLink.update { it?.copy(check = WebLinkCheck.NeedsVpn) }
                return@launch
            }
            webLink.update { it?.copy(check = WebLinkCheck.Checking) }
            val check = when (val outcome = prober.probe(url, null)) {
                is com.tailrace.app.data.repository.ProbeOutcome.Success -> {
                    val result = outcome.result
                    when {
                        result.totalBytes != file.sizeBytes -> WebLinkCheck.Problem(com.tailrace.app.domain.model.WebSeedProblem.SIZE_MISMATCH, result.totalBytes)
                        !result.resumable -> WebLinkCheck.Problem(com.tailrace.app.domain.model.WebSeedProblem.NO_RANGES)
                        else -> WebLinkCheck.Ok(file.sizeBytes)
                    }
                }
                else -> WebLinkCheck.Problem(com.tailrace.app.domain.model.WebSeedProblem.UNREACHABLE)
            }
            webLink.update { if (it?.link?.trim() == link && it.fileIndex == file.index) it.copy(check = check) else it }
        }
    }

    /**
     * A link to a folder for all the torrent's files. Its largest file is looked for where a
     * BEP 19 web seed has it (the link, the torrent's name, the file's path), then right in the
     * folder (the link is the torrent's folder): either way it must be the size of the torrent's.
     */
    private fun checkFolderLink(link: String, debounce: Boolean) {
        val torrent = current?.torrent ?: return
        val root = torrent.rootFolder ?: return
        val file = torrent.files.maxByOrNull { it.sizeBytes } ?: return
        webLinkCheck = viewModelScope.launch {
            if (debounce) kotlinx.coroutines.delay(WEB_LINK_DEBOUNCE_MS)
            val normalized = com.tailrace.app.domain.model.Links.normalize(link)
            if (normalized == null) {
                webLink.update { it?.copy(check = WebLinkCheck.Problem(com.tailrace.app.domain.model.WebSeedProblem.UNREACHABLE)) }
                return@launch
            }
            if (!repository.webSourcesAllowed()) {
                webLink.update { it?.copy(check = WebLinkCheck.NeedsVpn) }
                return@launch
            }
            webLink.update { it?.copy(check = WebLinkCheck.Checking) }
            val base = normalized.substringBefore('?').let { if (it.endsWith("/")) it else "$it/" }
            val path = file.path.split('/').joinToString("/", transform = ::urlSegment)
            var sizeSeen: Long? = null
            suspend fun works(url: String): Boolean {
                val outcome = prober.probe(url, null) as? com.tailrace.app.data.repository.ProbeOutcome.Success ?: return false
                if (outcome.result.totalBytes != file.sizeBytes) {
                    sizeSeen = outcome.result.totalBytes
                    return false
                }
                return outcome.result.resumable
            }
            val lastSegment = com.tailrace.app.domain.model.Links.decodeSegment(base.trimEnd('/').substringAfterLast('/'))
            val check = when {
                // The folder holding the torrent's: libtorrent's own web seed.
                works(base + urlSegment(root) + "/" + path) -> WebLinkCheck.Ok(file.sizeBytes, mirror = base, checked = file.name)
                works(base + path) -> if (lastSegment == root) {
                    // The torrent's folder itself: the one above it is a web seed.
                    WebLinkCheck.Ok(file.sizeBytes, mirror = base.trimEnd('/').substringBeforeLast('/') + "/", checked = file.name)
                } else {
                    // Its folder under another name: a link per file, from it.
                    WebLinkCheck.Ok(file.sizeBytes, folder = base, checked = file.name)
                }
                sizeSeen != null -> WebLinkCheck.Problem(com.tailrace.app.domain.model.WebSeedProblem.SIZE_MISMATCH, sizeSeen)
                else -> WebLinkCheck.Problem(com.tailrace.app.domain.model.WebSeedProblem.UNREACHABLE)
            }
            webLink.update { if (it?.link?.trim() == link && it.fileIndex == com.tailrace.app.domain.model.WebSeed.ALL_FILES) it.copy(check = check) else it }
        }
    }

    /** A path segment as a link has it (spaces as %20). */
    private fun urlSegment(segment: String): String = java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    private fun addWebLink() {
        val sheet = webLink.value?.takeIf { it.canAdd } ?: return
        webLink.update { it?.copy(adding = true) }
        val check = sheet.check as? WebLinkCheck.Ok
        launch {
            // Saved as checked: the full link ("example.com/a.mkv" becomes https://…).
            val url = com.tailrace.app.domain.model.Links.normalize(sheet.link) ?: sheet.link.trim()
            try {
                val folder = check?.folder
                when {
                    check?.mirror != null -> repository.addWebSeed(id, check.mirror, com.tailrace.app.domain.model.WebSeed.ALL_FILES)
                    // The torrent's folder under another name: libtorrent can't use it, each file's own link can.
                    folder != null -> {
                        val seeds = current?.torrent?.files.orEmpty().map { f ->
                            (folder + f.path.split('/').joinToString("/", transform = ::urlSegment)) to f.index
                        }
                        repository.addWebSeeds(id, seeds)
                    }
                    else -> repository.addWebSeed(id, url, sheet.fileIndex)
                }
                webLink.value = null
            } finally {
                webLink.update { it?.copy(adding = false) }
            }
        }
    }

    // endregion
}
