package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/** An open part file: written at any offset through [channel]; [fd] for the platform's space and muxer calls. */
interface PartHandle : Closeable {
    val channel: FileChannel
    val fd: FileDescriptor

    /** Grows (or cuts) the file to [bytes]. */
    fun setLength(bytes: Long)
}

/** A part that is a plain file. */
class FilePartHandle(file: File) : PartHandle {
    private val raf = RandomAccessFile(file.also { it.parentFile?.mkdirs() }, "rw")
    override val channel: FileChannel get() = raf.channel
    override val fd: FileDescriptor get() = raf.fd

    override fun setLength(bytes: Long) = raf.setLength(bytes)

    override fun close() = raf.close()
}

/**
 * Where a download's data is written. A download is written straight into its destination as
 * `<name>.part` (a file in the Download folder, or a document in a folder the user picked) and
 * renamed when it is finished: nothing is copied at the end ("Storage" in ARCHITECTURE.md).
 */
interface PartFiles {
    /**
     * The download's part, created when it has none yet or the one it had is gone. Returns its
     * location (a file path or a document URI), which the caller stores with the download.
     */
    suspend fun prepare(download: DownloadEntity): String

    /** Opens the part at [location] for writing at any offset. */
    fun openPart(location: String): PartHandle

    /** The part's size, or null when it is gone. */
    fun partSize(location: String): Long?

    /**
     * Data a version before 0.6 kept for this download (a private part file, or a visible one
     * it remembered outside the database), moved to where it is written now. Returns the new
     * location, or null when there is none.
     */
    suspend fun migrateLegacy(download: DownloadEntity): String? = null

    /** Where the pieces of a streaming download are kept until they are joined; private to the app. */
    fun streamDir(id: Long): File

    /** Makes sure [totalBytes] fit; throws a non-retryable STORAGE_FULL [TransferException] if not. */
    fun reserve(part: PartHandle, totalBytes: Long)

    /** Free space available for [folder], including clearable system cache on Android. */
    fun availableBytes(folder: File): Long = Long.MAX_VALUE

    /** Free space where [part] is, which can be another volume (an SD card) than the app's. */
    fun availableBytes(part: PartHandle): Long = Long.MAX_VALUE

    /** Removes the download's unfinished data: its part and its stream pieces. Never the finished file. */
    fun delete(download: DownloadEntity)

    /**
     * Where [publish] will put the finished file, when that can be known before (a file path):
     * stored first, so a publish interrupted after the rename can tell it is done. Null when the
     * folder decides the name itself (a picked folder).
     */
    fun finalLocation(download: DownloadEntity): String? = null

    /** The name [finalLocation] promised download [id] is free for others again: it was taken, or won't be. */
    fun releaseName(id: Long) = Unit

    /**
     * Whether there is a file at [DownloadEntity.finalPath] that is this download's. The path is stored
     * before the part is renamed to it, so while the part is still there, a file under it is another's.
     */
    fun ownsFinal(download: DownloadEntity): Boolean {
        val final = download.finalPath ?: return false
        return download.partLocation?.let(::partSize) == null && partSize(final) != null
    }

    /**
     * Gives the finished part its real name (at [DownloadEntity.finalPath] when one was planned).
     * May copy (a picked folder that can't rename): it then stops when its thread is interrupted.
     * Also succeeds when that already happened (the app stopped right after).
     */
    fun publish(download: DownloadEntity): Published

    /**
     * Deletes a finished file. Throws [ConsentRequiredException] when the file exists but the
     * app may no longer delete it (e.g. after a reinstall) and the user can approve it instead.
     * With [askUser] false (the user already answered), such a file is reported as left.
     */
    fun deleteFinal(path: String, fileName: String = "", askUser: Boolean = true): FileRemoval

    /**
     * One system request to delete all of [files] (location to file name) at once, for files the
     * app may no longer delete itself (Android 11+). Null where that isn't possible.
     */
    fun deleteRequest(files: List<Pair<String, String>>): Any? = null

    /**
     * Saves [bytes] as [name] beside the download's part (its subtitles), a free name in the same
     * folder. Returns where, or null when that isn't possible.
     */
    fun writeCompanion(download: DownloadEntity, name: String, mimeType: String, bytes: ByteArray): String? = null

