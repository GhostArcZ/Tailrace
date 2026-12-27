package com.tailrace.app.data.repository

import android.os.Environment
import android.os.StatFs
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.domain.model.CategoryUsage
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.domain.model.StoredFile
import com.tailrace.app.util.savedPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** Finished downloads, plus device storage from StatFs. */
@Singleton
class RoomFilesRepository @Inject constructor(
    db: AppDatabase,
    private val torrents: com.tailrace.app.engine.torrent.TorrentSession,
) : FilesRepository {
    private val completed = db.downloadDao().observeAll()
        .map { list ->
            list.filter {
                it.status == DownloadStatus.COMPLETED || (it.status == DownloadStatus.SEEDING && it.finalPath != null)
            }
        }
        .distinctUntilChanged()

    override val recentFiles: Flow<List<StoredFile>> = completed.map { list ->
        list.map {
            val openable = if (it.kind == com.tailrace.app.domain.model.DownloadKind.TORRENT) torrents.openable(it) else null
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
}
