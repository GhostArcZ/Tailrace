package com.tailrace.app.engine

/** Where a finished file ended up: a content URI (or file path on old Android) and its name. */
data class Published(val location: String, val displayName: String)

/** Deleting a shared file needs the user's consent (the app no longer owns it, e.g. after reinstall). */
class ConsentRequiredException(val request: Any) : Exception("user consent required")

/** The name planned for a finished file ([PartFiles.finalLocation]) went to another one meanwhile: it is planned again. */
class NameTakenException(name: String) : java.io.IOException("$name is taken")

object Publishing {
    const val DOWNLOAD_DIR = "Download"
    const val DEFAULT_FOLDER = "Download"

    /**
     * MediaStore's Downloads collection only accepts paths under `Download/`. A configured
     * relative folder outside it, or with unsafe segments, falls back to `Download` itself.
     * Returns the path with a trailing slash, as RELATIVE_PATH expects.
     */
    fun relativeDownloadPath(folder: String): String {
        val segments = folder.split('/', '\\')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." }
        val safe = segments.isNotEmpty() && segments.none { it == ".." || it.any { c -> c.code < 0x20 || c in "<>:\"|?*" } }
        val parts = if (safe && segments.first().equals(DOWNLOAD_DIR, ignoreCase = true)) {
            listOf(DOWNLOAD_DIR) + segments.drop(1)
        } else {
            DEFAULT_FOLDER.split('/')
        }
        return parts.joinToString("/", postfix = "/")
    }

    /** True for a folder picked with the system folder picker (a SAF tree URI). */
    fun isTreeUri(folder: String): Boolean = folder.startsWith("content://")
}
