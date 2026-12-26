package com.tailrace.app.data.repository

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.Download

/**
 * Keeps each download's [Download] for as long as what it is made of stays the same. While something
 * downloads, the list is made again every second: only the rows that moved are new objects then, and
 * the others cost nothing here and on screen. Not for use from two threads at once.
 */
internal class UnchangedRows {
    private class Row(val entity: DownloadEntity, val sources: List<Any?>, val download: Download)

    private var rows: Map<Long, Row> = emptyMap()

    /** [row]: what else a download is made of, and how to make it. */
    fun of(list: List<DownloadEntity>, row: (DownloadEntity) -> Pair<List<Any?>, () -> Download>): List<Download> {
        val before = rows
        val now = HashMap<Long, Row>(list.size * 2)
        val downloads = list.map { entity ->
            val (sources, make) = row(entity)
            val known = before[entity.id]?.takeIf { it.entity == entity && it.sources == sources }
            (known ?: Row(entity, sources, make())).also { now[entity.id] = it }.download
        }
        rows = now
        return downloads
    }
}
