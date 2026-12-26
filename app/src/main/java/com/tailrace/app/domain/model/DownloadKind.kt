package com.tailrace.app.domain.model

/** What a download fetches. */
enum class DownloadKind {
    /** One file from one link, in byte ranges. */
    FILE,

    /** A streaming video (HLS): many small files, joined into one MP4. */
    STREAM,

    /** A torrent: a magnet link or a `.torrent` file, fetched from peers. */
    TORRENT,
}
