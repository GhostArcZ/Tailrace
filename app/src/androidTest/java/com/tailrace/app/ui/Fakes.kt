package com.tailrace.app.ui

import com.tailrace.app.data.repository.BookmarksRepository
import kotlinx.coroutines.flow.flowOf
import com.tailrace.app.domain.model.StoredFile
import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.data.repository.BrowserHistoryRepository
import com.tailrace.app.data.repository.FilesRepository
import com.tailrace.app.data.repository.historyKey
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.data.repository.BatchDeleteResult
import com.tailrace.app.data.repository.DeleteResult
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.data.repository.NewDownloadRequest
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.di.RepositoryModule
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.LinkCheck
import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** In-memory downloads: commands change the status right away, the way the engine reports them. */
@Singleton
class FakeDownloadRepository @Inject constructor() : DownloadRepository {
    private val state = MutableStateFlow<List<Download>>(emptyList())
    private var nextId = 1L

    override val downloads: StateFlow<List<Download>> = state

    fun add(download: Download) = state.update { it + download }

    /** What [addFile] was given: name and content. */
    val savedFiles = mutableListOf<Pair<String, ByteArray>>()

    override suspend fun addFile(source: java.io.File, fileName: String, mimeType: String?, link: String, page: String?, folder: String): Long {
        savedFiles += fileName to source.readBytes()
        return nextId++
    }

    /** Changes a download in place (design captures walk one through its states). */
    fun replace(id: Long, transform: (Download) -> Download) = change(id, transform)

    /** Torrents' trackers and peers for the details tabs: the sample's, while it isn't finished. */
    override fun torrentLive(id: Long): kotlinx.coroutines.flow.Flow<com.tailrace.app.domain.model.TorrentLive?> =
        state.map { list ->
            list.find { it.id == id }?.takeIf { it.torrent != null }?.let { d ->
                val sample = com.tailrace.app.data.sample.SampleTorrents.live()
                if (d.status == DownloadStatus.COMPLETED) sample.copy(peers = emptyList(), running = false, savePath = null) else sample
            }
        }

    fun status(id: Long): DownloadStatus? = state.value.find { it.id == id }?.status

    private fun change(id: Long, transform: (Download) -> Download) =
        state.update { list -> list.map { if (it.id == id) transform(it) else it } }

    override fun download(id: Long): Flow<Download?> = state.map { list -> list.find { it.id == id } }

    override suspend fun enqueue(request: NewDownloadRequest): Long {
        val id = nextId++
        add(
            Download(
                id = id,
                url = request.url,
                fileName = request.fileName,
                category = request.probe?.category ?: FileCategory.OTHER,
                status = DownloadStatus.DOWNLOADING,
                totalBytes = request.probe?.totalBytes,
                downloadedBytes = 0,
                connections = request.connections,
                resumable = request.probe?.resumable ?: false,
                createdAt = Instant.now(),
                startedAt = Instant.now(),
                folder = request.folder,
                hashCheck = request.hashCheck,
            ),
        )
        return id
    }

    override suspend fun pause(id: Long) = change(id) { it.copy(status = DownloadStatus.PAUSED, bytesPerSecond = 0) }

    override suspend fun resume(id: Long) = change(id) { it.copy(status = DownloadStatus.DOWNLOADING) }

    override suspend fun retry(id: Long) = resume(id)

    override suspend fun cancel(id: Long) {
        remove(id)
    }

    override suspend fun delete(id: Long, askUser: Boolean, deleteFile: Boolean): DeleteResult {
        remove(id)
        return DeleteResult.Done()
    }

    /** What the last delete was asked to do with the files (null: no delete yet). */
    var lastDeleteKeptFiles: Boolean? = null
        private set

    override suspend fun deleteAll(ids: List<Long>, askUser: Boolean, deleteFile: Boolean): BatchDeleteResult {
        lastDeleteKeptFiles = !deleteFile
        ids.forEach { remove(it) }
        return BatchDeleteResult(deleted = ids.size)
    }

    private fun remove(id: Long) = state.update { list -> list.filterNot { it.id == id } }

    override suspend fun updateHashCheck(id: Long, hashCheck: HashCheck) = change(id) { it.copy(hashCheck = hashCheck) }

    override suspend fun verify(id: Long) = Unit

    override suspend fun keepAnyway(id: Long) = Unit

    override suspend fun redownload(id: Long) = Unit

    override suspend fun computeHash(id: Long, algorithm: HashAlgorithm, onProgress: (Float) -> Unit): String? = null