    /** Opens a file for reading: a finished one or a part (a path or a content URI). */
    fun open(path: String): InputStream

    /**
     * Where a torrent's data is kept when its destination can't be written by path (a folder
     * picked with the system picker): app storage, copied out at the end by [exportTorrent].
     */
    fun torrentScratch(id: Long): File = streamDir(id).resolveSibling("$id.torrent")

    /**
     * The folder libtorrent writes the torrent in: its destination (the Download folder or one in
     * it), where it is written straight away as other torrent apps do, or [torrentScratch] for a
     * picked folder.
     */
    suspend fun torrentDir(download: DownloadEntity): File = torrentScratch(download.id).apply { mkdirs() }

    /**
     * Whether a new torrent [download] whose top folder or file is [root] would meet files already in
     * its folder (the user's own, or another download's) that it could go on from. [paths] are its own
     * files, relative to that folder. Not when one of them is another app's, which it may not open.
     */
    suspend fun torrentWouldMeet(download: DownloadEntity, root: String, paths: List<String>): Boolean = false

    /**
     * Where a torrent starting in [dir] is written so that it meets no files already there under its
     * name ([root], its files [paths]), which libtorrent would take for its own and write over: [dir],
     * or a new folder in it ("Name (1)").
     */
    fun torrentDirOfItsOwn(dir: File, root: String, paths: List<String>): File {
        if (!meetsFiles(dir, root, paths)) return dir
        val name = ownDirName(root)
        val own = generateSequence(1) { it + 1 }.map { File(dir, "$name ($it)") }.first { !it.exists() }
        if (!own.mkdirs()) throw java.io.IOException("Couldn't make the folder ${own.path}")
        return own
    }

    /** Takes [dir] away again when it is one [torrentDirOfItsOwn] made for [root], and empty. */
    fun removeOwnTorrentDir(dir: File, root: String) {
        val made = Regex(Regex.escape(ownDirName(root)) + """ \(\d+\)""").matches(dir.name)
        if (made && dir.list()?.isEmpty() == true) dir.delete()
    }

    /** Copies a finished torrent's [content] from [torrentScratch] into a picked folder. Returns where it is. */
    suspend fun exportTorrent(download: DownloadEntity, content: File): Published = Published(content.path, content.name)

    /**
     * The copy of a finished torrent made in a picked folder, copied back into [into] (its
     * [torrentScratch]) with its top folder or file named [rootName], for Check files: libtorrent
     * reads only files it can open. False when it has no such copy.
     */
    suspend fun importTorrent(download: DownloadEntity, into: File, rootName: String): Boolean = false

    /**
     * Where a copy made in a picked folder ([location], a document) is as a path (on the device's
     * own storage, in Download or Documents); null when it can only be reached through Android.
     * Whether its files can be written there is the caller's to check.
     */
    fun localCopy(location: String): File? = null

    /**
     * Where libtorrent writes [download] in its picked folder itself, by path, when it can (see
     * [torrentDir]); null when the folder isn't a picked one or can't be written by path.
     */
    suspend fun mappedTorrentDir(download: DownloadEntity): File? = null

    /**
     * Where one of a torrent's files is, for opening it: [relative] (its path in the torrent's
     * folder; null for a torrent of one file) under the content [root] (a path, or the document a
     * picked folder got). Null when it can't be named (a document of a provider that doesn't
     * build its ids from paths).
     */
    fun torrentFileLocation(root: String, relative: String?): String? =
        if (root.startsWith("content://")) null else if (relative == null) root else File(root, relative).absolutePath

    /** Whether libtorrent writes a torrent saved to [folder] there itself (else: app storage, then a copy). */
    fun torrentWritesInPlace(folder: String): Boolean = true

    /**
     * A torrent written by path into a picked folder with All files access, taken back since:
     * libtorrent may no longer make files there, and the user is told how to allow it again.
     */
    fun lostFolderAccess(download: DownloadEntity): Boolean = false

    /** Whether [dir] is in app storage, where torrents for picked folders wait to be copied out. */
    fun isTorrentScratch(dir: File): Boolean = false

    /** How another app is given torrent [file] (a path, or a content URI for one in app storage). */
    fun openableTorrentFile(file: File): String? = file.absolutePath

