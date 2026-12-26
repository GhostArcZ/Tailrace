package com.tailrace.app.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY lastVisitedAt DESC LIMIT :limit")
    fun observe(limit: Int): Flow<List<HistoryEntity>>

    @Upsert
    suspend fun upsert(entry: HistoryEntity)

    @Query("DELETE FROM history WHERE url = :url")
    suspend fun delete(url: String)

    @Query("DELETE FROM history")
    suspend fun clear()

    /** Keeps the [keep] most recent rows. */
    @Query("DELETE FROM history WHERE url NOT IN (SELECT url FROM history ORDER BY lastVisitedAt DESC LIMIT :keep)")
    suspend fun prune(keep: Int)
}
