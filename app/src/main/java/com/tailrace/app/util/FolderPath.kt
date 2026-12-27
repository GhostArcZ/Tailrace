package com.tailrace.app.util

import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.tailrace.app.engine.Publishing
import java.io.File

/** The phone's own storage, "/storage/emulated/0". Asked for once: Android looks it up in another process each time. */
private val phoneStorage: String by lazy { Environment.getExternalStorageDirectory()?.path ?: "/storage/emulated/0" }

/**
 * The whole path of a folder downloads are saved to: "Download/Tailrace" is
 * "/storage/emulated/0/Download/Tailrace", and a folder picked with the system's folder picker is
 * where it is on the phone or the SD card. One that has no path (a cloud app's) keeps its own name.
 */
fun folderPath(folder: String, storage: String = phoneStorage): String {
    if (!Publishing.isTreeUri(folder)) return "$storage/${Publishing.relativeDownloadPath(folder).trimEnd('/')}"
    val uri = folder.toUri()
    val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return folder
    return documentPath(uri.authority, id, storage) ?: id.substringAfter(':').trim('/').ifEmpty { id }
}

/**
 * The whole path of the folder a download is in: its finished file's own folder ([finalPath]) or
 * that of the file being made ([partPath]), which Sort into folders may have put in a folder inside
 * [folder]; [folder] itself until there is one.
 */
fun savedPath(folder: String, finalPath: String?, partPath: String? = null, storage: String = phoneStorage): String {
    val base = folderPath(folder, storage)
    fun inside(path: String) = path == base || path.startsWith("$base/")
    // On its way to a picked folder, or while it is made, a file may be in the app's own storage:
    // that isn't where it is saved to.
    val waiting = Publishing.isTreeUri(folder) && finalPath?.startsWith("/") == true && !inside(File(finalPath).path)
    if (!waiting) finalPath?.let { fileFolder(it, storage) }?.let { return it }
    return partPath?.let { fileFolder(it, storage) }?.takeIf(::inside) ?: base
}

/** The folder the file at [location] (a path or a document) is in, or null when it can't be told. */
private fun fileFolder(location: String, storage: String): String? {
    if (location.startsWith("/")) return File(location).parent
    val uri = location.toUri()
    val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
    return documentPath(uri.authority, id, storage)?.let { File(it).parent }
}

/** The path the document [id] of the device's storage has; null for one of another app's. */
internal fun documentPath(authority: String?, id: String, storage: String): String? {
    val path = id.substringAfter(':').trim('/')
    fun within(root: String) = if (path.isEmpty()) root else "$root/$path"
    return when (authority) {
        "com.android.externalstorage.documents" -> when (val volume = id.substringBefore(':', "")) {
            "" -> null
            "primary" -> within(storage)
            // Some devices' "Documents" root.
            "home" -> within("$storage/${Environment.DIRECTORY_DOCUMENTS ?: "Documents"}")
            // A removable volume (an SD card, a USB drive), by its id.
            else -> within("/storage/$volume")
        }
        "com.android.providers.downloads.documents" -> when {
            id.startsWith("raw:/") -> "/$path"
            id == "downloads" -> "$storage/${Publishing.DOWNLOAD_DIR}"
            else -> null
        }
        else -> null
    }
}
