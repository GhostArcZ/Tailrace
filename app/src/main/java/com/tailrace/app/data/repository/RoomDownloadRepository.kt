package com.tailrace.app.data.repository

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.engine.torrent.TorrentMeta
import com.tailrace.app.domain.model.TorrentState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.engine.FileRemoval
import kotlinx.coroutines.CancellationException
import com.tailrace.app.engine.PartFiles
import com.tailrace.app.engine.http.HttpHeaders
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.LinkCheck
import android.content.IntentSender
import android.util.Log
import com.tailrace.app.engine.ConsentRequiredException
import com.tailrace.app.engine.DownloadEngine
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.TimeSource
import com.tailrace.app.engine.changelink.ChangeLinkRules
import com.tailrace.app.engine.changelink.CurrentFile
import com.tailrace.app.engine.hash.HashInput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.newlyCompleted
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomDownloadRepository @Inject constructor(
    db: AppDatabase,
    private val store: DownloadStore,
    private val engine: DownloadEngine,
    private val files: PartFiles,
    private val time: TimeSource,
    private val torrents: com.tailrace.app.engine.torrent.TorrentSession,
    settings: com.tailrace.app.data.settings.SettingsRepository,
    private val cookies: com.tailrace.app.engine.http.SessionCookies,
    private val countries: com.tailrace.app.engine.torrent.PeerCountries,
    private val kept: com.tailrace.app.engine.http.KeptPageData,
    @ApplicationScope scope: CoroutineScope,
) : DownloadRepository {
    private val dao = db.downloadDao()

    private val seedGoal = settings.settings.map { it.seedGoal }.distinctUntilChanged()

    /** Web sources by torrent, for torrents that aren't running (a running one reports its own). */
    private val seedsByTorrent = store.observeWebSeeds().map { all -> all.groupBy { it.downloadId } }

    private val torrentExtras = combine(engine.torrentLive, seedGoal, seedsByTorrent) { live, goal, seeds -> Triple(live, goal, seeds) }

    /**
     * Read and put together once for all who show it, while anyone does. Nothing is kept once nobody
     * does ([SharingStarted.WhileSubscribed] with no replay after): a list from before the app was
     * left would make what finished meanwhile look as if it finished just now ([newlyCompleted]).
     */
    override val downloads: Flow<List<Download>> = flow {
        val rows = UnchangedRows()
        emitAll(
            combine(dao.observeAll(), engine.live, engine.hashProgress, torrentExtras) { list, live, hashing, (torrentLive, goal, seeds) ->
                rows.of(list) { d ->
                    val torrent = d.kind == DownloadKind.TORRENT
                    val meta = if (torrent) torrents.records.storedMeta(d.id) else null
                    val sources = listOf(
                        live[d.id],
                        hashing[d.id],
                        if (torrent) torrentLive[d.id] else null,
                        if (torrent) goal else null,
                        if (torrent) seeds[d.id] else null,
                        meta,
                    )
                    sources to { d.toDomain(live[d.id], hashProgress = hashing[d.id], torrent = torrentOf(d, torrentLive[d.id], goal, seeds[d.id].orEmpty()) { meta }) }
                }
            },
        )
    }.flowOn(Dispatchers.Default).shareIn(scope, SharingStarted.WhileSubscribed(STOP_AFTER_MS, replayExpirationMillis = 0), replay = 1)

    override suspend fun webSourcesAllowed(): Boolean = torrents.mayConnect()

    override val recentSpeeds: Flow<List<Long>> = engine.recentSpeeds

    override fun download(id: Long): Flow<Download?> =
        combine(
            combine(dao.observe(id), dao.observeSegments(id), dao.observeLinks(id)) { d, segments, links -> Triple(d, segments, links) },
            // Its own part of each: another download getting on is nothing new here.
            engine.live.map { it[id] }.distinctUntilChanged(),
            engine.hashProgress.map { it[id] }.distinctUntilChanged(),
            torrentExtras.map { (live, goal, seeds) -> Triple(live[id], goal, seeds[id].orEmpty()) }.distinctUntilChanged(),
        ) { (d, segments, links), live, hashing, (torrentLive, goal, seeds) ->
            d?.toDomain(live, segments, links, hashing, torrentOf(d, torrentLive, goal, seeds))
                ?.copy(recentSpeeds = live?.recentSpeeds.orEmpty())
        }.flowOn(Dispatchers.Default)

    /**
     * A torrent's files, peers and pieces: from its running task, or (stopped) from its saved
     * file list, where a finished one has every wanted file whole.
     */
    private fun torrentOf(
        d: DownloadEntity,
        live: TorrentState?,
        goal: SeedGoal,
        seeds: List<com.tailrace.app.data.db.WebSeedEntity> = emptyList(),
        storedMeta: () -> TorrentMeta? = { torrents.records.storedMeta(d.id) },
    ): TorrentState? {
        if (d.kind != DownloadKind.TORRENT) return null
        val goal = d.torrentSeedGoal?.let { g -> SeedGoal.entries.firstOrNull { it.name == g } } ?: goal
        if (live != null) {
            // Priorities as saved: a change shows as soon as it is written, not a beat later
            // when the running task has taken it up.
            val files = live.files.map { f -> d.priorityOf(f.index).let { p -> if (p == f.priority) f else f.copy(priority = p) } }
            return live.copy(files = files, seedGoal = goal, firstLastFirst = d.torrentFirstLast, sequential = d.torrentSequential)
        }
        val meta = storedMeta()
        val whole = d.status == DownloadStatus.COMPLETED || d.status == DownloadStatus.SEEDING
        // Where its files are (in place, or copied to a picked folder); not while only in app storage.
        val root = d.finalPath?.takeUnless { !it.startsWith("content://") && java.io.File(it).startsWith(files.torrentScratch(d.id)) }
        val files = meta?.files.orEmpty().map { f ->
            val priority = d.priorityOf(f.index)
            f.copy(
                priority = priority,
                downloadedBytes = if (whole && priority != FilePriority.SKIP) f.sizeBytes else 0,
                // Beside the content root (its folder, or its one file), where libtorrent put it.
                location = if (whole && root != null && priority != FilePriority.SKIP) this.files.torrentFileLocation(root, f.path.takeIf { meta?.rootIsFolder == true }) else null,
            )
        }
        val share = d.totalBytes?.takeIf { it > 0 }?.let { d.downloadedBytes.toFloat() / it } ?: 0f
        return TorrentState(
            infoHash = d.torrentInfoHash ?: meta?.infoHash ?: MagnetLinks.infoHash(d.url).orEmpty(),
            hasMetadata = meta != null,
            files = files,
            uploadedBytes = d.uploadedBytes,
            pieceCount = meta?.pieceCount ?: 0,
            piecesDone = ((meta?.pieceCount ?: 0) * share).toInt(),
            pieceSize = meta?.pieceSize ?: 0,
            trackers = meta?.trackers ?: 0,
            sequential = d.torrentSequential,
            firstLastFirst = d.torrentFirstLast,
            magnet = d.url,
            rootFolder = meta?.takeIf { it.rootIsFolder }?.name,
            seedGoal = goal,
            // Not running: nothing to say of them but that the files are all in, once they are.
            webSeeds = seeds.map {
                com.tailrace.app.domain.model.WebSeed(it.id, it.url, it.fileIndex, if (whole) com.tailrace.app.domain.model.WebSeedState.Done else com.tailrace.app.domain.model.WebSeedState.Idle)
            },
        )
    }

    override suspend fun enqueue(request: NewDownloadRequest): Long {
        val stream = request.stream
        val links = listOfNotNull(request.url, stream?.quality?.videoUrl, stream?.quality?.audioUrl, stream?.subtitle?.url)
        withContext(Dispatchers.IO) { links.distinct().forEach(kept::persist) }
        request.stream?.let { return engine.enqueue(streamEntity(request, it)) }
        request.torrent?.let { return engine.enqueue(torrentEntity(request, it), it.meta, it.useExisting) }
        val probe = request.probe
        val entity = DownloadEntity(
            url = request.url,
            fileName = HttpHeaders.sanitizeFileName(request.fileName).ifBlank { FALLBACK_NAME },
            mimeType = probe?.mimeType,
            category = probe?.category?.takeIf { request.fileName == probe.fileName }
                ?: FileCategory.of(probe?.mimeType, request.fileName),
            totalBytes = probe?.totalBytes,
            status = if (request.startAt != null) DownloadStatus.SCHEDULED else DownloadStatus.QUEUED,
            resumable = probe?.resumable ?: false,
            etag = probe?.etag,
            lastModified = probe?.lastModified,
            connections = if (probe?.resumable == false) 1 else request.connections,
            wifiOnly = request.wifiOnly,
            scheduledAt = request.startAt?.toEpochMilli(),
            createdAt = time.nowMs(),
            folder = request.folder,
            hashAlgorithm = request.hashCheck?.algorithm,
            expectedHash = request.hashCheck?.expected?.let(HashInput::normalize)?.ifBlank { null },
            autoVerify = request.hashCheck?.auto ?: true,
            browserSession = request.session != null,
            userAgent = request.session?.userAgent,
            referer = request.session?.referer,
            privateSession = request.session?.privateSession,
        )
        return engine.enqueue(entity)
    }

    override suspend fun addFile(source: java.io.File, fileName: String, mimeType: String?, link: String, page: String?, folder: String): Long {
        val name = HttpHeaders.sanitizeFileName(fileName).ifBlank { FALLBACK_NAME }
        val size = source.length()
        return engine.addFile(
            DownloadEntity(
                url = link,
                fileName = name,
                mimeType = mimeType,
                category = FileCategory.of(mimeType, name),
                totalBytes = size,
                downloadedBytes = size,
                status = DownloadStatus.PAUSED,
                connections = 1,
                createdAt = time.nowMs(),
                folder = folder,
                autoVerify = false,
                referer = page,
            ),
            source,
        )
    }

    /** A torrent: its magnet link, name, size of the files ticked, and how to fetch them. */
    private fun torrentEntity(request: NewDownloadRequest, choice: TorrentChoice): DownloadEntity {
        val meta = choice.meta
        val wanted = meta?.files?.filter { f -> choice.priorities?.getOrNull(f.index) != '0' }
        val main = wanted?.maxByOrNull { it.sizeBytes }
        return DownloadEntity(
            url = MagnetLinks.shortened(request.url),
            fileName = request.fileName.take(MAX_NAME).ifBlank { FALLBACK_NAME },
            category = main?.let { FileCategory.of(null, it.name) } ?: FileCategory.OTHER,
            totalBytes = wanted?.sumOf { it.sizeBytes },
            status = if (request.startAt != null) DownloadStatus.SCHEDULED else DownloadStatus.QUEUED,
            resumable = true,
            connections = 1,
            wifiOnly = request.wifiOnly,
            scheduledAt = request.startAt?.toEpochMilli(),
            createdAt = time.nowMs(),
            folder = request.folder,
            autoVerify = false,
            kind = DownloadKind.TORRENT,
            torrentInfoHash = choice.infoHash.ifBlank { null },
            torrentFilePriorities = choice.priorities,
            torrentSequential = choice.sequential,
            torrentFirstLast = choice.firstLastFirst,
        )
    }

    /** A streaming video: the link as entered, the playlists of the chosen quality, and a size only if the playlist implies one. */
    private fun streamEntity(request: NewDownloadRequest, choice: StreamChoice): DownloadEntity {
        val (info, quality) = choice
        val webm = quality.container == StreamCodecs.Container.WEBM
        val typed = HttpHeaders.sanitizeFileName(request.fileName).ifBlank { info.fileName }
        // A VP9/Opus quality is saved as a WebM: its name says so from the start.
        val name = if (webm) typed.substringBeforeLast('.', typed) + ".webm" else typed
        val mime = (if (info.audioOnly) "audio/" else "video/") + if (webm) "webm" else "mp4"
        return DownloadEntity(
            url = request.url,
            fileName = name,
            mimeType = mime,
            category = FileCategory.of(mime, name),
            totalBytes = quality.estimatedBytes(info.durationSec).takeIf { it > 0 },
            status = if (request.startAt != null) DownloadStatus.SCHEDULED else DownloadStatus.QUEUED,
            resumable = true,
            // What the stream will really use, so that Details says so.
            connections = request.connections.coerceIn(1, AppSettings.MAX_STREAM_CONNECTIONS),
            wifiOnly = request.wifiOnly,
            scheduledAt = request.startAt?.toEpochMilli(),
            createdAt = time.nowMs(),
            folder = request.folder,
            browserSession = request.session != null,
            userAgent = request.session?.userAgent,
            referer = request.session?.referer,
            privateSession = request.session?.privateSession,
            kind = DownloadKind.STREAM,
            streamVideoUrl = quality.videoUrl,
            streamAudioUrl = quality.audioUrl,
            subtitleUrl = choice.subtitle?.url,
            subtitleLanguage = choice.subtitle?.let { it.language ?: it.label },
        )
    }

    override suspend fun pause(id: Long) = engine.pause(id)

    override suspend fun resume(id: Long) = engine.resume(id)

    override suspend fun retry(id: Long) = engine.retry(id)

    override suspend fun pauseAll(ids: Collection<Long>?) = engine.pauseAll(ids)

    override suspend fun resumeAll(ids: Collection<Long>?) = if (ids == null) engine.resumeAll() else engine.resumeAll(ids)

    /**
     * Stops an unfinished download and removes it with its data. Never asks the user (there is no
     * finished file to ask about), and never fails the caller: whatever stays behind is only a
     * part file.
     */
    override suspend fun cancel(id: Long) {
        try {
            engine.cancel(id, askUser = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't cancel download $id", e)
        }
    }

    override suspend fun delete(id: Long, askUser: Boolean, deleteFile: Boolean): DeleteResult = try {
        DeleteResult.Done(fileLeftOnDevice = engine.cancel(id, askUser, deleteFile) == FileRemoval.LEFT_ON_DEVICE)
    } catch (e: ConsentRequiredException) {
        DeleteResult.NeedsConsent(e.request as IntentSender)
    }

    override suspend fun deleteAll(ids: List<Long>, askUser: Boolean, deleteFile: Boolean): BatchDeleteResult {
        var deleted = 0
        var left = 0
        val needConsent = mutableListOf<Long>()
        var firstRequest: IntentSender? = null
        for (id in ids) {
            try {
                if (engine.cancel(id, askUser, deleteFile) == FileRemoval.LEFT_ON_DEVICE) left++
                deleted++
            } catch (e: ConsentRequiredException) {
                needConsent += id
                if (firstRequest == null) firstRequest = e.request as IntentSender
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not deleted; counted as such in the result.
                Log.w(TAG, "Couldn't delete download $id", e)
            }
        }
        if (needConsent.isEmpty()) return BatchDeleteResult(deleted, left)
        // One dialog for all of them where the platform allows it (Android 11+).
        val items = needConsent.mapNotNull { id -> store.get(id)?.let { d -> d.finalPath?.let { it to d.fileName } } }
        val request = (files.deleteRequest(items) as? IntentSender) ?: firstRequest
        return BatchDeleteResult(deleted, left, needConsent, request)
    }

    override suspend fun updateHashCheck(id: Long, hashCheck: HashCheck) {
        val expected = hashCheck.expected?.let(HashInput::normalize)?.ifBlank { null }
        engine.updateHash(id, hashCheck.algorithm, expected, hashCheck.auto)
    }

    override suspend fun verify(id: Long) = engine.verify(id)

    override suspend fun keepAnyway(id: Long) = engine.keepAnyway(id)

    override suspend fun redownload(id: Long) = engine.restart(id)

    override suspend fun computeHash(id: Long, algorithm: HashAlgorithm, onProgress: (Float) -> Unit): String? =
        engine.hashOf(id, algorithm, onProgress)

    override suspend fun checkNewLink(id: Long, probe: ProbeResult): List<LinkCheck> {
        val d = store.get(id) ?: return emptyList()
        return ChangeLinkRules.evaluate(CurrentFile(d.totalBytes, d.etag, d.lastModified), probe).checks
    }

    override suspend fun reorderQueue(ids: List<Long>) = engine.reorderQueue(ids)

    override suspend fun startNext(id: Long) = engine.startNext(id)

    override suspend fun setSpeedLimit(id: Long, bytesPerSecond: Long) = engine.setSpeedLimit(id, bytesPerSecond)

    override suspend fun changeLink(id: Long, url: String, probe: ProbeResult?, restart: Boolean) {
        withContext(Dispatchers.IO) { kept.persist(url) }
        engine.changeLink(id, url, probe, restart, privateSession = ::openOnly)
    }

    override fun newLinkSession(download: Download): BrowserSession? =
        download.browserSession?.let { it.copy(privateSession = it.privateSession?.let(::openOnly)) }

    private fun openOnly(privateSession: String): String? = privateSession.takeIf(cookies::isOpen)

    override suspend fun stopSharing(id: Long) = engine.stopSharing(id)

    override suspend fun startSharing(id: Long) = engine.startSharing(id)

    override suspend fun torrentFileToOpen(id: Long, index: Int): String? = engine.torrentControls.fileToOpen(id, index)

    override fun torrentLive(id: Long) = engine.torrentControls.live(id).map { it?.let(countries::addTo) }.flowOn(Dispatchers.IO)

    override suspend fun addTrackers(id: Long, urls: List<String>) = engine.torrentControls.addTrackers(id, urls)

    override suspend fun removeTracker(id: Long, url: String, replacement: String?) = engine.torrentControls.removeTracker(id, url, replacement)

    override suspend fun reannounce(id: Long) = engine.torrentControls.reannounce(id)

    override suspend fun addPeer(id: Long, address: String): Boolean = engine.torrentControls.addPeer(id, address)

    override suspend fun setTorrentUploadLimit(id: Long, bytesPerSecond: Long) = engine.torrentControls.setUploadLimit(id, bytesPerSecond)

    override suspend fun moveTorrent(id: Long, folder: String): Boolean = engine.moveTorrent(id, folder)

    override suspend fun saveTorrentFile(id: Long, uri: String): Boolean = engine.torrentControls.saveTorrentFile(id, uri)

    override suspend fun setTorrentSeedGoal(id: Long, goal: SeedGoal?) = engine.torrentControls.setSeedGoal(id, goal)

    override suspend fun setTorrentFiles(id: Long, priorities: Map<Int, com.tailrace.app.domain.model.FilePriority>) =
        engine.setTorrentFiles(id, priorities)

    override suspend fun setSequential(id: Long, sequential: Boolean) = engine.torrentControls.setSequential(id, sequential)

    override suspend fun setFirstLastFirst(id: Long, on: Boolean) = engine.torrentControls.setFirstLastFirst(id, on)

    override suspend fun recheck(id: Long) = engine.recheck(id)

    override suspend fun addWebSeed(id: Long, url: String, fileIndex: Int) = engine.torrentControls.addWebSeed(id, url, fileIndex)

    override suspend fun addWebSeeds(id: Long, seeds: List<Pair<String, Int>>) = engine.torrentControls.addWebSeeds(id, seeds)

    override suspend fun removeWebSeed(id: Long, seedId: Long) = engine.torrentControls.removeWebSeed(id, seedId)

    override suspend fun retryWebSeed(id: Long, seedId: Long) = engine.torrentControls.retryWebSeed(id, seedId)

    private companion object {
        const val TAG = "Tailrace"
        const val STOP_AFTER_MS = 5_000L
        const val FALLBACK_NAME = "download"

        /** A magnet link may name its torrent anything; file systems hold no longer names. */
        const val MAX_NAME = 255
    }
}
