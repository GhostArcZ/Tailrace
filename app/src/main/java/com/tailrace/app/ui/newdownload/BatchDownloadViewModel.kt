package com.tailrace.app.ui.newdownload

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.NewDownloadRequest
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.StreamChoice
import com.tailrace.app.data.repository.TorrentChoice
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.DuplicateCheck
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQualities
import com.tailrace.app.engine.stream.StreamQuality
import com.tailrace.app.engine.torrent.TorrentLinks
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

/** One link of several: what checking it said, the name it gets, and whether it is ticked. */
data class BatchItem(
    val url: String,
    val probe: ProbeState = ProbeState.Probing,
    val fileName: String = "",
    val checked: Boolean = true,
    /** Already one of the downloads (same link): left unticked, unless the user ticks it. */
    val duplicate: Boolean = false,
    /** It was to start, but couldn't be added to the downloads. */
    val notAdded: Boolean = false,
) {
    val isTorrent: Boolean get() = probe is ProbeState.Torrent

    /** A torrent that is one of the downloads already: twice, the two would fight over its files. */
    val torrentAlreadyAdded: Boolean get() = isTorrent && duplicate

    /** It can be downloaded: a file or a stream that can be saved, or a torrent. */
    val usable: Boolean get() = probe is ProbeState.Ready || probe is ProbeState.Stream || (isTorrent && !duplicate)

    /** Checked, and it can't be downloaded as things are. */
    val failed: Boolean get() = !usable && !torrentAlreadyAdded && probe !is ProbeState.Probing && probe !is ProbeState.Idle
}

data class BatchUiState(
    val items: List<BatchItem> = emptyList(),
    val folder: String = "",
    val connections: Int = 8,
    val wifiOnly: Boolean = false,
    val submitting: Boolean = false,
    val notificationPromptShown: Boolean = false,
    /** Videos are saved in the best picture up to this high; null: the best there is. */
    val maxHeight: Int? = null,
    /** How many of the batch have started; the sheet then stays only for the links in [items], which haven't. */
    val started: Int = 0,
) {
    /** Links that can't be downloaded; "Check again" asks about them once more. */
    val failed: Int get() = items.count { it.failed }

    /** What "Download" starts: ticked and usable. */
    val toStart: List<BatchItem> get() = items.filter { it.checked && it.usable }
    val checking: Int get() = items.count { it.probe is ProbeState.Probing }
    val canStart: Boolean get() = toStart.isNotEmpty() && !submitting

    /** The picture heights the videos come in, highest first. */
    val heights: List<Int> get() = items.mapNotNull { (it.probe as? ProbeState.Stream)?.info }
        .flatMap { info -> info.qualities.mapNotNull { q -> q.height?.takeIf { it > 0 } } }
        .distinct()
        .sortedDescending()

    /** What a video is saved in. */
    fun qualityOf(info: StreamInfo): StreamQuality = StreamQualities.upTo(info.qualities, maxHeight)
}

sealed interface BatchEffect {
    /** Every link that was wanted has started: nothing is left to say, and the sheet closes. */
    data class Started(val count: Int) : BatchEffect
}

/**
 * Several links at once (shared or pasted together): each is checked as New download checks one,
 * four at a time (a magnet link needs no check, a link to a `.torrent` file is that torrent), and those ticked start with one folder, one number of connections and one
 * network choice. The videos all start in the best quality, or the best up to one the user picks; a link already among the downloads starts
 * unticked. When some of the links couldn't start, the sheet stays open with just those and why,
 * so that none is lost without a word.
 */
