package com.tailrace.app.data.repository

import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.HistoryEntity
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** The pages the Browser tab has visited, newest first. */
interface BrowserHistoryRepository {
    val entries: Flow<List<HistoryEntry>>

    /** Notes a visit. Only web pages (http, https) are kept. */
    suspend fun record(url: String, title: String?)

    suspend fun remove(url: String)

    suspend fun clear()
}

@Singleton
class RoomBrowserHistoryRepository @Inject constructor(
    db: AppDatabase,
    private val time: TimeSource,
) : BrowserHistoryRepository {
    private val dao = db.historyDao()

    override val entries: Flow<List<HistoryEntry>> = dao.observe(SHOWN).map { rows ->
        rows.map { HistoryEntry(it.url, it.title, it.host, Instant.ofEpochMilli(it.lastVisitedAt)) }
    }

    override suspend fun record(url: String, title: String?) {
        val page = historyKey(url) ?: return
        val host = page.toHttpUrlOrNull()?.host ?: return
        dao.record(HistoryEntity(page, pageTitle(title, host), host, time.nowMs()), KEPT)
    }

    override suspend fun remove(url: String) = dao.delete(historyKey(url) ?: url)

    override suspend fun clear() = dao.clear()

    private companion object {
        const val SHOWN = 200
        const val KEPT = 500
    }
}

/**
 * The address a visit is kept under: the web address without its fragment, so one page visited
 * with different "#sections" is one entry. Null for anything that isn't a web page, or whose address
 * is too long to keep: Android's database can't read back a row of more than 2 MB, and a page can make
 * its address and title as long as it likes.
 */
fun historyKey(url: String): String? {
    if (url.length > MAX_ADDRESS) return null
    val parsed = url.toHttpUrlOrNull() ?: return null
    return parsed.newBuilder().fragment(null).build().toString()
}

/** A page's title as it is kept: not too long, and its [host] when it has none. */
internal fun pageTitle(title: String?, host: String): String = title?.trim()?.take(MAX_TITLE)?.trim().orEmpty().ifEmpty { host }

private const val MAX_ADDRESS = 32 * 1024
private const val MAX_TITLE = 500