    /** Lists finished files ([paths]) in Android's media index, once; no folder is walked for them. */
    fun announceFiles(paths: List<String>) = Unit

    /**
     * A finished torrent made available: copied out of app storage if it was kept there (a picked
     * folder) and that didn't happen yet, and anything it kept in app storage removed. [partsFile]
     * is libtorrent's file of pieces shared with skipped files.
     */
    suspend fun publishTorrent(download: DownloadEntity, partsFile: String? = null): Published {
        val path = download.finalPath ?: throw java.io.FileNotFoundException("no files for ${download.fileName}")
        val scratch = torrentScratch(download.id)
        val published = if (File(path).startsWith(scratch)) exportTorrent(download, File(path)) else Published(path, File(path).name)
        scratch.deleteRecursively()
        // Of no use once it is finished (a later Check files fetches them again), and not to be
        // left in the user's folder.
        val parts = partsFile ?: download.torrentInfoHash?.let { ".$it.parts" }
        if (parts != null && !path.startsWith("content://")) File(path).parentFile?.let { File(it, parts).delete() }
        return published
    }

    /**
     * Deletes a torrent's files, [relativePaths] in the folder [dir] it was saved in, then the
     * folders they leave empty (never [dir] itself, nor anything else in it).
     */
    fun deleteTorrentFiles(dir: String, relativePaths: List<String>) {
        val base = File(dir).canonicalFile
        val inside = base.path + File.separator
        val folders = HashSet<File>()
        relativePaths.forEach { relative ->
            val file = File(base, relative).canonicalFile
            // Only inside the folder: a path that climbs out of it ("../") is never followed.
            if (!file.path.startsWith(inside)) return@forEach
            file.delete()
            var parent = file.parentFile
            while (parent != null && parent.path.startsWith(inside) && folders.add(parent)) parent = parent.parentFile
        }
        // Each folder once, after all the files, the inner ones first. One that isn't empty stays by itself.
        folders.sortedByDescending { it.path.length }.forEach { it.delete() }
    }

    /** Where [exportTorrent]'s copy is has been stored: from here it is the download's, not one to take away. */
    fun torrentCopyStored(id: Long) = Unit

    /** Deletes the folder (or file) a finished torrent was copied to in a picked folder. */
    fun deleteTorrentDocument(uri: String) = Unit
}

/** Whether [entry] is a file, or a folder with a file somewhere in it. An empty file says nothing: libtorrent makes those itself. */
internal fun holdsFiles(entry: File): Boolean = entry.walkTopDown().any { it.isFile && it.length() > 0 }

/**
 * Whether a torrent written in [dir] would meet files there: any in its [root], or one of its own
 * [paths]. Those are asked for one by one, because Android leaves other apps' files out of a folder's
 * list but still tells of one asked for by its name. An empty one counts when it can't be written.
 */
internal fun meetsFiles(dir: File, root: String, paths: List<String>): Boolean =
    holdsFiles(File(dir, root)) || paths.any { path -> File(dir, path).let { it.isFile && (it.length() > 0 || !it.canWrite()) } }

/** Whether every one of [paths] that is in [dir] can be read and written, so a torrent can go on from them. */
internal fun canGoOnFrom(dir: File, paths: List<String>): Boolean =
    paths.all { path -> File(dir, path).let { !it.exists() || (it.canRead() && it.canWrite()) } }

private const val MAX_OWN_DIR_NAME = 100

private fun ownDirName(root: String): String {
    val ext = root.substringAfterLast('.', "")
    val name = if (ext.length in 1..4 && ext.all { it.isLetterOrDigit() }) root.dropLast(ext.length + 1) else root
    return name.take(MAX_OWN_DIR_NAME).trimEnd(' ', '.').ifEmpty { "torrent" }
}

/** The sub-folder a new download's part is made in (Settings → Sort into folders); none by default. */
fun interface FolderRules {
    suspend fun subFolder(download: DownloadEntity): String?

    companion object {
        val None = FolderRules { null }
    }
}

/** What happened to a finished file when its download was deleted. */
enum class FileRemoval {
    DELETED,

    /** Moved or deleted elsewhere already: nothing to do. */
    ALREADY_GONE,

    /** Still on the device: Android didn't let the app delete it. */
    LEFT_ON_DEVICE,
}
