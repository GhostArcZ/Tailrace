package com.tailrace.app.engine.torrent

import android.util.Log
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.engine.TransferException
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Vectors
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import java.io.File

/** What libtorrent makes of a `.torrent` file and of saved resume data, as the app's own [TorrentMeta]. */
object TorrentReader {
    private const val TAG = "TorrentReader"

    /** libtorrent's parsing, one at a time. */
    private val nativeLock = Any()

    /** Reads a `.torrent` file; [scratchDir] is where libtorrent gets it from. Throws [TransferException] for one that isn't valid. */
    fun parse(bytes: ByteArray, scratchDir: File): TorrentMeta = synchronized(nativeLock) {
        // libtorrent reads a .torrent from a file, trackers and all (they aren't part of its info).
        val file = File.createTempFile("add", ".torrent", scratchDir)
        try {
            file.writeBytes(bytes)
            val ec = error_code()
            // The app's own limit has been checked: libtorrent's is lower.
            val limits = org.libtorrent4j.swig.load_torrent_limits().apply { max_buffer_size = maxOf(max_buffer_size, bytes.size) }
            val raw = libtorrent.load_torrent_file(file.absolutePath, ec, limits)
            val ti = raw.ti_ptr()
            if (ec.value() != 0 || ti == null || !ti.is_valid) {
                throw TransferException(DownloadError.TORRENT_INVALID, retryable = false, message = ec.message().ifBlank { "Not a valid torrent" })
            }
            metaOf(TorrentInfo(ti), AddTorrentParams(raw))
        } catch (e: TransferException) {
            throw e
        } catch (e: Exception) {
            throw TransferException(DownloadError.TORRENT_INVALID, retryable = false, message = e.message ?: e.toString(), cause = e)
        } finally {
            file.delete()
        }
    }

    /** Params to add a torrent from its saved resume data, or null when there is none (or it is damaged). */
    fun readResume(bytes: ByteArray): AddTorrentParams? = synchronized(nativeLock) {
        // Held in a variable and deleted after: a temporary could be collected (and its native
        // buffer freed) while libtorrent is still reading it.
        val buffer = Vectors.bytes2byte_vector(bytes)
        val ec = error_code()
        try {
            val p = libtorrent.read_resume_data_ex(buffer, ec)
            if (ec.value() != 0) null else AddTorrentParams(p)
        } finally {
            buffer.delete()
        }
    }

    /** The files and figures of [info], with [params] (holding it) as resume data to add it from. */
    fun metaOf(info: TorrentInfo, params: AddTorrentParams): TorrentMeta {
        val storage = info.files()
        // Asked for a file it doesn't have, libtorrent stops the whole app.
        if (storage.numFiles() <= 0) throw TransferException(DownloadError.TORRENT_INVALID, retryable = false, message = "A torrent without files")
        val name = info.name()
        // A torrent with a "files" list makes a folder (even for one file); a single-file one doesn't.
        val first = storage.filePath(0).replace('\\', '/')
        val rootIsFolder = first.contains('/')
        val root = if (rootIsFolder) first.substringBefore('/') else first
        val files = (0 until storage.numFiles()).filterNot { storage.padFileAt(it) }.map { i ->
            val path = storage.filePath(i).replace('\\', '/')
            TorrentFile(
                index = i,
                // Inside the torrent's own folder: the folder is the torrent, not part of each file.
                path = if (rootIsFolder) path.removePrefix("$root/") else path,
                sizeBytes = storage.fileSize(i),
            )
        }
        val trackers = params.trackers.size
        val magnet = runCatching { libtorrent.make_magnet_uri(params.swig()) }.getOrNull()
            ?: "magnet:?xt=urn:btih:${info.infoHash().toHex()}"
        val hash = hashOf(info)
        Log.d(TAG, "Read torrent $hash: ${files.size} files")
        return TorrentMeta(
            name = name,
            infoHash = hash,
            files = files,
            pieceSize = info.pieceLength().toLong(),
            pieceCount = info.numPieces(),
            trackers = trackers,
            magnet = MagnetLinks.shortened(magnet),
            bytes = AddTorrentParams.writeResumeDataBuf(params),
            root = root,
            rootIsFolder = rootIsFolder,
            sessionHash = info.infoHash().toHex(),
        )
    }

    /**
     * The hash [info] is known by (see [TorrentMeta.infoHash]). libtorrent's own
     * `info_hash()` is the start of the v2 one for a torrent that has both, which no magnet
     * link has: the same torrent then counted as another.
     */
    fun hashOf(info: TorrentInfo): String {
        val hashes = info.infoHashes().swig()
        return if (hashes.has_v1()) hashes.v1.to_hex() else hashes.v2.to_hex()
    }
}
