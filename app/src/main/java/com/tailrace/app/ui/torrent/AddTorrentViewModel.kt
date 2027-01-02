package com.tailrace.app.ui.torrent

import android.content.Context
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.code
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.NewDownloadRequest
import com.tailrace.app.data.repository.TorrentChoice
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.DuplicateCheck
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.engine.VpnMonitor
import com.tailrace.app.engine.torrent.MetadataProgress
import com.tailrace.app.engine.torrent.TorrentInspector
import com.tailrace.app.engine.torrent.TorrentMeta
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject

/** Where the sheet is: asking peers for the file list, showing it, or unable to read the torrent. */
sealed interface TorrentPhase {
    data class Loading(val peers: Int = 0, val waitingForVpn: Boolean = false) : TorrentPhase

    data class Ready(val meta: TorrentMeta) : TorrentPhase

    data class Failed(val error: DownloadError, val detail: String? = null) : TorrentPhase
}

data class AddTorrentUiState(
    /** The name of the `.torrent` file it was read from (empty until it is known); null for a magnet link. */
    val fromFile: String? = null,
    val magnet: String? = null,
    val name: String = "",
    val phase: TorrentPhase = TorrentPhase.Loading(),
    /** Each file's priority, by index (Normal unless changed; Don't download leaves it out). */
    val priorities: Map<Int, FilePriority> = emptyMap(),
    val folder: String = "",
    val sequential: Boolean = false,
    val firstLastFirst: Boolean = false,
    val wifiOnly: Boolean = false,
    /** "Only over a VPN" is on and there is none: the torrent will wait. */
    val waitsForVpn: Boolean = false,
    /**
     * The picked folder can't be written by libtorrent itself (no All files access): the torrent
     * downloads in app storage and is copied there when finished.
     */
    val copiedToFolder: Boolean = false,
    /** Files under the torrent's name are in the folder already: [useExisting] goes on from them, else it gets a folder of its own. */
    val alreadyThere: Boolean = false,
    val useExisting: Boolean = false,
    val starting: Boolean = false,
    /** The same torrent is already one of the downloads: adding it again would fight over its files. */
    val alreadyAdded: Boolean = false,
    val notificationPromptShown: Boolean = false,
    /** The settings are being read, and whether the torrent is there already looked up: not before may it start. */
    val opening: Boolean = false,
    /** It couldn't be added: Download tries again. */
    val notAdded: Boolean = false,
) {
    val meta: TorrentMeta? get() = (phase as? TorrentPhase.Ready)?.meta

    /** The torrent's files, each with the priority picked for it (made once per state: a torrent may have thousands). */
    val files: List<TorrentFile> by lazy { meta?.files?.map { it.copy(priority = priorities[it.index] ?: FilePriority.NORMAL) }.orEmpty() }

    /** Files to fetch, by index. */
    val selected: Set<Int> by lazy { files.filter { it.wanted }.mapTo(HashSet()) { it.index } }

    /** A magnet link can be added before its file list arrives (everything is fetched then); a list needs one file ticked. */
    val canStart: Boolean
        get() = !opening && !starting && !alreadyAdded && when (phase) {
            is TorrentPhase.Loading -> magnet != null
            is TorrentPhase.Ready -> selected.isNotEmpty()
            // No peer sent the list in time: it can still be added, and asked for again while it runs.
            is TorrentPhase.Failed -> magnet != null && phase.error == DownloadError.TORRENT_NO_METADATA
        }
}

sealed interface AddTorrentEvent {
    /** These files (one, or a folder's) set to [priority]. */
    data class Priority(val indices: List<Int>, val priority: FilePriority) : AddTorrentEvent

    data object SelectAll : AddTorrentEvent

    data object SelectNone : AddTorrentEvent

    data class Folder(val folder: String) : AddTorrentEvent

    /** Back on screen (from Android's All files access page, maybe): is the folder writable now? */
    data object CheckFolder : AddTorrentEvent

    data class Sequential(val on: Boolean) : AddTorrentEvent

    data class FirstLastFirst(val on: Boolean) : AddTorrentEvent

    data class UseExisting(val on: Boolean) : AddTorrentEvent

    data class WifiOnly(val on: Boolean) : AddTorrentEvent

    data class Start(val at: Instant? = null) : AddTorrentEvent

    data object NotificationPromptShown : AddTorrentEvent
}

/**
 * The Add torrent sheet: reads the `.torrent` file, or asks the swarm for a magnet link's file
 * list, lets the user tick files, then adds the download.
 */
