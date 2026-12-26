package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.SegmentProgress

/** What the engine needs from the thing that moves a download's bytes: a file in ranges, or a stream in pieces. */
interface TransferTask {
    /** Runs to the end; throws [TransferException] when it can't finish. Cancelling saves progress. */
    suspend fun run(): DownloadEntity

    /** Ends every wait before a retry: the network changed. */
    fun retryNow()

    val downloadedBytes: Long

    /**
     * False until [downloadedBytes] holds what earlier runs left: one that goes on reads that from
     * the disk first, a stream even its playlists. Before that the count says nothing, and what
     * was already there would look like it all arrived in one second.
     */
    val isCounted: Boolean

    /** Known once the task has loaded or probed the download; for a stream an estimate. */
    val totalBytes: Long?

    /** How far each connection's range of the file is, by place in it; null where there are no ranges. */
    val segments: List<SegmentProgress>? get() = null
}

/** A torrent's task: it can be told to stop sharing, or that its file choices changed. */
interface SharingTask {
    fun stopSharing()

    /**
     * The download's row changed (files to fetch, order): the running torrent reads it again and
     * applies it. Only a signal: a copy of the row handed in could be older than one handed in
     * before it, when two changes finish out of order.
     */
    fun settingsChanged()
}
