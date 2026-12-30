package com.tailrace.app.ui.newdownload

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.network.PagePictures
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.KnownSource
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.NewDownloadRequest
import com.tailrace.app.data.repository.PickedVideos
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.StreamChoice
import com.tailrace.app.data.repository.isWebPage
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.DuplicateCheck
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.engine.hash.HashInput
import com.tailrace.app.engine.http.ChecksumLookup
import com.tailrace.app.engine.http.HttpHeaders
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQualities
import com.tailrace.app.engine.stream.StreamQuality
import com.tailrace.app.engine.stream.SubtitleTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class NewDownloadViewModel @Inject constructor(
    private val prober: LinkProber,
    private val repository: DownloadRepository,
    private val settingsRepository: SettingsRepository,
    private val checksums: ChecksumLookup,
    private val torrentFiles: com.tailrace.app.engine.torrent.TorrentFileFetcher,
    private val picked: PickedVideos,
    private val pictures: PagePictures,
) : ViewModel() {
    private val _state = MutableStateFlow(NewDownloadUiState())
    val state: StateFlow<NewDownloadUiState> = _state.asStateFlow()

    private val effectChannel = Channel<NewDownloadEffect>(Channel.BUFFERED)
    val effects: Flow<NewDownloadEffect> = effectChannel.receiveAsFlow()

    private var probeJob: Job? = null

    /** The sheet opening (and prefilled link) the form was last reset for. */
    private var opened: Triple<String, String?, BrowserSession?>? = null

    fun isOpenFor(opening: String, prefillLink: String?, browserSession: BrowserSession?): Boolean =
        opened == Triple(opening, prefillLink, browserSession)

    /** Cancels in-flight probes and clears buffered effects when the sheet truly closes. */
    fun close() {
        probeJob?.cancel()
        probeJob = null
        pictureJob?.cancel()
        existingJob?.cancel()
        opened = null
        sources = emptyList()
        relook = null
        picked.forget()
        while (effectChannel.tryReceive().isSuccess) { /* drain stale effects */ }
    }

    /** Set when the link came from the Browser tab, and only for that link: editing it drops the session. */
    private var session: BrowserSession? = null
    private var sessionLink: String? = null

    /** Where the video picked in the Browser can be had from, with what is known of each now; empty for a link. */
    private var sources: List<KnownSource> = emptyList()
    private var pictureJob: Job? = null
    private var existingJob: Job? = null

    /** Asks the page for the video again; by itself only once, until the user tries again. */
    private var relook: (suspend (KnownSource) -> KnownSource?)? = null
    private var relooked = false

    /** The one of [sources] the page's player is on. */
    private var playingUrl: String? = null

    /** The quality a video of a page starts on (Settings → Browser). */
    private var startOn = VideoQuality.PLAYING

    /** The user named the file: checking the video again doesn't name it anew. */
    private var renamed = false

    /** The quality and subtitles picked, as they were read: found again when the stream is read once more. */
    private var chosenQuality: StreamQuality? = null
    private var chosenSubtitle: SubtitleTrack? = null

    /** The connections asked for, which a server without resume can't give. */
    private var wantedConnections = 1

    /** Nothing chosen in the form yet. */
    private fun startOver() {
        renamed = false
        chosenQuality = null
        chosenSubtitle = null
    }

    /** The link to start by itself once it is checked; anything changed in the form meanwhile leaves that to the button. */
    private var startLink: String? = null

    /**
     * Starts a fresh form from the current defaults. The sheet calls this every time it opens:
     * this ViewModel outlives the sheet, and an old link or a finished submit must not linger.
     */
    suspend fun open(opening: String, prefillLink: String?, browserSession: BrowserSession? = null, startWhenReady: Boolean = false) {
        val key = Triple(opening, prefillLink, browserSession)
        if (key == opened) return
        opened = key
        probeJob?.cancel()
        pictureJob?.cancel()
        existingJob?.cancel()
        while (effectChannel.tryReceive().isSuccess) { /* drain stale effects from a prior open */ }
        // Returns once the form is set up (the link in, and checking), so the sheet can start
        // sliding in with its final content instead of changing under its own animation.
        val settings = settingsRepository.settings.first()
        _state.value = NewDownloadUiState(
            folder = settings.defaultFolder,
            connections = settings.defaultConnections,
            wifiOnly = settings.wifiOnlyByDefault,
            autoVerify = settings.autoVerifyByDefault,
            notificationPromptShown = settings.notificationPromptShown,
        )
        session = browserSession
        sessionLink = prefillLink
        startLink = prefillLink?.takeIf { startWhenReady }
        startOver()
        wantedConnections = settings.defaultConnections
        startOn = settings.videoQuality
        sources = emptyList()
        relook = null
        playingUrl = null
        val card = browserSession?.video
        if (prefillLink != null && card != null) openVideo(prefillLink, browserSession, card) else prefillLink?.let(::prefill)
    }

    /**
     * A video picked in the Browser: shown at once with what the Browser found out when it checked
     * it, and checked again behind that (a signed link may have run out since).
     */
    private fun openVideo(from: String, asked: BrowserSession, card: BrowserSession.VideoCard) {
        val pick = picked.of(from)
        relook = pick?.relook
        relooked = false
        sources = pick?.sources ?: listOf(KnownSource(from, asked, outcome = null))
        val options = VideoOptions.of(sources)
        // The one the page plays (or what stands for it in the list), or the one the settings ask for.
        val played = qualitiesOf(sources.firstOrNull { it.url == from })
        val wanted = when {
            startOn != VideoQuality.PLAYING -> VideoOptions.upTo(options, startOn.maxHeight)
            played != null -> VideoOptions.standingFor(options, from, played, playingIn(played, asked) ?: 0)
            else -> null
        }
        val start = sources.firstOrNull { it.url == (wanted?.url ?: from) }
        if (wanted != null && (startOn != VideoQuality.PLAYING || wanted.url != from)) chosenQuality = qualitiesOf(start)?.getOrNull(wanted.index)
        val link = start?.url ?: from
        val session = start?.session ?: asked
        this.session = session
        sessionLink = link
        val known = start?.outcome
        _state.update { it.copy(link = link, video = card, others = pick?.others ?: 0, options = options) }
        playingUrl = pick?.playing
        _state.update { it.showing(known?.let(::stateOf) ?: ProbeState.Probing) }
        checkVideo(link)
        existingJob?.cancel()
        existingJob = viewModelScope.launch {
            val existing = DuplicateCheck.findVideo(repository.downloads.first(), link, session.referer, _state.value.fileName, only = pick != null && pick.others == 0)
            _state.update { it.copy(existing = existing) }
        }
        card.picture?.let { url -> pictureJob = viewModelScope.launch { pictures.load(url, session)?.let { picture -> _state.update { it.copy(picture = picture) } } } }
    }

    /** Asks the server about the video at [link], one of [sources], and shows the answer, keeping what the user picked. */
    private fun checkVideo(link: String) {
        probeJob?.cancel()
        val source = sources.firstOrNull { it.url == link } ?: return
        probeJob = viewModelScope.launch {
            var now = source.copy(outcome = prober.probe(link, source.session))
            if (hasRunOut(now.outcome)) {
                // A link signed for a while: the page may have a new one. Asked by itself, once, before saying so.
                val first = !relooked
                relooked = true
                if (first) relook?.invoke(source)?.let { now = it }
            }
            sources = sources.map { if (it.url == link) now else it }
            if (playingUrl == link) playingUrl = now.url
            if (_state.value.link != link) return@launch
            session = now.session
            sessionLink = now.url
            _state.update { it.copy(link = now.url, options = VideoOptions.of(sources)).showing(now.outcome?.let(::stateOf) ?: ProbeState.Unreachable) }
        }
    }

    private fun stateOf(outcome: ProbeOutcome): ProbeState = when (outcome) {
        // A page in place of the video: a link that has run out often leads to one.
        is ProbeOutcome.Success -> if (sources.isNotEmpty() && outcome.result.isWebPage()) ProbeState.HttpError(HTTP_NOT_FOUND) else ProbeState.Ready(outcome.result)
        ProbeOutcome.InvalidUrl -> ProbeState.InvalidUrl
        ProbeOutcome.Unreachable -> ProbeState.Unreachable
        is ProbeOutcome.HttpError -> ProbeState.HttpError(outcome.code)
        is ProbeOutcome.Stream -> ProbeState.Stream(outcome.info)
        is ProbeOutcome.StreamRefused -> ProbeState.StreamRefused(outcome.reason)
    }

    /**
     * The form with what checking its link said. What the user already chose stays (a name, a
     * quality, subtitles), found again in the new answer by what it is rather than by its place.
     */
    private fun NewDownloadUiState.showing(probe: ProbeState): NewDownloadUiState {
        val stream = (probe as? ProbeState.Stream)?.info
        val quality = stream?.let { info ->
            chosenQuality?.let { VideoOptions.same(it, info.qualities) }
                // A video picked from a page starts on the quality the page's player was on, or the one set.
                ?: if (video == null || startOn == VideoQuality.PLAYING) playingQuality(info) else info.qualities.indexOf(StreamQualities.upTo(info.qualities, startOn.maxHeight))
        } ?: 0
        val subtitle = chosenSubtitle?.let { old -> stream?.subtitles?.indexOfFirst { it.label == old.label && it.language == old.language } } ?: -1
        val name = when {
            renamed && fileName.isNotBlank() -> fileName
            probe is ProbeState.Ready -> DownloadNames.forFile(probe.result, session?.videoTitle)
            stream != null -> DownloadNames.forStream(stream, session?.videoTitle ?: session?.pageTitle)
            else -> fileName
        }
        val qualities = if (video == null) stream?.let { VideoOptions.of(listOf(KnownSource(link, session ?: NoSession, ProbeOutcome.Stream(it)))) }.orEmpty() else options
        return copy(
            probe = probe,
            fileName = stream?.qualities?.getOrNull(quality)?.let { DownloadNames.withContainer(name, it) } ?: name,
            connections = if (probe is ProbeState.Ready && !probe.result.resumable) 1 else wantedConnections,
            qualityIndex = quality,
            subtitleIndex = subtitle,
            options = qualities,
            playing = playingOf(qualities),
        )
    }

    private fun qualitiesOf(source: KnownSource?): List<StreamQuality>? = (source?.outcome as? ProbeOutcome.Stream)?.info?.qualities

    /** The one of [options] the page's player is on, whichever is picked. */
    private fun playingOf(options: List<VideoOption>): VideoOption? {
        val source = sources.firstOrNull { it.url == playingUrl } ?: return null
        val qualities = qualitiesOf(source) ?: return options.firstOrNull { it.url == source.url }
        return playingIn(qualities, source.session)?.let { VideoOptions.standingFor(options, source.url, qualities, it) }
    }

    fun onEvent(event: NewDownloadEvent) {
        startLink = null
        when (event) {
            is NewDownloadEvent.LinkChanged -> setLink(event.link, debounce = true)
            NewDownloadEvent.ClearLink -> setLink("", debounce = false)
            is NewDownloadEvent.Rename -> {
                renamed = true
                _state.update { current ->
                    // No path separators or characters file systems reject; an empty result keeps the old name.
                    current.copy(fileName = HttpHeaders.sanitizeFileName(event.fileName).ifBlank { current.fileName })
                }
            }
            is NewDownloadEvent.QualityChanged -> _state.value.options.getOrNull(event.index)?.let(::choose)
            NewDownloadEvent.Retry -> if (sources.isNotEmpty()) {
                relooked = false
                _state.update { it.copy(probe = ProbeState.Probing) }
                checkVideo(_state.value.link)
            } else {
                setLink(_state.value.link, debounce = false)
            }
            is NewDownloadEvent.SubtitleChanged -> {
                chosenSubtitle = (_state.value.probe as? ProbeState.Stream)?.info?.subtitles?.getOrNull(event.index)
                _state.update { it.copy(subtitleIndex = event.index) }
            }
            is NewDownloadEvent.FolderChanged -> _state.update { it.copy(folder = event.folder) }
            is NewDownloadEvent.ConnectionsChanged -> {
                wantedConnections = event.connections
                _state.update { it.copy(connections = event.connections) }
            }
            NewDownloadEvent.ToggleVerify -> _state.update { it.copy(verifyExpanded = !it.verifyExpanded) }
            is NewDownloadEvent.AlgorithmChanged -> _state.update { it.copy(hashAlgorithm = event.algorithm) }
            is NewDownloadEvent.HashChanged -> _state.update { current ->
                if (event.pasted) {
                    val normalized = HashInput.normalize(event.hash)
                    current.copy(
                        expectedHash = normalized,
                        hashAlgorithm = HashInput.detect(normalized, current.hashAlgorithm) ?: current.hashAlgorithm,
                    )
                } else {
                    current.copy(expectedHash = event.hash)
                }
            }
            is NewDownloadEvent.WifiOnlyChanged -> _state.update { it.copy(wifiOnly = event.wifiOnly) }
            NewDownloadEvent.DownloadNow -> submit(startAt = null)
            is NewDownloadEvent.Schedule -> submit(startAt = event.startAt)
            NewDownloadEvent.DuplicateDismiss -> _state.update { it.copy(duplicate = null) }
            NewDownloadEvent.DuplicateKeepBoth -> {
                val prompt = _state.value.duplicate ?: return
                _state.update { it.copy(duplicate = null) }
                submit(prompt.startAt, checkDuplicates = false)
            }
            NewDownloadEvent.DuplicateShow -> {
                val prompt = _state.value.duplicate ?: return
                _state.update { it.copy(duplicate = null) }
                viewModelScope.launch { effectChannel.send(NewDownloadEffect.ShowExisting(prompt.duplicate.download.id)) }
            }
            NewDownloadEvent.OpenExisting -> {
                val existing = _state.value.existing ?: return
                viewModelScope.launch { effectChannel.send(if (existing.status == DownloadStatus.COMPLETED) NewDownloadEffect.OpenFile(existing) else NewDownloadEffect.ShowExisting(existing.id)) }
            }
            NewDownloadEvent.DuplicateReplace -> {
                val prompt = _state.value.duplicate?.takeIf { it.canReplace } ?: return
                _state.update { it.copy(duplicate = null, submitting = true) }
                val mine = opened
                viewModelScope.launch {
                    val replaced = try {
                        repository.redownload(prompt.duplicate.download.id)
                        prompt.duplicate.download.id
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The sheet stays, as when adding fails: the user can try again.
                        Log.w(TAG, "Couldn't start the download over", e)
                        null
                    }
                    submitted(mine, replaced)
                }
            }
            NewDownloadEvent.UseFoundChecksum -> _state.update { current ->
                val found = current.foundChecksum ?: return@update current
                current.copy(verifyExpanded = true, hashAlgorithm = found.algorithm, expectedHash = found.hex)
            }
            NewDownloadEvent.NotificationPromptShown -> {
                _state.update { it.copy(notificationPromptShown = true) }
                viewModelScope.launch { settingsRepository.setNotificationPromptShown() }
            }
        }
    }

    private fun playingQuality(info: StreamInfo): Int? = playingIn(info.qualities, session)

    private fun playingIn(qualities: List<StreamQuality>, session: BrowserSession?): Int? = StreamQualities.playing(qualities, session?.playingPlaylist, session?.playingHeight)

    /** [option] of the video is picked: another quality of the same stream, or another file. */
    private fun choose(option: VideoOption) {
        val source = sources.firstOrNull { it.url == option.url }
        val info = (source?.outcome as? ProbeOutcome.Stream)?.info ?: (_state.value.probe as? ProbeState.Stream)?.info
        chosenQuality = info?.qualities?.getOrNull(option.index)
        if (source == null || option.url == _state.value.link) {
            _state.update { current ->
                // A VP9 quality is saved as a WebM, an H.264 one as an MP4: the name follows.
                val quality = chosenQuality.takeIf { current.isStream }
                current.copy(qualityIndex = option.index, fileName = quality?.let { DownloadNames.withContainer(current.fileName, it) } ?: current.fileName)
            }
            return
        }
        session = source.session
        sessionLink = source.url
        _state.update { it.copy(link = source.url, probe = ProbeState.Idle, qualityIndex = 0, subtitleIndex = -1) }
        _state.update { current -> current.showing(source.outcome?.let(::stateOf) ?: ProbeState.Probing) }
        checkVideo(source.url)
    }

    /**
     * What the paste chip read. The clipboard only says that it holds text, so it may turn out to
     * hold no link: the field then says so instead of filling with a paragraph.
     */
    fun paste(text: String) {
        val links = Links.allLinksIn(text)
        when {
            links.size == 1 -> prefill(links.single())
            links.isNotEmpty() || text.none { it.isWhitespace() } -> prefill(text)
            else -> _state.update { it.copy(pastedNoLink = true) }
        }
    }

    /** Prefills the link (share target, browser, clipboard chip) and probes it right away. */
    fun prefill(link: String) {
        if (link != _state.value.link) setLink(link, debounce = false)
    }

    private fun setLink(link: String, debounce: Boolean) {
        // A torrent has its own sheet: files to pick instead of a file to probe.
        val several = Links.allLinksIn(link)
        com.tailrace.app.domain.model.MagnetLinks.find(link)?.takeIf { several.size <= 1 }?.let { magnet ->
            viewModelScope.launch { effectChannel.send(NewDownloadEffect.Torrent(magnet)) }
            return
        }
        if (several.size > 1) {
            // Not one link: the field keeps what it had, and the links go to the sheet for several.
            val from = session.takeIf { link == sessionLink }
            viewModelScope.launch { effectChannel.send(NewDownloadEffect.SeveralLinks(several, from)) }
            return
        }
        if (link != sessionLink) session = null
        startOver()
        _state.update { current ->
            // The checksum found beside the last file is that file's: another one would never match it.
            val found = current.foundChecksum
            val it = if (link != current.link && found != null && HashInput.normalize(current.expectedHash) == HashInput.normalize(found.hex)) {
                current.copy(expectedHash = "", verifyExpanded = false, hashAlgorithm = HashAlgorithm.Default)
            } else {
                current
            }
            it.copy(link = link, probe = ProbeState.Idle, fileName = "", qualityIndex = 0, foundChecksum = null, subtitleIndex = -1, pastedNoLink = false, options = emptyList(), playing = null, existing = null)
        }
        probeJob?.cancel()
        if (link.isBlank()) return
        probeJob = viewModelScope.launch {
            if (debounce) delay(PROBE_DEBOUNCE_MS)
            if (Links.normalize(link) == null) {
                _state.update { it.copy(probe = ProbeState.InvalidUrl) }
                return@launch
            }
            _state.update { it.copy(probe = ProbeState.Probing) }
            val probe = stateOf(prober.probe(link, session))
            // A link to a .torrent file is a torrent: its own sheet, as for a magnet link.
            (probe as? ProbeState.Ready)?.result?.takeIf { it.isTorrentFile() }?.let { result ->
                val local = torrentFiles.fetch(result.finalUrl, session)
                if (local != null) {
                    _state.update { it.copy(probe = ProbeState.Idle) }
                    effectChannel.send(NewDownloadEffect.Torrent(local))
                    return@launch
                }
            }
            _state.update { it.showing(probe) }
            // A page isn't what was asked for, and a video's quality is to be picked: both stay to be looked at.
            if (startLink == link && _state.value.canStart && (probe as? ProbeState.Ready)?.result?.isWebPage() == false) {
                startLink = null
                effectChannel.send(NewDownloadEffect.StartNow)
            }
            // A file (not a stream, nor a page) may have its checksum published beside it: offered, never applied by itself.
            (probe as? ProbeState.Ready)?.result?.takeIf { !it.isWebPage() }?.let { result ->
                val found = checksums.find(result.finalUrl, result.publishedName, session)
                    ?: if (link == result.finalUrl) null else checksums.find(link, result.publishedName, session)
                if (found != null) _state.update { if (it.link == link) it.copy(foundChecksum = found) else it }
            }
        }
    }

    private fun submit(startAt: Instant?, checkDuplicates: Boolean = true) {
        val current = _state.value
        val ready = (current.probe as? ProbeState.Ready)?.result
        val stream = (current.probe as? ProbeState.Stream)?.info
        if (ready == null && stream == null) return
        if (!current.canStart) return
        _state.update { it.copy(submitting = true) }
        val mine = opened
        viewModelScope.launch {
            val hash = current.expectedHash.trim().takeIf { !current.isStream && current.verifyExpanded && it.isNotEmpty() }
            // The link as entered, not where it redirected to (see DownloadTask).
            val url = Links.normalize(current.link) ?: ready?.finalUrl ?: stream!!.manifestUrl
            // Told above the qualities already: Download now is the answer.
            if (checkDuplicates && current.existing == null) {
                val duplicate = DuplicateCheck.find(repository.downloads.first(), url, current.fileName)
                if (duplicate != null) {
                    if (opened == mine) _state.update { it.copy(submitting = false, duplicate = DuplicatePrompt(duplicate, startAt)) }
                    return@launch
                }
            }
            val id = try {
                repository.enqueue(
                    NewDownloadRequest(
                        url = url,
                        fileName = current.fileName,
                        folder = current.folder,
                        connections = current.connections,
                        wifiOnly = current.wifiOnly,
                        hashCheck = hash?.let { HashCheck(current.hashAlgorithm, it, current.autoVerify) },
                        startAt = startAt,
                        probe = ready,
                        session = session,
                        stream = stream?.let {
                            StreamChoice(it, it.qualities[current.qualityIndex.coerceIn(0, it.qualities.lastIndex)], it.subtitles.getOrNull(current.subtitleIndex))
                        },
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Couldn't be saved (the database refused it): the sheet stays, the user can try again.
                Log.w(TAG, "Couldn't add the download", e)
                null
            }
            submitted(mine, id)
        }
    }

    /**
     * The download [id] was added for the form opened as [asked]; null: it couldn't be, and the
     * buttons come back. Once added they stay off: the sheet is about to close, and a second tap
     * would add the download again. A form opened since then isn't told of it.
     */
    private suspend fun submitted(asked: Triple<String, String?, BrowserSession?>?, id: Long?) {
        if (opened != asked) return
        if (id == null) _state.update { it.copy(submitting = false) } else effectChannel.send(NewDownloadEffect.Started(id))
    }

    private companion object {
        const val TAG = "Tailrace"
        const val PROBE_DEBOUNCE_MS = 500L
        val NoSession = BrowserSession(userAgent = null, referer = null)
    }
}
