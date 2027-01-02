package com.tailrace.app.engine.torrent

import android.content.Context
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.TorrentLive
import com.tailrace.app.domain.model.TorrentTracker
import com.tailrace.app.engine.android.AndroidPartFiles
import com.tailrace.app.engine.writeAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.libtorrent4j.AddTorrentParams
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * What is kept on disk of each torrent, by download, in [dataDir]: its libtorrent resume data
 * (`<id>.resume`), its file list (`<id>.files.json`), and small notes of where it stands with the
 * files of its folder. Reading it needs no running session.
 */
class TorrentRecords internal constructor(private val context: Context, private val sources: () -> PeerSources) {
    /** Made once, then made again only if it went. */
    val dataDir: File get() = File(context.filesDir, "torrents").also { if (!it.isDirectory) it.mkdirs() }

    fun resumeFile(id: Long): File = File(dataDir, "$id.resume")

    /** File lists by download, read once: from a running torrent, or a stopped one's resume data. */
    private val metaCache = ConcurrentHashMap<Long, TorrentMeta>()

    fun cachedMeta(id: Long, compute: () -> TorrentMeta): TorrentMeta = metaCache.getOrPut(id) { compute().withoutBytes() }

    /** The list alone: the metadata itself (megabytes for a big torrent) is on disk. */
    private fun TorrentMeta.withoutBytes() = if (bytes.isEmpty()) this else copy(bytes = ByteArray(0))

    /**
     * A stopped torrent's file list, from the small file written beside its resume data (no
     * native code on the way: the lists ask for it often); null while a magnet link's list isn't known.
     */
    fun storedMeta(id: Long): TorrentMeta? {
        metaCache[id]?.let { return it }
        val stored = filesFile(id).takeIf { it.isFile }?.let { file ->
            runCatching { json.decodeFromString(StoredFiles.serializer(), file.readText()).toMeta() }.getOrNull()
        }
        // None, or a damaged one: the resume data has the list too.
        if (stored == null) return metaFromResume(id)
        metaCache[id] = stored
        return stored
    }

    /** A newer version of the app may have written more than this one knows of. */
    private val json = Json { ignoreUnknownKeys = true }

    /** Ids whose resume data was looked at for a file list and had none: not read again. */
    private val noMeta = ConcurrentHashMap.newKeySet<Long>()

    /**
     * A torrent finished before its file list was kept beside its resume data:
     * the list read from the resume data once, and kept for next time.
     */
    private fun metaFromResume(id: Long): TorrentMeta? {
        if (id in noMeta) return null
        val meta = runCatching {
            val bytes = resumeFile(id).takeIf { it.isFile }?.readBytes()
            bytes?.let(TorrentReader::readResume)?.let { params -> params.torrentInfo?.let { TorrentReader.metaOf(it, params) } }
        }.getOrNull()
        if (meta == null) {
            noMeta += id
            return null
        }
        remember(id, meta)
        return meta
    }

    /** Saves download [id]'s resume data, which may hold a file list it didn't before. */
    fun saveResume(id: Long, bytes: ByteArray) {
        resumeFile(id).writeAtomically(bytes)
        noMeta -= id
    }

    /** Saves a new torrent's resume data ([TorrentMeta.bytes]) and file list for download [id]. */
    fun store(id: Long, meta: TorrentMeta) {
        if (meta.bytes.isNotEmpty()) resumeFile(id).writeAtomically(meta.bytes)
        remember(id, meta)
    }

    /**
     * What "Open" opens for a finished torrent: its one file, or the biggest file it was asked for
     * in the folder it made (a folder can't be opened); the folder copied to a picked folder as is.
     * With the name and type of what it is.
     */
    fun openable(d: DownloadEntity): Triple<String, String, String?>? {
        val final = d.finalPath ?: return null
        val meta = storedMeta(d.id)
        if (meta == null || !meta.rootIsFolder) return Triple(final, d.fileName, d.mimeType)
        val main = meta.files.filter { d.priorityOf(it.index) != FilePriority.SKIP }.maxByOrNull { it.sizeBytes }
            ?: return Triple(final, d.fileName, d.mimeType)
        // A folder copied to a picked folder: its main file's document, when it can be named.
        val path = AndroidPartFiles.fileInTorrent(final, main.path) ?: return Triple(final, d.fileName, d.mimeType)
        return Triple(path, main.name, AndroidPartFiles.mimeTypeOf(main.name, null))
    }

