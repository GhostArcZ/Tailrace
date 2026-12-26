package com.tailrace.app.engine.http

/**
 * Gives a file whose name doesn't say what it is the extension of its content type, so that the
 * phone knows which app opens it: `/reports/42` served as `application/pdf` is saved as `42.pdf`.
 */
object FileExtensions {
    /**
     * Types that say what a file is. A generic one names nothing and is left out: `application/octet-stream`,
     * and `text/plain`, which servers also give `Makefile`, `SHA256SUMS` and the source of a script.
     */
    private val byType = mapOf(
        "application/pdf" to "pdf",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/x-7z-compressed" to "7z",
        "application/vnd.rar" to "rar",
        "application/x-rar-compressed" to "rar",
        "application/gzip" to "gz",
        "application/x-gzip" to "gz",
        "application/x-tar" to "tar",
        "application/x-bzip2" to "bz2",
        "application/x-xz" to "xz",
        "application/zstd" to "zst",
        "application/x-iso9660-image" to "iso",
        "application/vnd.android.package-archive" to "apk",
        "application/x-bittorrent" to "torrent",
        "application/epub+zip" to "epub",
        "application/json" to "json",
        "application/xml" to "xml",
        "application/rtf" to "rtf",
        "application/msword" to "doc",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/vnd.oasis.opendocument.text" to "odt",
        "application/vnd.oasis.opendocument.spreadsheet" to "ods",
        "application/vnd.oasis.opendocument.presentation" to "odp",
        "text/html" to "html",
        "text/csv" to "csv",
        "text/xml" to "xml",
        "text/markdown" to "md",
        "text/vtt" to "vtt",
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/gif" to "gif",
        "image/webp" to "webp",
        "image/avif" to "avif",
        "image/heic" to "heic",
        "image/bmp" to "bmp",
        "image/svg+xml" to "svg",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/aac" to "aac",
        "audio/flac" to "flac",
        "audio/x-flac" to "flac",
        "audio/ogg" to "ogg",
        "audio/opus" to "opus",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "video/mp4" to "mp4",
        "video/webm" to "webm",
        "video/x-matroska" to "mkv",
        "video/quicktime" to "mov",
        "video/x-msvideo" to "avi",
        "video/3gpp" to "3gp",
        "video/mp2t" to "ts",
    )

    /** What a link ends in when a program on the server answers it: the program's name, not the file's. */
    private val scripts = setOf("php", "asp", "aspx", "ashx", "jsp", "cgi", "do", "action")

    /** Extensions a number can follow: a volume of a split archive (`movie.7z.001`), a library's version (`libz.so.1`). */
    private val numbered = byType.values.toSet() + "so"

    /** [name], with the extension of [mimeType] when it has none of its own. */
    fun complete(name: String, mimeType: String?): String {
        val extension = byType[mimeType] ?: return name
        return if (hasExtension(name)) name else "$name.$extension"
    }

    /**
     * [complete] for a name taken from a link, where `download.php` served as a PDF is
     * `download.pdf`. A script that answers with a page keeps its name: the page is what it is.
     */
    fun completeFromLink(name: String, mimeType: String?): String {
        val extension = byType[mimeType] ?: return name
        val isScript = name.substringAfterLast('.', "").lowercase() in scripts
        return if (isScript && extension != "html") name.substringBeforeLast('.') + ".$extension" else complete(name, mimeType)
    }

    /** "report.pdf" and "movie.7z.001" have one; "report", ".config" and "release-1.2" (a version) don't. */
    private fun hasExtension(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        val extension = name.substring(dot + 1)
        if (dot <= 0 || extension.length !in 1..MAX_LENGTH || !extension.all { it.isLetterOrDigit() }) return false
        if (!extension.all { it.isDigit() }) return true
        val before = name.split('.').drop(1).lastOrNull { part -> !part.all { it.isDigit() } }
        return before?.lowercase() in numbered
    }

    private const val MAX_LENGTH = 10
}
