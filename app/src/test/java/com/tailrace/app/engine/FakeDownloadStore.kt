package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.LinkHistoryEntity
import com.tailrace.app.data.db.SegmentEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** In-memory [DownloadStore] for engine tests. */
class FakeDownloadStore : DownloadStore {
    private val downloads = MutableStateFlow<Map<Long, DownloadEntity>>(emptyMap())
    val segmentsById = mutableMapOf<Long, List<SegmentEntity>>()
    val links = mutableListOf<LinkHistoryEntity>()
    private val nextId = AtomicLong(1)
    var progressSaves = 0
        private set

    override fun observeAll(): Flow<List<DownloadEntity>> =
        downloads.map { map -> map.values.filter { it.deletedAt == null }.sortedBy { it.queueOrder } }

    override suspend fun get(id: Long): DownloadEntity? = downloads.value[id]

    override suspend fun insert(download: DownloadEntity): Long {
        val id = if (download.id != 0L) download.id else nextId.getAndIncrement()
        downloads.update { it + (id to download.copy(id = id)) }
        return id
    }

    override suspend fun update(id: Long, transform: (DownloadEntity) -> DownloadEntity): DownloadEntity? {
        var result: DownloadEntity? = null
        downloads.update { map ->
            val current = map[id] ?: return@update map
            transform(current).also { result = it }.let { map + (id to it) }
        }
        return result
    }

    override suspend fun delete(id: Long) {
        downloads.update { it - id }
        segmentsById.remove(id)
    }

    override suspend fun deletedBefore(timeMs: Long): List<DownloadEntity> =
        downloads.value.values.filter { (it.deletedAt ?: Long.MAX_VALUE) < timeMs }

    override suspend fun nextQueueOrder(): Long = (downloads.value.values.maxOfOrNull { it.queueOrder } ?: 0) + 1

    override suspend fun segments(id: Long): List<SegmentEntity> = segmentsById[id].orEmpty()

    override suspend fun replaceSegments(id: Long, segments: List<SegmentEntity>) {
        segmentsById[id] = segments
    }

    private val lock = Mutex()

    override suspend fun saveProgress(id: Long, written: LongArray) = lock.withLock {
        progressSaves++
        segmentsById[id] = segmentsById[id].orEmpty().mapIndexed { i, s -> s.copy(written = written[i]) }
        update(id) { it.copy(downloadedBytes = written.sum()) }
        Unit
    }

    override suspend fun saveSegments(id: Long, segments: List<SegmentEntity>) = lock.withLock {
        progressSaves++
        segmentsById[id] = segments
        update(id) { it.copy(downloadedBytes = segments.sumOf { s -> s.written }) }
        Unit
    }

    override suspend fun addLink(link: LinkHistoryEntity) {
        links += link
    }
}
