package com.tailrace.app.engine.android

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Hands out, read only, the files of torrents kept in app storage (for a picked folder libtorrent
 * can't write in), so another app can open one before it is copied out, finished or not. Not
 * exported: an app only reads what it was given with a grant. Nothing outside that folder.
 */
class TorrentDataProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun root(context: Context): File = AndroidPartFiles.torrentsRoot(context).canonicalFile

    /** The file [uri] names, when it is one inside the torrents' folder. */
    private fun fileOf(uri: Uri): File? {
        val context = context ?: return null
        val segments = uri.pathSegments.takeIf { it.isNotEmpty() } ?: return null
        // A decoded piece can hold a slash of its own. libtorrent keeps pieces of skipped files in ".<hash>.parts".
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it.any { c -> c == '/' || c == '\\' || c == '\u0000' } }) return null
        if (segments.last().let { it.startsWith(".") && it.endsWith(".parts") }) return null
        val root = root(context)
        val file = runCatching { File(root, segments.joinToString("/")).canonicalFile }.getOrNull() ?: return null
        return file.takeIf { it != root && it.startsWith(root) && it.isFile }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        val file = fileOf(uri) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = fileOf(uri)?.let { AndroidPartFiles.mimeTypeOf(it.name, null) }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val file = fileOf(uri) ?: return null
        // Every column asked for, in its place: one that isn't known has nothing in it.
        val columns = projection?.map { it }?.toTypedArray() ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(
                columns.map {
                    when (it) {
                        OpenableColumns.DISPLAY_NAME -> file.name
                        OpenableColumns.SIZE -> file.length()
                        else -> null
                    }
                },
            )
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        /** [file]'s URI, when it is inside the torrents' folder in app storage; else null. */
        fun uriFor(context: Context, file: File): Uri? {
            val root = AndroidPartFiles.torrentsRoot(context).canonicalFile
            val target = runCatching { file.canonicalFile }.getOrNull() ?: return null
            if (target == root || !target.startsWith(root)) return null
            val builder = Uri.Builder().scheme("content").authority("${context.packageName}.torrentdata")
            target.relativeTo(root).invariantSeparatorsPath.split('/').forEach { builder.appendPath(it) }
            return builder.build()
        }
    }
}
