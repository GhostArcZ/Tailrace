package com.tailrace.app.engine

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/** Where an archive's files go: a folder (on the device, or a picked one) and the folders inside it. */
interface ExtractTarget {
    /** A new file at [path] (folders first, then the name), its folders made as needed. */
    fun file(path: List<String>): OutputStream

    /** Something went wrong: what was written so far goes. */
    fun discard()
}

/**
 * Unpacks a ZIP archive into an [ExtractTarget], refusing what an archive from the web can use
 * against the phone: an entry whose path climbs out of the folder ("../", an absolute path), more
 * than [maxBytes] unpacked (a small archive that grows without end), more than [maxEntries] files.
 */
object ZipExtractor {
    data class Result(val files: Int, val bytes: Long)

    class Refused(message: String) : IOException(message)

    fun extract(
        input: InputStream,
        target: ExtractTarget,
        maxBytes: Long,
        maxEntries: Int = MAX_ENTRIES,
        /** Throws to stop (a cancelled coroutine); called between reads. */
        checkCancelled: () -> Unit = {},
    ): Result {
        var files = 0
        var bytes = 0L
        try {
            ZipInputStream(input.buffered()).use { zip ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    checkCancelled()
                    if (entry.isDirectory) continue
                    val path = safePath(entry.name) ?: throw Refused("An entry leaves the folder: ${entry.name}")
                    if (++files > maxEntries) throw Refused("More than $maxEntries files")
                    target.file(path).use { out ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            bytes += n
                            if (bytes > maxBytes) throw Refused("It unpacks to more than $maxBytes bytes")
                            out.write(buffer, 0, n)
                            checkCancelled()
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            runCatching { target.discard() }
            throw e
        }
        return Result(files, bytes)
    }

    /** The entry's folders and name, or null when it would land outside the folder. */
    fun safePath(name: String): List<String>? {
        if (name.startsWith("/") || name.startsWith("\\") || Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(name)) return null
        val parts = name.split('/', '\\').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.map { part -> part.map { c -> if (c.code < 0x20 || c in "<>:\"|?*") '_' else c }.joinToString("") }
    }

    /** The folder an archive is unpacked into: its name without ".zip". */
    fun folderName(archiveName: String): String =
        (if (archiveName.endsWith(".zip", ignoreCase = true)) archiveName.dropLast(4) else archiveName).ifBlank { "archive" }

    private const val BUFFER_BYTES = 64 * 1024
    private const val MAX_ENTRIES = 20_000
}

/** What happens when a download is done, by the user's settings (Settings → When a download finishes). */
fun interface CompletionActions {
    suspend fun onCompleted(download: com.tailrace.app.data.db.DownloadEntity)
}
