package com.tailrace.app.engine.torrent

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.TransferException
import javax.inject.Inject

/** Reads the torrent a web link serves as a `.torrent` file. */
fun interface TorrentLinks {
    /** What the torrent at [url] holds, or null when the link serves no torrent file (or a damaged one). */
    suspend fun read(url: String, session: BrowserSession?): TorrentMeta?
}

class FetchedTorrentLinks @Inject constructor(
    private val fetcher: TorrentFileFetcher,
    private val inspector: TorrentInspector,
) : TorrentLinks {
    override suspend fun read(url: String, session: BrowserSession?): TorrentMeta? {
        val bytes = fetcher.fetchBytes(url, session) ?: return null
        return try {
            inspector.parse(bytes)
        } catch (e: TransferException) {
            null
        }
    }
}
