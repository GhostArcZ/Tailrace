package com.tailrace.app.domain.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Ids of downloads seen finishing (turning COMPLETED, or a torrent finishing into SEEDING). The
 * first list only sets the baseline, so a new collection never reports downloads that finished
 * before it started, and stopping a re-shared torrent doesn't fire a second completion.
 */
fun Flow<List<Download>>.newlyCompleted(): Flow<Long> = flow {
    var before: Map<Long, Boolean>? = null
    collect { downloads ->
        val now = downloads.associate { it.id to (it.status == DownloadStatus.COMPLETED || it.isFinishedTorrent) }
        before?.let { previous ->
            for ((id, finished) in now) {
                val wasFinished = previous[id]
                if (finished && wasFinished == false) emit(id)
            }
        }
        before = now
    }
}
