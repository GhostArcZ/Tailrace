package com.tailrace.app.engine.torrent

import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.TorrentFile
import kotlinx.coroutines.flow.Flow

/** What a torrent holds, read from a `.torrent` file or sent by peers for a magnet link. */
data class TorrentMeta(
    val name: String,
    /** What names it: its v1 hash, as magnet links and trackers do; of a v2-only torrent, its whole v2 one. */
    val infoHash: String,
    val files: List<TorrentFile>,
    val pieceSize: Long,
    val pieceCount: Int,
    val trackers: Int,
    /** A magnet link for it, with its trackers: what the download keeps as its link. */
    val magnet: String,
    /** The torrent's metadata in `.torrent` form, kept so it never has to be asked for again. */
    val bytes: ByteArray,
    /**
     * What the torrent puts in its folder: the folder it makes ([rootIsFolder]; each file's
     * [TorrentFile.path] is inside it) or its one file. As libtorrent writes it, which may differ
     * from [name] (it makes names safe for the file system).
     */
    val root: String = name,
    val rootIsFolder: Boolean = files.size > 1,
    /** What libtorrent calls it by: [infoHash], or for a torrent with a v2 hash the first 20 bytes of that. */
    val sessionHash: String = infoHash,
) {
    /** libtorrent's file of pieces shared with skipped files, beside the torrent's own. */
    val partsFile: String get() = ".$sessionHash.parts"

    val totalBytes: Long get() = files.sumOf { it.sizeBytes }

    /** Where file [f] is, relative to the folder the torrent is saved in. */
    fun onDisk(f: TorrentFile): String = if (rootIsFolder) "$root/${f.path}" else root

    /**
     * Where file [f] is when the torrent's content is at [content] (its folder, or its one file):
     * the folder may have been given another name when it was copied out (a free one).
     */
    fun locationIn(content: String, f: TorrentFile): String = if (rootIsFolder) java.io.File(content, f.path).absolutePath else content

    /** Every file of the torrent relative to the folder it is saved in, and libtorrent's part file (pieces of skipped files). */
    fun allOnDisk(): List<String> = files.map(::onDisk) + partsFile

    override fun equals(other: Any?): Boolean = other is TorrentMeta && other.infoHash == infoHash && other.files == files

    override fun hashCode(): Int = infoHash.hashCode()
}

/** Getting a magnet link's file list: peers found so far, then the list, or why not. */
sealed interface MetadataProgress {
    /** "Only over a VPN" is on and there is none: no peer is asked until there is. */
    data object WaitingForVpn : MetadataProgress

    data class Searching(val peers: Int) : MetadataProgress

    data class Found(val meta: TorrentMeta) : MetadataProgress

    data class Failed(val error: DownloadError, val detail: String? = null) : MetadataProgress
}

/** Reads torrents before they are added: the Add torrent sheet shows their files. */
interface TorrentInspector {
    /** The torrent in a `.torrent` file; throws [com.tailrace.app.engine.TransferException] (TORRENT_INVALID) when it isn't one. */
    suspend fun parse(bytes: ByteArray): TorrentMeta

    /** Asks the swarm for [magnet]'s file list; ends after [MetadataProgress.Found] or [MetadataProgress.Failed]. */
    fun fetch(magnet: String): Flow<MetadataProgress>
}
