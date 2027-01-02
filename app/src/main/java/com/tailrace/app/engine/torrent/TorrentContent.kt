package com.tailrace.app.engine.torrent

import android.util.Log
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.engine.FileRemoval
import com.tailrace.app.engine.PartFiles
import java.io.File

private const val TAG = "TorrentContent"

/** Moves [names] (those that are there) from one folder to another. All or nothing: false when one failed, with what went already moved back. */
internal fun moveEntries(names: List<String>, from: File, to: File): Boolean {
    val done = ArrayList<Pair<File, File>>()
    for (source in names.map { File(from, it) }.filter { it.exists() }) {
        val dest = File(to, source.name)
        if (!moveEntry(source, dest)) {
            Log.w(TAG, "${source.path} to ${dest.path} failed, moving back")
            done.asReversed().forEach { (s, t) -> moveEntry(t, s) }
            return false
        }
        done += source to dest
    }
    return true
}

/** A file or folder renamed to [dest], or (another volume) copied and then deleted; a failed copy leaves nothing at [dest]. */
private fun moveEntry(source: File, dest: File): Boolean {
    if (source.renameTo(dest)) return true
    return runCatching {
        if (!source.copyRecursively(dest, overwrite = false)) error("copy failed")
        if (!source.deleteRecursively()) Log.w(TAG, "left behind: ${source.path}")
    }.onFailure {
        Log.w(TAG, "moving ${source.path} to ${dest.path}", it)
        dest.deleteRecursively()
    }.isSuccess
}

/**
 * Deletes what a torrent kept in app storage (always: it is the download's own) and, when
 * [filesToo], its files where they were written or copied: its own files by its list (and its
 * part file of skipped pieces), then the folders they leave empty, or the document made for it
 * in a picked folder. A folder of the same name that held other files keeps them. Without its
 * list (one that came with a backup) its files can't be told from others: they stay.
 */
internal fun PartFiles.deleteTorrentContent(records: TorrentRecords?, d: DownloadEntity, filesToo: Boolean): FileRemoval {
    val scratch = torrentScratch(d.id)
    scratch.deleteRecursively()
    if (!filesToo) return FileRemoval.DELETED
    val final = d.finalPath
    if (final != null && final.startsWith("content://")) {
        deleteTorrentDocument(final)
        return FileRemoval.DELETED
    }
    val meta = records?.storedMeta(d.id)
        ?: return if (final != null && File(final).exists()) FileRemoval.LEFT_ON_DEVICE else FileRemoval.DELETED
    if (final != null && !File(final).startsWith(scratch)) {
        val root = File(final)
        val parent = root.parent ?: return FileRemoval.LEFT_ON_DEVICE
        deleteTorrentFiles(parent, meta.files.map { f -> if (meta.rootIsFolder) "${root.name}/${f.path}" else root.name } + meta.partsFile)
        removeOwnTorrentDir(File(parent), meta.root)
    } else {
        // Not finished: in the folder it is being written in.
        val dir = d.partLocation?.takeIf { !File(it).startsWith(scratch) } ?: return FileRemoval.DELETED
        // Its folder isn't settled yet, so nothing was written there: what has its files' names is the user's.
        if (records.isFolderUndecided(d.id)) return FileRemoval.DELETED
        // Those that were there before it started are the user's: cancelling it leaves them.
        deleteTorrentFiles(dir, meta.allOnDisk() - records.existingBefore(d.id))
        removeOwnTorrentDir(File(dir), meta.root)
    }
    return FileRemoval.DELETED
}
