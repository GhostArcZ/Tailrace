package com.tailrace.app.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks ORDER BY addedAt DESC")
    fun observe(): Flow<List<BookmarkEntity>>

    @Upsert
    suspend fun upsert(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE url = :url")
    suspend fun delete(url: String)

    @Query("SELECT * FROM bookmarks WHERE url = :url")
    suspend fun get(url: String): BookmarkEntity?

    @Query("UPDATE bookmarks SET folder = :folder WHERE url = :url")
    suspend fun setFolder(url: String, folder: String?)

    /** Every bookmark of [folder] goes to [to]: a folder renamed, joined to another, or taken away (null). */
    @Query("UPDATE bookmarks SET folder = :to WHERE folder = :folder")
    suspend fun moveFolder(folder: String, to: String?)

    @Query("SELECT * FROM site_settings")
    fun observeSites(): Flow<List<SiteSettingsEntity>>

    @Query("SELECT * FROM site_settings WHERE host = :host")
    suspend fun getSite(host: String): SiteSettingsEntity?

    @Upsert
    suspend fun upsertSite(site: SiteSettingsEntity)
}
