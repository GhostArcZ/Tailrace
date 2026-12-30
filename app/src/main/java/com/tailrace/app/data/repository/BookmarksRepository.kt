package com.tailrace.app.data.repository

import androidx.room.withTransaction
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.BookmarkEntity
import com.tailrace.app.data.db.SiteSettingsEntity
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** The Browser tab's bookmarks (newest first) and its per-site choices. */
interface BookmarksRepository {
    val bookmarks: Flow<List<HistoryEntry>>

    /** Hosts whose new windows are refused. */
    val popupBlocked: Flow<Set<String>>

    /** Hosts where ad blocking is paused by user choice. */
    val adsAllowed: Flow<Set<String>> get() = flowOf(emptySet())

    /** Bookmarks [url] (a web page; anything else is ignored), or renames it when it is one. */
    suspend fun add(url: String, title: String?)

    suspend fun remove(url: String)

    /** Puts the bookmark [url] in [folder] (made by this when there is none of that name); null or blank takes it out of its folder. */
    suspend fun setFolder(url: String, folder: String?) {}

    /** Gives [folder] another name (that of another folder: the two become one). */
    suspend fun renameFolder(folder: String, name: String) {}

    /** Takes [folder] away; its bookmarks stay, in none. */
    suspend fun removeFolder(folder: String) {}

    suspend fun setPopupsBlocked(host: String, blocked: Boolean)

    suspend fun setAdsAllowed(host: String, allowed: Boolean) {}
}

@Singleton
class RoomBookmarksRepository @Inject constructor(
    private val db: AppDatabase,
    private val time: TimeSource,
) : BookmarksRepository {
    private val dao = db.bookmarkDao()

    override val bookmarks: Flow<List<HistoryEntry>> = dao.observe().map { rows ->
        rows.map { HistoryEntry(it.url, it.title, it.host, Instant.ofEpochMilli(it.addedAt), it.folder) }
    }

    override val popupBlocked: Flow<Set<String>> = dao.observeSites().map { rows ->
        rows.filter { it.blockPopups }.mapTo(HashSet()) { it.host }
    }.distinctUntilChanged()

    override val adsAllowed: Flow<Set<String>> = dao.observeSites().map { rows ->
        rows.filter { it.allowAds }.mapTo(HashSet()) { it.host }
    }.distinctUntilChanged()

    override suspend fun add(url: String, title: String?) {
        val page = historyKey(url) ?: return
        val host = page.toHttpUrlOrNull()?.host ?: return
        db.withTransaction {
            dao.upsert(BookmarkEntity(page, pageTitle(title, host), host, time.nowMs(), folder = dao.get(page)?.folder))
        }
    }

    override suspend fun remove(url: String) = dao.delete(historyKey(url) ?: url)

    override suspend fun setFolder(url: String, folder: String?) = dao.setFolder(historyKey(url) ?: url, folderName(folder))

    override suspend fun renameFolder(folder: String, name: String) {
        dao.moveFolder(folder, folderName(name) ?: return)
    }

    override suspend fun removeFolder(folder: String) = dao.moveFolder(folder, null)

    override suspend fun setPopupsBlocked(host: String, blocked: Boolean) {
        val key = host.lowercase()
        db.withTransaction {
            val existing = dao.getSite(key) ?: SiteSettingsEntity(key)
            dao.upsertSite(existing.copy(blockPopups = blocked))
        }
    }

    override suspend fun setAdsAllowed(host: String, allowed: Boolean) {
        val key = host.lowercase()
        db.withTransaction {
            val existing = dao.getSite(key) ?: SiteSettingsEntity(key)
            dao.upsertSite(existing.copy(allowAds = allowed))
        }
    }
}

/** A folder's name as it is kept: on one line, not too long; null when nothing is left of it. */
fun folderName(typed: String?): String? =
    typed?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_FOLDER_NAME)?.trim()?.takeIf { it.isNotEmpty() }

private const val MAX_FOLDER_NAME = 60