@HiltViewModel
class AddTorrentViewModel @Inject constructor(
    private val inspector: TorrentInspector,
    private val repository: DownloadRepository,
    private val settings: SettingsRepository,
    private val vpn: VpnMonitor,
    @param:ApplicationContext private val context: Context,
    private val partFiles: com.tailrace.app.engine.PartFiles,
) : ViewModel() {
    private val _state = MutableStateFlow(AddTorrentUiState())
    val state: StateFlow<AddTorrentUiState> = _state.asStateFlow()

    private val started = Channel<Long>(Channel.BUFFERED)

    /** The new download's id, once added. */
    val starts: Flow<Long> = started.receiveAsFlow()

    private var source: String? = null
    private var loading: Job? = null

    /** Starts over for [link]: a magnet link, or the content URI of a `.torrent` file. Again for the same one does nothing. */
    fun open(link: String) {
        if (link == source) return
        source = link
        // One that was still being added when its sheet closed isn't this sheet's.
        while (started.tryReceive().isSuccess) { }
        loading?.cancel()
        val magnet = MagnetLinks.find(link)
        _state.value = AddTorrentUiState(
            opening = true,
            magnet = magnet,
            fromFile = if (magnet == null) "" else null,
            name = magnet?.let { MagnetLinks.displayName(it) ?: MagnetLinks.infoHash(it) }.orEmpty(),
        )
        loading = viewModelScope.launch {
            val defaults = settings.settings.first()
            val added = magnet?.let(MagnetLinks::infoHash)?.let { isAdded(it) } ?: false
            _state.update {
                it.copy(
                    // Unless one was picked in that moment.
                    folder = it.folder.ifEmpty { defaults.defaultFolder },
                    wifiOnly = defaults.wifiOnlyByDefault,
                    notificationPromptShown = defaults.notificationPromptShown,
                    alreadyAdded = added,
                    opening = false,
                )
            }
            checkFolder()
            watchVpn()
            if (magnet != null) {
                fetch(magnet)
            } else {
                try {
                    // The app the file is from is asked for its name: one that takes its time must not hold the screen up.
                    launch {
                        val name = withContext(Dispatchers.IO) { displayName(link) }
                        _state.update { it.copy(fromFile = name) }
                    }
                    val bytes = withContext(Dispatchers.IO) {
                        // A .torrent is kilobytes, a few megabytes at most: anything bigger was picked by mistake.
                        context.contentResolver.openInputStream(link.toUri())?.use { input ->
                            val read = input.readNBytesCompat(MAX_TORRENT_BYTES + 1)
                            if (read.size > MAX_TORRENT_BYTES) throw java.io.IOException("Too big for a .torrent file")
                            read
                        }
                    } ?: throw java.io.IOException("Can't read the file")
                    ready(withContext(Dispatchers.Default) { inspector.parse(bytes) })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(phase = TorrentPhase.Failed(DownloadError.TORRENT_INVALID, e.message)) }
                }
            }
        }
    }

    /** The sheet went away: stop asking the swarm, and start fresh next time. */
    fun close() {
        loading?.cancel()
        loading = null
        source = null
        // The next sheet shows its first frame before [open] runs: not with this torrent in it.
        _state.value = AddTorrentUiState()
    }

    private fun CoroutineScope.watchVpn() = launch {
        combine(vpn.state, settings.settings) { v, s -> s.torrentVpnOnly && !v.connected }.collect { waits ->
            _state.update { it.copy(waitsForVpn = waits) }
        }
    }

    /** Asks the swarm for the file list of [magnet]. */
    private suspend fun fetch(magnet: String) {
        inspector.fetch(magnet).collect { progress ->
            when (progress) {
                is MetadataProgress.Searching -> _state.update { if (it.phase is TorrentPhase.Loading) it.copy(phase = TorrentPhase.Loading(progress.peers)) else it }
                MetadataProgress.WaitingForVpn -> _state.update { if (it.phase is TorrentPhase.Loading) it.copy(phase = TorrentPhase.Loading(waitingForVpn = true)) else it }
                is MetadataProgress.Found -> ready(progress.meta)
                is MetadataProgress.Failed -> _state.update { it.copy(phase = TorrentPhase.Failed(progress.error, progress.detail)) }
            }
        }
    }

    /** Whether a download already has the torrent [infoHash] names. */
    private suspend fun isAdded(infoHash: String): Boolean = DuplicateCheck.hasTorrent(repository.downloads.first(), infoHash)

    private suspend fun ready(meta: TorrentMeta) {
        val added = isAdded(meta.infoHash)
        _state.update { it.copy(phase = TorrentPhase.Ready(meta), name = meta.name, priorities = emptyMap(), alreadyAdded = it.alreadyAdded || added) }
        checkFolder()
    }

    fun onEvent(event: AddTorrentEvent) {
        when (event) {
            is AddTorrentEvent.Priority -> _state.update { s -> s.copy(priorities = s.priorities + event.indices.associateWith { event.priority }) }
            // All: the ones left out come back (at Normal), the rest keep theirs; None: all left out.
            AddTorrentEvent.SelectAll -> _state.update { s -> s.copy(priorities = s.priorities.filterValues { it != FilePriority.SKIP }) }
            AddTorrentEvent.SelectNone -> _state.update { s -> s.copy(priorities = s.meta?.files?.associate { it.index to FilePriority.SKIP }.orEmpty()) }
            is AddTorrentEvent.Folder -> {
                _state.update { it.copy(folder = event.folder) }
                checkFolder()
            }
            AddTorrentEvent.CheckFolder -> checkFolder()
            is AddTorrentEvent.Sequential -> _state.update { it.copy(sequential = event.on) }
            is AddTorrentEvent.FirstLastFirst -> _state.update { it.copy(firstLastFirst = event.on) }
            is AddTorrentEvent.UseExisting -> _state.update { it.copy(useExisting = event.on) }
            is AddTorrentEvent.WifiOnly -> _state.update { it.copy(wifiOnly = event.on) }
            is AddTorrentEvent.Start -> start(event.at)
            AddTorrentEvent.NotificationPromptShown -> {
                _state.update { it.copy(notificationPromptShown = true) }
                viewModelScope.launch { settings.setNotificationPromptShown() }
            }
        }
    }

    private fun start(at: Instant?) {
        val s = _state.value
        if (!s.canStart) return
        val meta = s.meta
        // The link as given keeps everything it says (trackers, peers); a .torrent file's is made from it.
        val magnet = s.magnet ?: meta?.magnet ?: return
        _state.update { it.copy(starting = true, notAdded = false) }
        // The download takes over from here (and the session hands it the torrent).
        loading?.cancel()
        val mine = source
        val priorities = meta?.let { prioritiesByIndex(s.files) }
        viewModelScope.launch {
            try {
                val id = repository.enqueue(
                    NewDownloadRequest(
                        url = magnet,
                        fileName = s.name.ifBlank { meta?.infoHash ?: MagnetLinks.infoHash(magnet).orEmpty() },
                        folder = s.folder,
                        connections = 1,
                        wifiOnly = s.wifiOnly,
                        hashCheck = null,
                        startAt = at,
                        torrent = TorrentChoice(
                            infoHash = meta?.infoHash ?: MagnetLinks.infoHash(magnet).orEmpty(),
                            meta = meta,
                            priorities = priorities,
                            sequential = s.sequential,
                            firstLastFirst = s.firstLastFirst,
                            useExisting = s.alreadyThere && s.useExisting,
                        ),
                    ),
                )
                // [starting] stays: the sheet is about to close, and a second tap would add the torrent again.
                if (source == mine) started.send(id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Tailrace", "Couldn't add torrent", e)
                if (source == mine) stayOpen()
            }
        }
    }

    /** It couldn't be added: everything chosen stays, for another try, and a list still being asked for is asked for again. */
    private fun stayOpen() {
        _state.update { it.copy(starting = false, notAdded = true) }
        val waitingFor = _state.value.magnet?.takeIf { _state.value.phase is TorrentPhase.Loading }
        loading = viewModelScope.launch {
            watchVpn()
            waitingFor?.let { fetch(it) }
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun checkFolder() {
        val folder = _state.value.folder
        val meta = _state.value.meta
        viewModelScope.launch {
            val copied = folder.isNotEmpty() && withContext(Dispatchers.IO) { !partFiles.torrentWritesInPlace(folder) }
            val there = folder.isNotEmpty() && meta != null && runCatching {
                partFiles.torrentWouldMeet(
                    DownloadEntity(
                        url = _state.value.magnet ?: meta.magnet, fileName = meta.name, folder = folder, connections = 1, createdAt = 0,
                        category = meta.files.maxByOrNull { it.sizeBytes }?.let { FileCategory.of(null, it.name) } ?: FileCategory.OTHER,
                        status = DownloadStatus.QUEUED, kind = DownloadKind.TORRENT,
                    ),
                    meta.root,
                    meta.files.map(meta::onDisk),
                )
            }.getOrDefault(false)
            _state.update {
                if (it.folder == folder && it.meta === meta) it.copy(copiedToFolder = copied, alreadyThere = there, useExisting = it.useExisting && there) else it
            }
        }
    }

    private companion object {
        const val MAX_TORRENT_BYTES = 20 * 1024 * 1024
    }

    private fun displayName(uri: String): String = runCatching {
        context.contentResolver.query(uri.toUri(), arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.toUri().lastPathSegment.orEmpty()
}

/**
 * [files]' priorities as the download keeps them: one character per file index. A v2 or hybrid
 * torrent has padding files between its own, never shown, so a file's place in the list isn't its
 * index; the gaps stay Normal (libtorrent fills padding itself).
 */
internal fun prioritiesByIndex(files: List<TorrentFile>): String {
    val byIndex = files.associate { it.index to it.priority }
    val count = (files.maxOfOrNull { it.index } ?: -1) + 1
    return String(CharArray(count) { i -> (byIndex[i] ?: FilePriority.NORMAL).code })
}
