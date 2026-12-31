package com.tailrace.app.data.repository

import android.os.Environment
import android.os.StatFs
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.CategoryUsage
import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.domain.model.StoredFile
import com.tailrace.app.util.savedPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** Finished downloads, plus device storage from StatFs. */
@Singleton
class RoomFilesRepository @Inject constructor(
    db: AppDatabase,
    private val torrents: com.tailrace.app.engine.torrent.TorrentSession,
    @ApplicationScope scope: CoroutineScope,
) : FilesRepository {
    /** Read once for the files and the storage both; not kept once nobody looks. */
    private val completed = db.downloadDao().observeFinished().distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(STOP_AFTER_MS, replayExpirationMillis = 0), replay = 1)

    override val recentFiles: Flow<List<StoredFile>> = completed.map { list ->
        list.map {
            val openable = if (it.kind == com.tailrace.app.domain.model.DownloadKind.TORRENT) torrents.records.openable(it) else null
            StoredFile(
                downloadId = it.id,
                name = it.fileName,
                category = it.category,
                sizeBytes = it.totalBytes ?: it.downloadedBytes,
                completedAt = Instant.ofEpochMilli(it.completedAt ?: it.createdAt),
                location = savedPath(it.folder, it.finalPath),
                // A torrent of several files opens its main one: a folder can't be opened.
                uri = if (it.kind == com.tailrace.app.domain.model.DownloadKind.TORRENT) openable?.first else it.finalPath,
                mimeType = if (it.kind == com.tailrace.app.domain.model.DownloadKind.TORRENT) openable?.third else it.mimeType,
            )
        }
    }.flowOn(Dispatchers.IO)

    override val storage: Flow<StorageSummary> = completed.map { list ->
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        val total = stat.totalBytes
        val used = total - stat.availableBytes
        val byCategory = list.groupBy { it.category }.map { (category, files) ->
            CategoryUsage(category, files.size, files.sumOf { it.totalBytes ?: it.downloadedBytes })
        }
        StorageSummary(usedBytes = used, totalBytes = total, byCategory = byCategory)
    }.flowOn(Dispatchers.IO)

    private companion object {
        const val STOP_AFTER_MS = 5_000L
    }
}