    /** Keeps [meta]'s file list for download [id] (when it arrives, for a magnet link). */
    fun remember(id: Long, meta: TorrentMeta) {
        metaCache[id] = meta.withoutBytes()
        noMeta -= id
        runCatching { filesFile(id).writeAtomically(Json.encodeToString(StoredFiles.serializer(), StoredFiles.of(meta)).toByteArray()) }
    }

    /**
     * The copy in a picked folder that download [id]'s checked files will replace (Check files
     * copied it back to app storage): kept on disk, so a restart in between still replaces it.
     */
    fun replacedCopyFile(id: Long): File = File(dataDir, "$id.replaces")

    /** Kept beside a torrent that goes on from files that were there: their paths, once it has started. */
    private fun existingFile(id: Long): File = File(dataDir, "$id.existing")

    /** The user chose to go on from the files already in the folder of download [id]. */
    fun useExisting(id: Long) = existingFile(id).writeAtomically(ByteArray(0))

    fun usesExisting(id: Long): Boolean = existingFile(id).isFile

    fun noteExisting(id: Long, paths: List<String>) = existingFile(id).writeAtomically(Json.encodeToString(paths).toByteArray())

    /** There while the folder of download [id] may still change: its name, so what it could meet there, isn't known yet. */
    private fun undecidedFile(id: Long): File = File(dataDir, "$id.undecided")

    /**
     * Whether download [id] is a magnet link that hasn't settled on its folder ([TorrentStorage.startingDir]).
     * Its resume data can't tell: that may hold the file list already, saved as it was stopped just then.
     */
    fun isFolderUndecided(id: Long): Boolean = undecidedFile(id).isFile

    fun setFolderUndecided(id: Long, undecided: Boolean) {
        val file = undecidedFile(id)
        if (undecided) file.writeAtomically(ByteArray(0)) else file.delete()
    }

    /** Files that were there before download [id] started (relative to its folder): the user's, not the download's. */
    fun existingBefore(id: Long): Set<String> = runCatching {
        existingFile(id).takeIf { it.isFile }?.readText()?.takeIf { it.isNotEmpty() }?.let { Json.decodeFromString<List<String>>(it) }.orEmpty().toSet()
    }.getOrDefault(emptySet())

    private fun filesFile(id: Long): File = File(dataDir, "$id.files.json")

    /** Forgets everything kept for download [id]; returns the hash the session knew it by, if that is known. */
    internal fun discard(id: Long): String? {
        val hash = metaCache.remove(id)?.sessionHash
        resumeFile(id).delete()
        filesFile(id).delete()
        replacedCopyFile(id).delete()
        existingFile(id).delete()
        undecidedFile(id).delete()
        noMeta -= id
        return hash
    }

    /**
     * Takes mirror [url] out of a stopped torrent's resume data (which keeps a torrent's web seeds):
     * removed while it wasn't running, it would come back with it.
     */
    fun dropUrlSeed(id: Long, url: String) {
        editResume(id) { params ->
            val seeds = params.urlSeeds.orEmpty()
            if (url !in seeds) return@editResume false
            params.urlSeeds = seeds.filter { it != url }
            true
        }
    }

    /** Changes a stopped torrent's resume data: [change] says whether it changed anything. */
    fun editResume(id: Long, change: (AddTorrentParams) -> Boolean) {
        val file = resumeFile(id).takeIf { it.isFile } ?: return
        val params = TorrentReader.readResume(file.readBytes()) ?: return
        if (!change(params)) return
        val bytes = runCatching { AddTorrentParams.writeResumeDataBuf(params) }.getOrNull() ?: return
        file.writeAtomically(bytes)
    }

    /** A saved state as last read by [liveFromResume], and the file it was read from as it was then. */
    private class ReadResume(val id: Long, val modified: Long, val size: Long, val live: TorrentLive?)

    @Volatile
    private var lastRead: ReadResume? = null

