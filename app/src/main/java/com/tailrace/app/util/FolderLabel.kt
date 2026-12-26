package com.tailrace.app.util

import androidx.core.net.toUri
import android.provider.DocumentsContract

/** What [folderLabel] calls the phone's own storage; the screens show it in their language (`folderText`). */
const val INTERNAL_STORAGE = "Internal storage"

/** "Download/Tailrace" → "Download / Tailrace"; SAF tree URIs show their path on the volume. */
fun folderLabel(folder: String): String {
    if (folder.startsWith("content://")) {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(folder.toUri()) }.getOrNull()
        if (docId != null) return folderLabelFromDocId(docId) ?: folder
        return folder
    }
    return folder.trim('/').split('/').filter { it.isNotBlank() }.joinToString(" / ")
}

internal fun folderLabelFromDocId(docId: String): String? {
    val volume = docId.substringBefore(':', "")
    val rel = docId.substringAfter(':', "").trim('/').split('/').filter { it.isNotBlank() }.joinToString(" / ")
    if (rel.isNotEmpty()) return rel
    if (volume.equals("primary", ignoreCase = true) || volume.equals("home", ignoreCase = true)) return INTERNAL_STORAGE
    return volume.ifBlank { null }
}