    override suspend fun checkNewLink(id: Long, probe: ProbeResult): List<LinkCheck> = emptyList()

    override suspend fun changeLink(id: Long, url: String, probe: ProbeResult?, restart: Boolean) = Unit

    override suspend fun reorderQueue(ids: List<Long>) {
        state.update { list ->
            val places = ids.mapNotNull { id -> list.find { it.id == id }?.queueOrder }.sorted()
            list.map { d -> ids.indexOf(d.id).takeIf { it >= 0 }?.let { d.copy(queueOrder = places[it]) } ?: d }
        }
    }

    override suspend fun startNext(id: Long) {
        state.update { list -> list.map { if (it.id == id) it.copy(queueOrder = (list.minOfOrNull { d -> d.queueOrder } ?: 0) - 1) else it } }
    }

    override suspend fun setSpeedLimit(id: Long, bytesPerSecond: Long) {
        state.update { list -> list.map { if (it.id == id) it.copy(speedLimit = bytesPerSecond) else it } }
    }

    override suspend fun stopSharing(id: Long) = change(id) { it.copy(status = DownloadStatus.COMPLETED) }

    override suspend fun startSharing(id: Long) = change(id) { it.copy(status = DownloadStatus.SEEDING) }

    override suspend fun setTorrentFiles(id: Long, priorities: Map<Int, com.tailrace.app.domain.model.FilePriority>) = change(id) { d ->
        d.copy(torrent = d.torrent?.let { t -> t.copy(files = t.files.map { f -> priorities[f.index]?.let { f.copy(priority = it) } ?: f }) })
    }

    override suspend fun setSequential(id: Long, sequential: Boolean) = change(id) { d -> d.copy(torrent = d.torrent?.copy(sequential = sequential)) }

    override suspend fun setFirstLastFirst(id: Long, on: Boolean) = change(id) { d -> d.copy(torrent = d.torrent?.copy(firstLastFirst = on)) }

    override suspend fun recheck(id: Long) = change(id) { d -> d.copy(torrent = d.torrent?.copy(checking = 0f)) }

    private var nextSeed = 1L

    override suspend fun addWebSeed(id: Long, url: String, fileIndex: Int) = change(id) { d ->
        d.copy(torrent = d.torrent?.let { t -> t.copy(webSeeds = t.webSeeds + com.tailrace.app.domain.model.WebSeed(nextSeed++, url, fileIndex)) })
    }

    override suspend fun removeWebSeed(id: Long, seedId: Long) = change(id) { d ->
        d.copy(torrent = d.torrent?.let { t -> t.copy(webSeeds = t.webSeeds.filterNot { it.id == seedId }) })
    }
}

/** Every link is a 15 MB resumable archive named after its last path segment. */
@Singleton
class FakeLinkProber @Inject constructor() : LinkProber {
    /** What every link is said to weigh. */
    var sizeBytes: Long = 15_000_000

    /** A file, or a web page for an address ending in `.html`. */
    override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome = ProbeOutcome.Success(
        ProbeResult(
            finalUrl = url,
            fileName = url.substringAfterLast('/'),
            category = FileCategory.ARCHIVE,
            mimeType = if (url.endsWith(".html")) "text/html" else "application/zip",
            totalBytes = sizeBytes,
            resumable = true,
            etag = "\"v1\"",
            lastModified = null,
        ),
    )
}

/** The Files tab's data, from the fake downloads: every finished one is a file. */
@Singleton
class FakeFilesRepository @Inject constructor(downloads: FakeDownloadRepository) : FilesRepository {
    override val recentFiles: Flow<List<StoredFile>> = downloads.downloads.map { list ->
        list.filter { it.status == DownloadStatus.COMPLETED }.map {
            StoredFile(
                downloadId = it.id,
                name = it.fileName,
                category = it.category,
                sizeBytes = it.totalBytes ?: 0,
                completedAt = it.completedAt ?: it.createdAt,
                location = "Download",
            )
        }
    }

    /** Set by a test that wants the storage card to show something (the design captures). */
    val storageState = MutableStateFlow(StorageSummary(usedBytes = 1, totalBytes = 2, byCategory = emptyList()))

    override val storage: Flow<StorageSummary> = storageState
}

/**
 * Torrents without a swarm: every magnet link has [sample]'s files after [delayMs] (spent saying how
 * many peers it asked), and so has every `.torrent` file.
 */
@Singleton
class FakeTorrentInspector @Inject constructor() : com.tailrace.app.engine.torrent.TorrentInspector {
    /** How long the file list takes to arrive; [Long.MAX_VALUE] keeps the sheet waiting. */
    var delayMs: Long = 800

