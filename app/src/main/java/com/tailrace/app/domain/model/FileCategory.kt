package com.tailrace.app.domain.model

enum class FileCategory {
    VIDEO, AUDIO, IMAGE, DOCUMENT, ARCHIVE, APP, OTHER;

    companion object {
        private val byExtension = mapOf(
            VIDEO to setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts"),
            AUDIO to setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav"),
            IMAGE to setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "avif", "svg", "bmp"),
            DOCUMENT to setOf("pdf", "doc", "docx", "odt", "txt", "rtf", "xls", "xlsx", "ppt", "pptx", "epub", "csv", "md"),
            ARCHIVE to setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso"),
            APP to setOf("apk", "apks", "xapk", "aab"),
        )

        /** Picks a category from the MIME type, falling back to the file extension. */
        fun of(mimeType: String?, fileName: String): FileCategory {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val mime = mimeType?.substringBefore(';')?.trim()?.lowercase()
            when {
                mime == null || mime == "application/octet-stream" -> Unit
                mime.startsWith("video/") -> return VIDEO
                mime.startsWith("audio/") -> return AUDIO
                mime.startsWith("image/") -> return IMAGE
                mime == "application/vnd.android.package-archive" -> return APP
                mime == "application/pdf" || mime.startsWith("text/") ||
                    mime.contains("document") || mime.contains("msword") ||
                    mime == "application/epub+zip" ||
                    mime.contains("spreadsheet") || mime.contains("presentation") -> return DOCUMENT
                mime.contains("zip") || mime.contains("compressed") || mime.contains("tar") ||
                    mime.contains("x-7z") || mime.contains("rar") ->
                    // Office files, EPUBs and APKs are ZIPs inside, and some servers say only that.
                    return listOf(DOCUMENT, APP).firstOrNull { ext in byExtension.getValue(it) } ?: ARCHIVE
            }
            return byExtension.entries.firstOrNull { ext in it.value }?.key ?: OTHER
        }
    }
}
