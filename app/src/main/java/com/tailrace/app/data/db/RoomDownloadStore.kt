package com.tailrace.app.data.db

import androidx.room.withTransaction
import com.tailrace.app.engine.DownloadStore
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomDownloadStore @Inject constructor(private val db: AppDatabase) : DownloadStore {
    private val dao = db.downloadDao()

    override fun observeAll(): Flow<List<DownloadEntity>> = dao.observeAll()

    override suspend fun all(): List<DownloadEntity> = dao.all()

    override suspend fun get(id: Long): DownloadEntity? = dao.get(id)

    override suspend fun insert(download: DownloadEntity): Long = dao.insert(download)

    override suspend fun insertWithNextOrder(download: DownloadEntity): Long = db.withTransaction {
        dao.insert(download.copy(id = 0, queueOrder = dao.maxQueueOrder() + 1))
    }

    override suspend fun allFolders(): List<String> = dao.allFolders()

    override suspend fun update(id: Long, transform: (DownloadEntity) -> DownloadEntity): DownloadEntity? =
        db.withTransaction {
            val current = dao.get(id) ?: return@withTransaction null
            val next = transform(current)
            if (next != current) dao.update(next)
            next
        }

    override suspend fun updateAll(ids: Collection<Long>, transform: (DownloadEntity) -> DownloadEntity): List<DownloadEntity> =
        db.withTransaction { ids.mapNotNull { update(it, transform) } }

    override suspend fun delete(id: Long) = dao.delete(id)

    override suspend fun deletedBefore(timeMs: Long): List<DownloadEntity> = dao.deletedBefore(timeMs)

    override suspend fun nextQueueOrder(): Long = dao.maxQueueOrder() + 1

    override suspend fun segments(id: Long): List<SegmentEntity> = dao.segments(id)

    override suspend fun replaceSegments(id: Long, segments: List<SegmentEntity>) = db.withTransaction {
        dao.deleteSegments(id)
        if (segments.isNotEmpty()) dao.upsertSegments(segments)
    }

    override suspend fun saveProgress(id: Long, written: LongArray) = db.withTransaction {
        written.forEachIndexed { idx, value -> dao.setWritten(id, idx, value) }
        dao.setDownloadedBytes(id, written.sum())
    }

    override suspend fun saveSegments(id: Long, segments: List<SegmentEntity>) = db.withTransaction {
        dao.upsertSegments(segments)
        dao.setDownloadedBytes(id, segments.sumOf { it.written })
    }

    override suspend fun addLink(link: LinkHistoryEntity) = dao.insertLink(link)

    override suspend fun webSeeds(downloadId: Long): List<WebSeedEntity> = dao.webSeeds(downloadId)

    override suspend fun addWebSeed(seed: WebSeedEntity): Long = dao.insertWebSeed(seed)

    override suspend fun addWebSeeds(seeds: List<WebSeedEntity>) {
        if (seeds.isNotEmpty()) db.withTransaction { dao.insertWebSeeds(seeds) }
    }

    override suspend fun removeWebSeed(downloadId: Long, seedId: Long) = dao.deleteWebSeed(downloadId, seedId)

    override fun observeWebSeeds(): Flow<List<WebSeedEntity>> = dao.observeWebSeeds()
}
