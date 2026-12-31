package com.tailrace.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads WHERE deletedAt IS NULL ORDER BY queueOrder, id")
    fun observeAll(): Flow<List<DownloadEntity>>

    /** Downloads whose file is where it belongs: finished ones, and torrents shared on after they were saved. */
    @Query("SELECT * FROM downloads WHERE deletedAt IS NULL AND (status = 'COMPLETED' OR (status = 'SEEDING' AND finalPath IS NOT NULL)) ORDER BY queueOrder, id")
    fun observeFinished(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id AND deletedAt IS NULL")
    fun observe(id: Long): Flow<DownloadEntity?>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun get(id: Long): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE deletedAt IS NULL ORDER BY queueOrder, id")
    suspend fun all(): List<DownloadEntity>

    @Query("SELECT id FROM downloads")
    fun observeIds(): Flow<List<Long>>

    /** Distinct destination folders across all rows (including soft-deleted ones in undo window). */
    @Query("SELECT DISTINCT folder FROM downloads")
    suspend fun allFolders(): List<String>

    @Insert
    suspend fun insert(download: DownloadEntity): Long

    @Update
    suspend fun update(download: DownloadEntity)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM downloads WHERE deletedAt IS NOT NULL AND deletedAt < :before")
    suspend fun deletedBefore(before: Long): List<DownloadEntity>

    @Query("SELECT COALESCE(MAX(queueOrder), 0) FROM downloads")
    suspend fun maxQueueOrder(): Long

    @Query("UPDATE downloads SET downloadedBytes = :bytes WHERE id = :id")
    suspend fun setDownloadedBytes(id: Long, bytes: Long)

    @Query("SELECT * FROM segments WHERE downloadId = :id ORDER BY idx")
    suspend fun segments(id: Long): List<SegmentEntity>

    @Query("SELECT * FROM segments WHERE downloadId = :id ORDER BY idx")
    fun observeSegments(id: Long): Flow<List<SegmentEntity>>

    @Upsert
    suspend fun upsertSegments(segments: List<SegmentEntity>)

    @Query("DELETE FROM segments WHERE downloadId = :id")
    suspend fun deleteSegments(id: Long)

    @Query("UPDATE segments SET written = :written WHERE downloadId = :id AND idx = :idx")
    suspend fun setWritten(id: Long, idx: Int, written: Long)

    @Insert
    suspend fun insertLink(link: LinkHistoryEntity)

    @Query("SELECT * FROM link_history WHERE downloadId = :id ORDER BY addedAt, id")
    fun observeLinks(id: Long): Flow<List<LinkHistoryEntity>>

    @Insert
    suspend fun insertWebSeed(seed: WebSeedEntity): Long

    @Insert
    suspend fun insertWebSeeds(seeds: List<WebSeedEntity>)

    @Query("DELETE FROM web_seeds WHERE id = :seedId AND downloadId = :downloadId")
    suspend fun deleteWebSeed(downloadId: Long, seedId: Long)

    @Query("SELECT * FROM web_seeds WHERE downloadId = :downloadId ORDER BY addedAt, id")
    suspend fun webSeeds(downloadId: Long): List<WebSeedEntity>

    @Query("SELECT * FROM web_seeds ORDER BY addedAt, id")
    fun observeWebSeeds(): Flow<List<WebSeedEntity>>
}