@HiltViewModel
class BatchDownloadViewModel @Inject constructor(
    private val prober: LinkProber,
    private val repository: DownloadRepository,
    private val settingsRepository: SettingsRepository,
    private val torrents: TorrentLinks,
) : ViewModel() {
    private val _state = MutableStateFlow(BatchUiState())
    val state: StateFlow<BatchUiState> = _state.asStateFlow()

    private val effectChannel = Channel<BatchEffect>(Channel.BUFFERED)
    val effects: Flow<BatchEffect> = effectChannel.receiveAsFlow()

    private var opened: Pair<List<String>, BrowserSession?>? = null
    private var session: BrowserSession? = null

    /** Counts the batches: one still being added when its sheet closes must not touch the next one's. */
    private var batch = 0

    /** The checks going on: the first one's, and any asked for again. */
    private val checks = mutableListOf<Job>()

    private fun stopChecks() {
        checks.forEach { it.cancel() }
        checks.clear()
    }

    fun isOpenFor(links: List<String>, browserSession: BrowserSession?): Boolean = opened == (links to browserSession)

    /** Cancels in-flight probes and resets state when the sheet is dismissed. */
    fun close() {
        stopChecks()
        opened = null
        batch++
    }

    /** Starts over for [links]; called each time the sheet opens. */
    suspend fun open(links: List<String>, browserSession: BrowserSession? = null) {
        val key = links to browserSession
        if (key == opened) return
        opened = key
        batch++
        // A batch that was still starting when its sheet closed isn't this one's.
        while (effectChannel.tryReceive().isSuccess) { }
        session = browserSession
        added = null
        stopChecks()
        val settings = settingsRepository.settings.first()
        _state.value = BatchUiState(
            items = links.distinct().map { BatchItem(it) },
            folder = settings.defaultFolder,
            connections = settings.defaultConnections,
            wifiOnly = settings.wifiOnlyByDefault,
            notificationPromptShown = settings.notificationPromptShown,
        )
        checks += viewModelScope.launch {
            val slots = Semaphore(PARALLEL_CHECKS)
            links.distinct().forEach { url ->
                launch {
                    val probe = slots.withPermit { check(url) }
                    val duplicate = isAdded(url, probe)
                    update(url) { it.checkedAs(probe, this).copy(duplicate = duplicate, checked = !duplicate && it.checked) }
                }
            }
        }
    }

    /** Asks again about the links that can't be downloaded: the server or the network may be back. */
    fun recheckFailed() {
        val urls = _state.value.items.filter { it.failed }.map { it.url }
        if (urls.isEmpty()) return
        added = null
        urls.forEach { url -> update(url) { it.copy(probe = ProbeState.Probing) } }
        checks += viewModelScope.launch {
            val slots = Semaphore(PARALLEL_CHECKS)
            urls.forEach { url ->
                launch {
                    val probe = slots.withPermit { check(url) }
                    val duplicate = isAdded(url, probe)
                    // It may have turned out to be a torrent that is here already.
                    update(url) { it.checkedAs(probe, this).copy(duplicate = duplicate, checked = it.checked && !(duplicate && probe is ProbeState.Torrent)) }
                }
            }
        }
    }

    /** The downloads there are, ready to look links up in, and when they were read. */
    private var added: Pair<DuplicateCheck.Added, Long>? = null
    private val addedMutex = Mutex()

    /**
     * Whether it is one of the downloads. A hundred links beside a thousand downloads are looked up in
     * one list made ready off the main thread, and made anew only when it is a little old ([fresh]: now).
     */
    private suspend fun isAdded(url: String, probe: ProbeState, fresh: Boolean = false): Boolean {
        val here = addedMutex.withLock {
            added?.takeIf { !fresh && System.nanoTime() - it.second < ADDED_FOR_NS }?.first
                ?: withContext(Dispatchers.Default) { DuplicateCheck.Added(repository.downloads.first()) }.also { added = it to System.nanoTime() }
        }
        return if (probe is ProbeState.Torrent) here.hasTorrent(probe.infoHash) else here.hasLink(url)
    }

    private fun BatchItem.checkedAs(probe: ProbeState, batch: BatchUiState): BatchItem {
        val name = when (probe) {
            is ProbeState.Ready -> probe.result.fileName
            is ProbeState.Stream -> DownloadNames.withContainer(probe.info.fileName, batch.qualityOf(probe.info))
            is ProbeState.Torrent -> probe.meta?.name ?: MagnetLinks.displayName(probe.magnet) ?: probe.infoHash
            else -> ""
        }
        return copy(probe = probe, fileName = name)
    }

    private suspend fun check(url: String): ProbeState = try {
        val magnetHash = if (MagnetLinks.isMagnet(url)) MagnetLinks.infoHash(url) else null
        if (magnetHash != null) ProbeState.Torrent(url, magnetHash) else when (val outcome = prober.probe(url, session)) {
            is ProbeOutcome.Success -> {
                // One that serves something else after all (a page to sign in on) stays a file.
                val torrent = if (outcome.result.isTorrentFile()) torrents.read(outcome.result.finalUrl, session) else null
                if (torrent != null) ProbeState.Torrent(torrent.magnet, torrent.infoHash, torrent) else ProbeState.Ready(outcome.result)
            }
            ProbeOutcome.InvalidUrl -> ProbeState.InvalidUrl
            ProbeOutcome.Unreachable -> ProbeState.Unreachable
            is ProbeOutcome.HttpError -> ProbeState.HttpError(outcome.code)
            is ProbeOutcome.Stream -> ProbeState.Stream(outcome.info)
            is ProbeOutcome.StreamRefused -> ProbeState.StreamRefused(outcome.reason)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ProbeState.Unreachable
    }

    private fun update(url: String, transform: BatchUiState.(BatchItem) -> BatchItem) {
        _state.update { s -> s.copy(items = s.items.map { if (it.url == url) s.transform(it) else it }.withoutRepeatedTorrents()) }
    }

    /** A magnet link and a `.torrent` file, or two files, can be one torrent: the first of them stays. */
    private fun List<BatchItem>.withoutRepeatedTorrents(): List<BatchItem> {
        val seen = HashSet<String>()
        return filter { item -> (item.probe as? ProbeState.Torrent)?.let { seen.add(it.infoHash.lowercase()) } ?: true }
    }

    fun toggle(url: String) = update(url) { it.copy(checked = !it.checked) }

    fun setFolder(folder: String) = _state.update { it.copy(folder = folder) }

    fun setConnections(connections: Int) = _state.update { it.copy(connections = connections) }

    /** The best picture no higher than [maxHeight] for every video, or the best there is (null). */
    fun setMaxHeight(maxHeight: Int?) = _state.update { s ->
        val chosen = s.copy(maxHeight = maxHeight)
        // Another quality can be another kind of file (WebM instead of MP4).
        chosen.copy(items = s.items.map { if (it.probe is ProbeState.Stream) it.checkedAs(it.probe, chosen) else it })
    }

    fun setWifiOnly(wifiOnly: Boolean) = _state.update { it.copy(wifiOnly = wifiOnly) }

    fun markNotificationPromptShown() {
        _state.update { it.copy(notificationPromptShown = true) }
        viewModelScope.launch { settingsRepository.setNotificationPromptShown() }
    }

    fun submit() {
        val current = _state.value
        if (!current.canStart) return
        _state.update { it.copy(submitting = true) }
        val mine = batch
        val mySession = session
        viewModelScope.launch {
            val started = HashSet<String>()
            val added = HashSet<String>()
            for (item in current.toStart) {
                val ready = (item.probe as? ProbeState.Ready)?.result
                val stream = (item.probe as? ProbeState.Stream)?.info
                val torrent = item.probe as? ProbeState.Torrent
                try {
                    // Added in some other way since it was checked: twice, the two would fight over its files.
                    if (torrent != null && isAdded(item.url, torrent, fresh = true)) {
                        added += item.url
                        continue
                    }
                    repository.enqueue(
                        NewDownloadRequest(
                            // A torrent's link is its magnet link, wherever its file came from.
                            url = torrent?.magnet ?: item.url,
                            fileName = item.fileName,
                            folder = current.folder,
                            connections = if (ready?.resumable == false || torrent != null) 1 else current.connections,
                            wifiOnly = current.wifiOnly,
                            hashCheck = null,
                            probe = ready,
                            session = mySession.takeIf { torrent == null },
                            stream = stream?.let { StreamChoice(it, current.qualityOf(it)) },
                            torrent = torrent?.let { TorrentChoice(infoHash = it.infoHash, meta = it.meta, priorities = null, sequential = false, firstLastFirst = false) },
                        ),
                    )
                    started += item.url
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't add ${item.url}", e)
                }
            }
            // Its sheet was closed meanwhile: the links are added, and what shows now is another batch.
            if (mine != batch) return@launch
            val tried = current.toStart.mapTo(HashSet()) { it.url }
            _state.update { s ->
                val marked = s.items.map {
                    when {
                        it.url in added -> it.copy(duplicate = true, checked = false)
                        it.url in tried && it.url !in started -> it.copy(notAdded = true)
                        else -> it
                    }
                }
                s.copy(
                    submitting = false,
                    started = s.started + started.size,
                    // What the user left unticked was not wanted; the rest is still to be started, or can't be.
                    items = if (started.isEmpty()) marked else marked.filter { it.checked && it.url !in started },
                )
            }
            val now = _state.value
            if (now.started > 0 && now.items.isEmpty()) {
                opened = null
                effectChannel.send(BatchEffect.Started(now.started))
            }
        }
    }

    private companion object {
        const val TAG = "Tailrace"
        const val PARALLEL_CHECKS = 4
        const val ADDED_FOR_NS = 5_000_000_000L
    }
}
