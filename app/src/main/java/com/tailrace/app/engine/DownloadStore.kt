package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.LinkHistoryEntity
import com.tailrace.app.data.db.SegmentEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/** What the engine needs from persistence. Room in the app, in-memory in tests. */
interface DownloadStore {
    /** Downloads not pending deletion. */
    fun observeAll(): Flow<List<DownloadEntity>>

    /** The same list, once: no observer is set up for it. */
    suspend fun all(): List<DownloadEntity> = observeAll().first()

    suspend fun get(id: Long): DownloadEntity?

    suspend fun insert(download: DownloadEntity): Long

    /** Assigns the next queueOrder and inserts [download] atomically. */
    suspend fun insertWithNextOrder(download: DownloadEntity): Long =
        insert(download.copy(id = 0, queueOrder = nextQueueOrder()))

    /** All destination folders referenced by rows (including soft-deleted rows). */
    suspend fun allFolders(): List<String> = emptyList()

    /** Reads, transforms and writes one download atomically. Returns the new value. */
    suspend fun update(id: Long, transform: (DownloadEntity) -> DownloadEntity): DownloadEntity?

    /** [update] for each of [ids], in their order and in one transaction. Returns the new values. */
    suspend fun updateAll(ids: Collection<Long>, transform: (DownloadEntity) -> DownloadEntity): List<DownloadEntity> =
        ids.mapNotNull { update(it, transform) }

    suspend fun delete(id: Long)

    suspend fun deletedBefore(timeMs: Long): List<DownloadEntity>

    suspend fun nextQueueOrder(): Long

    suspend fun segments(id: Long): List<SegmentEntity>

    suspend fun replaceSegments(id: Long, segments: List<SegmentEntity>)

    /** Saves per-segment [written] counts and the download's total in one transaction. */
    suspend fun saveProgress(id: Long, written: LongArray)

    /** Saves the ranges as they are now (one was split since) and the download's total in one transaction. */
    suspend fun saveSegments(id: Long, segments: List<SegmentEntity>)

    suspend fun addLink(link: LinkHistoryEntity)

    /** A torrent's web sources (none where the store keeps none, as in tests). */
    suspend fun webSeeds(downloadId: Long): List<com.tailrace.app.data.db.WebSeedEntity> = emptyList()

    suspend fun addWebSeed(seed: com.tailrace.app.data.db.WebSeedEntity): Long = 0

    suspend fun addWebSeeds(seeds: List<com.tailrace.app.data.db.WebSeedEntity>) {
        seeds.forEach { addWebSeed(it) }
    }

    suspend fun removeWebSeed(downloadId: Long, seedId: Long) = Unit

    fun observeWebSeeds(): Flow<List<com.tailrace.app.data.db.WebSeedEntity>> = kotlinx.coroutines.flow.flowOf(emptyList())
}