    var sample: com.tailrace.app.engine.torrent.TorrentMeta = com.tailrace.app.data.sample.SampleTorrents.meta

    override suspend fun parse(bytes: ByteArray) = sample

    override fun fetch(magnet: String): Flow<com.tailrace.app.engine.torrent.MetadataProgress> = kotlinx.coroutines.flow.flow {
        var waited = 0L
        var peers = 0
        while (waited < delayMs) {
            emit(com.tailrace.app.engine.torrent.MetadataProgress.Searching(peers))
            kotlinx.coroutines.delay(400)
            waited += 400
            peers = (peers + 3).coerceAtMost(14)
        }
        emit(com.tailrace.app.engine.torrent.MetadataProgress.Found(sample))
    }
}

/** Remembers visits in memory. */
class FakeBrowserHistory @Inject constructor() : BrowserHistoryRepository {
    private val all = MutableStateFlow(emptyList<HistoryEntry>())
    override val entries: Flow<List<HistoryEntry>> = all

    override suspend fun record(url: String, title: String?) {
        val key = historyKey(url) ?: return
        all.update { list ->
            listOf(HistoryEntry(key, title ?: key, key.substringAfter("//").substringBefore('/'), Instant.now())) + list.filterNot { it.url == key }
        }
    }

    override suspend fun remove(url: String) = all.update { list -> list.filterNot { it.url == url } }

    override suspend fun clear() {
        all.value = emptyList()
    }
}

/** Bookmarks and per-site choices in memory. */
class FakeBookmarks @Inject constructor() : BookmarksRepository {
    private val all = MutableStateFlow(emptyList<HistoryEntry>())
    private val blocked = MutableStateFlow(emptySet<String>())
    override val bookmarks: Flow<List<HistoryEntry>> = all
    override val popupBlocked: Flow<Set<String>> = blocked

    override suspend fun add(url: String, title: String?) {
        val key = historyKey(url) ?: return
        all.update { list -> listOf(HistoryEntry(key, title ?: key, key.substringAfter("//").substringBefore('/'), Instant.now())) + list.filterNot { it.url == key } }
    }

    override suspend fun remove(url: String) = all.update { list -> list.filterNot { it.url == url } }

    override suspend fun setFolder(url: String, folder: String?) = all.update { list -> list.map { if (it.url == url) it.copy(folder = folder) else it } }

    override suspend fun renameFolder(folder: String, name: String) = all.update { list -> list.map { if (it.folder == folder) it.copy(folder = name) else it } }

    override suspend fun removeFolder(folder: String) = all.update { list -> list.map { if (it.folder == folder) it.copy(folder = null) else it } }

    override suspend fun setPopupsBlocked(host: String, blocked: Boolean) = this.blocked.update { if (blocked) it + host else it - host }
}

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [RepositoryModule::class])
abstract class FakeRepositoryModule {
    @Binds abstract fun browserHistory(fake: FakeBrowserHistory): BrowserHistoryRepository

    @Binds abstract fun bookmarks(fake: FakeBookmarks): BookmarksRepository

    @Binds abstract fun filesRepository(fake: FakeFilesRepository): FilesRepository

    @Binds abstract fun torrentInspector(fake: FakeTorrentInspector): com.tailrace.app.engine.torrent.TorrentInspector

    @Binds abstract fun downloadRepository(fake: FakeDownloadRepository): DownloadRepository

    @Binds abstract fun linkProber(fake: FakeLinkProber): LinkProber

    @Binds @com.tailrace.app.di.BrowserProxy abstract fun browserLinkProber(fake: FakeLinkProber): LinkProber
}

/** An ad blocker whose server is never reached: off, as the settings start. */
fun testAdBlocker(): com.tailrace.app.data.adblock.AdBlocker =
    com.tailrace.app.data.adblock.AdBlocker(lookup = { _, _ -> throw java.io.IOException("no DNS server in tests") }, time = { System.currentTimeMillis() })

private val settingsFiles = java.util.concurrent.atomic.AtomicInteger()

/** Settings of their own (a DataStore file per call: two stores on one file aren't allowed). */
fun testSettings(context: android.content.Context): com.tailrace.app.data.settings.SettingsRepository {
    val file = java.io.File(context.cacheDir, "test-settings-${android.os.Process.myPid()}-${settingsFiles.incrementAndGet()}.preferences_pb").apply { delete() }
    return com.tailrace.app.data.settings.SettingsRepository(
        androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob()),
        ) { file },
    )
}
