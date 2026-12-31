package com.tailrace.app.engine.torrent

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.PartFiles
import com.tailrace.app.engine.writeAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.libtorrent4j.TorrentHandle
import java.io.File

/**
 * Where a torrent's files are, and moving them: written in its folder by path, or (a picked
 * folder libtorrent can't write in) kept in app storage and copied out when finished; brought
 * back for Check files; moved into its folder once it can be written there.
 */
internal class TorrentStorage(
    private val id: Long,
    private val store: DownloadStore,
    private val session: TorrentSession,
    private val files: PartFiles,
) {
    /**
     * The copy made in a picked folder, the previous one: replaced by the checked (and mended)
     * files once they are whole again, so the picked folder doesn't get a second copy.
     */
    private var replaces: String?
        get() = session.records.replacedCopyFile(id).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }
        set(value) {
            val file = session.records.replacedCopyFile(id)
            if (value == null) file.delete() else file.writeAtomically(value.toByteArray())
        }

    /**
     * Check files for a torrent copied to a picked folder. A copy on the device's own storage
     * (in Download or Documents) under the torrent's own name is checked where it is: from then
     * on it is a torrent written in place. Any other copy comes back into app storage (never the
     * picked folder: the copy itself may be there), where libtorrent checks it and fetches what
     * is damaged or missing, and is copied out again in place of the old one.
     */
    suspend fun restoreCopy(d: DownloadEntity, onPreparing: () -> Unit): DownloadEntity {
        val copy = d.finalPath?.takeIf { it.startsWith("content://") } ?: return d
        // Finished, whatever is noted of it: the app may have been stopped before that was taken back.
        files.torrentCopyStored(id)
        val meta = session.records.storedMeta(id) ?: return d
        // Its files must each be there and writable by path: ones made through the folder picker
        // belong to Android's storage app (Tailrace may read them, not change them), and Android
        // even leaves another app's media out of a folder's listing, so each is opened by its name.
        val local = withContext(Dispatchers.IO) {
            files.localCopy(copy)?.takeIf { root ->
                val parent = root.parentFile ?: return@takeIf false
                root.name == meta.root && meta.files.filter { d.priorityOf(it.index) != FilePriority.SKIP }.all { f ->
                    val file = File(parent, meta.onDisk(f))
                    file.isFile && runCatching { java.io.RandomAccessFile(file, "rw").use { true } }.getOrDefault(false)
                }
            }
        }
        if (local != null) {
            return store.update(id) { it.copy(finalPath = local.absolutePath, partLocation = local.parentFile!!.absolutePath) } ?: d
        }
        val dir = files.torrentScratch(id).apply { mkdirs() }
        // Part of checking: it says "Checking files" from the start, not "Saving…" (nothing is saved).
        onPreparing()
        files.importTorrent(d, dir, meta.root)
        // From here its files are those in app storage (whatever came back: a missing one is
        // fetched again), copied out again in place of the old copy once whole.
        replaces = copy
        return store.update(id) { it.copy(finalPath = File(dir, meta.root).absolutePath, partLocation = dir.absolutePath) } ?: d
    }

    /**
     * Where a torrent that starts for the first time in [dir] is written, once its file list is known.
     * Files already there under its name are somebody else's: they stay as they are and it gets a
     * folder of its own, unless the user chose to go on from them ([TorrentSession.useExisting]);
     * then what is there is noted, so that Cancel leaves it.
     */
    suspend fun startingDir(dir: File): File = withContext(Dispatchers.IO) {
        val meta = session.records.storedMeta(id) ?: return@withContext dir
        if (files.isTorrentScratch(dir)) return@withContext dir
        if (session.records.usesExisting(id)) {
            session.records.noteExisting(id, meta.files.map(meta::onDisk).filter { File(dir, it).isFile })
            return@withContext dir
        }
        files.torrentDirOfItsOwn(dir, meta.root, meta.files.map(meta::onDisk))
    }

    /**
     * A torrent waiting in app storage for a picked folder that libtorrent can now write in itself
     * (All files access was given since): its files move into the folder once, before it starts,
     * and from then on it is written there. Not when the folder already has something of the same
     * name (the user's own files are never overwritten), nor while an old copy waits to be replaced.
     */
    suspend fun moveIntoFolder(d: DownloadEntity): DownloadEntity {
        val scratch = d.partLocation?.takeUnless { it.startsWith("content://") }?.let(::File) ?: return d
        if (!files.isTorrentScratch(scratch) || !scratch.isDirectory) return d
        if (d.finalPath?.startsWith("content://") == true || replaces != null) return d
        val target = files.mappedTorrentDir(d) ?: return d
        return withContext(Dispatchers.IO) {
            val items = scratch.listFiles().orEmpty()
            if (!target.mkdirs() && !target.isDirectory) return@withContext d
            // Also what it hasn't begun to write: it would go on in somebody else's files of that name.
            val names = items.mapTo(HashSet()) { it.name }.apply { session.records.storedMeta(id)?.let { add(it.root) } }
            if (names.any { File(target, it).exists() }) return@withContext d
            val moved = runCatching {
                items.forEach {
                    if (!it.copyRecursively(File(target, it.name), overwrite = false)) error("copy failed for ${it.name}")
                }
            }.isSuccess
            if (!moved) {
                // Half there: what was copied goes, the torrent stays in app storage.
                items.forEach { File(target, it.name).deleteRecursively() }
                return@withContext d
            }
            val final = d.finalPath?.let(::File)?.takeIf { it.startsWith(scratch) }?.let { File(target, it.relativeTo(scratch).path).absolutePath }
            // Noted first, then the old files go: stopped in between, there are two copies and not none.
            withContext(NonCancellable) {
                val row = store.update(id) { it.copy(partLocation = target.absolutePath, finalPath = final ?: it.finalPath) }
                if (row != null) scratch.deleteRecursively()
                row ?: d
            }
        }
    }

    /**
     * The last piece is in. Written in its destination: it is noted where it is, and its files are
     * listed in Android's media index (by name, no folder walked). Kept in app storage for a picked
     * folder: copied there now ("Saving…"), so the user has the files at once, also while it goes
     * on sharing; not again if that happened before the app stopped.
     */
    suspend fun exportOnce(h: TorrentHandle, d: DownloadEntity): DownloadEntity {
        val scratch = files.torrentScratch(id)
        val content = finalPath(h, d)?.let(::File) ?: return d
        // Written in place: announced each time it is finished (a file fetched again after a check too).
        if (!content.startsWith(scratch)) {
            val meta = session.records.storedMeta(id)
            meta?.files?.filter { d.priorityOf(it.index) != FilePriority.SKIP }
                ?.map { meta.locationIn(content.absolutePath, it) }
                ?.let(files::announceFiles)
            return store.update(id) { it.copy(finalPath = content.absolutePath) } ?: d
        }
        // Kept in app storage for a picked folder: copied there once.
        val done = d.finalPath
        if (done != null && !File(done).startsWith(scratch)) {
            // The app was stopped after the new copy was noted, before the old one was taken away.
            replaces?.let { old -> dropReplaced(old, done) }
            return d
        }
        store.update(id) { if (it.status == DownloadStatus.CONNECTING || it.status == DownloadStatus.DOWNLOADING) it.copy(status = DownloadStatus.PUBLISHING) else it }
        // Export the new copy first so a failure (e.g. full disk or revoked grant) never destroys the old copy.
        val published = withContext(Dispatchers.IO) { files.exportTorrent(d, content) }
        // It stays "Saving…" until it goes on sharing or ends: it is finished, not downloading.
        // Both or neither: a pause between them would leave the finished copy noted as an unfinished one.
        return withContext(NonCancellable) {
            val row = store.update(id) { it.copy(finalPath = published.location) }?.also { files.torrentCopyStored(id) }
            // The old one goes only once the new one is noted.
            if (row != null) replaces?.let { old -> dropReplaced(old, published.location) }
            row
        } ?: d
    }

    private suspend fun dropReplaced(old: String, new: String) = withContext(Dispatchers.IO) {
        if (old != new) runCatching { files.deleteTorrentDocument(old) }
        replaces = null
    }

    /**
     * It fetches again after its copy was made in a picked folder (a file asked for since, or
     * damage found): once whole, it is copied out again in place of the old copy.
     */
    suspend fun copyAgain(h: TorrentHandle, d: DownloadEntity): DownloadEntity {
        val copy = d.finalPath?.takeIf { it.startsWith("content://") } ?: return d
        val content = finalPath(h, d)?.takeIf { File(it).startsWith(files.torrentScratch(id)) } ?: return d
        files.torrentCopyStored(id)
        replaces = copy
        return store.update(id) { it.copy(finalPath = content) } ?: d
    }

    /** Where the torrent's files can be opened: in place, or its copy in a picked folder; null while only in app storage. */
    fun contentRoot(h: TorrentHandle, d: DownloadEntity): String? {
        val scratch = files.torrentScratch(id)
        d.finalPath?.let { final -> if (final.startsWith("content://") || !File(final).startsWith(scratch)) return final }
        return h.torrentFile()?.let { finalPath(h, d) }?.takeUnless { File(it).startsWith(scratch) }
    }

    /** Where the torrent's content is in app storage: its one file, or the folder it makes. */
    private fun finalPath(h: TorrentHandle, d: DownloadEntity): String? {
        val info = h.torrentFile()?.takeIf { it.isValid && it.numFiles() > 0 } ?: return d.finalPath
        val first = info.files().filePath(0).replace('\\', '/')
        return File(h.savePath(), if (first.contains('/')) first.substringBefore('/') else first).absolutePath
    }

}