    /**
     * What a stopped torrent's saved data says of it: its trackers, and what its file says of
     * itself. The details screen asks every second: the file (megabytes, for a big torrent) is
     * read again only once it has changed.
     */
    fun liveFromResume(id: Long): TorrentLive? {
        val file = resumeFile(id)
        val modified = file.lastModified()
        val size = file.length()
        val read = lastRead?.takeIf { it.id == id && it.modified == modified && it.size == size }
            ?: ReadResume(id, modified, size, readLive(file)).also { lastRead = it }
        val live = read.live ?: return null
        // Settings, not the torrent: they can change meanwhile.
        val sources = sources()
        return live.copy(dht = sources.dht && !live.isPrivate, pex = sources.pex && !live.isPrivate, lsd = sources.lsd && !live.isPrivate)
    }

    private fun readLive(file: File): TorrentLive? {
        val params = file.takeIf { it.isFile }?.readBytes()?.let(TorrentReader::readResume) ?: return null
        val swig = params.swig()
        val tiers = runCatching { params.trackerTiers }.getOrNull()
        val trackers = params.trackers.orEmpty().mapIndexed { i, url ->
            TorrentTracker(url, tier = tiers?.getOrNull(i)?.coerceAtLeast(0) ?: 0)
        }
        val private = params.torrentInfo?.isPrivate == true
        return TorrentLive(
            trackers = trackers,
            comment = runCatching { swig.comment }.getOrNull()?.takeIf { it.isNotBlank() },
            createdBy = runCatching { swig.created_by }.getOrNull()?.takeIf { it.isNotBlank() },
            createdAt = runCatching { swig.creation_date }.getOrNull()?.takeIf { it > 0 }?.let { Instant.ofEpochSecond(it) },
            isPrivate = private,
            savePath = runCatching { swig.save_path }.getOrNull()?.takeIf { it.isNotBlank() },
            activeSeconds = runCatching { swig.active_time.toLong() }.getOrDefault(0),
            seedingSeconds = runCatching { swig.seeding_time.toLong() }.getOrDefault(0),
        )
    }

    /**
     * The torrent's `.torrent` file, from its resume data (the file list as it came, its trackers
     * in their tiers and its web seeds); null before a magnet link's file list is known.
     */
    fun torrentFile(id: Long): ByteArray? {
        val bytes = resumeFile(id).takeIf { it.isFile }?.readBytes() ?: return null
        val params = TorrentReader.readResume(bytes) ?: return null
        val swig = params.swig()
        val urls = params.trackers.orEmpty()
        val tiers = runCatching { params.trackerTiers }.getOrNull()
        val grouped = urls.withIndex().groupBy { (i, _) -> tiers?.getOrNull(i) ?: 0 }.toSortedMap().values.map { group -> group.map { it.value } }
        return TorrentFileWriter.fromResume(
            resume = bytes,
            trackers = grouped,
            urlSeeds = params.urlSeeds.orEmpty().filter { !LocalWebServer.isLocalSeed(it) },
            comment = runCatching { swig.comment }.getOrNull(),
            createdBy = runCatching { swig.created_by }.getOrNull(),
            creationDate = runCatching { swig.creation_date }.getOrNull(),
        )
    }
}

/** A torrent's file list as kept in `<id>.files.json`. */
@Serializable
private data class StoredFiles(
    val name: String,
    val infoHash: String,
    val pieceSize: Long,
    val pieceCount: Int,
    val trackers: Int,
    val magnet: String,
    val files: List<StoredFile>,
    val root: String? = null,
    val rootIsFolder: Boolean? = null,
    val sessionHash: String? = null,
) {
    @Serializable
    data class StoredFile(val index: Int, val path: String, val size: Long)

    fun toMeta() = TorrentMeta(
        name = name,
        infoHash = infoHash,
        files = files.map { TorrentFile(it.index, it.path, it.size) },
        pieceSize = pieceSize,
        pieceCount = pieceCount,
        trackers = trackers,
        magnet = magnet,
        bytes = ByteArray(0),
        root = root ?: name,
        rootIsFolder = rootIsFolder ?: (files.size > 1),
        sessionHash = sessionHash ?: infoHash,
    )

    companion object {
        fun of(meta: TorrentMeta) = StoredFiles(
            meta.name, meta.infoHash, meta.pieceSize, meta.pieceCount, meta.trackers, meta.magnet,
            meta.files.map { StoredFile(it.index, it.path, it.sizeBytes) },
            meta.root,
            meta.rootIsFolder,
            meta.sessionHash,
        )
    }
}
