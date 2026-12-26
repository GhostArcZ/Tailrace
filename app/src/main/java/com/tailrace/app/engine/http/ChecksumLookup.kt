package com.tailrace.app.engine.http

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.engine.hash.HashInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** A checksum published next to a file ("file.iso.sha256"), for the user to check the download against. */
data class FoundChecksum(val algorithm: HashAlgorithm, val hex: String, val url: String)

/**
 * Looks for the checksum files sites put beside a download: `<link>.sha256`, `.sha512`, `.sha1`,
 * `.md5`. Such a file holds the bare hash or `sha256sum` lines ("<hash>  <name>"), where the line
 * naming the file counts. Each try is small and quick; nothing found is the usual answer.
 */
@Singleton
class ChecksumLookup @Inject constructor(client: OkHttpClient) {
    private val quick = client.newBuilder().callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS).build()

    suspend fun find(fileUrl: String, fileName: String, session: BrowserSession?): FoundChecksum? = withContext(Dispatchers.IO) {
        val base = fileUrl.toHttpUrlOrNull() ?: return@withContext null
        val last = base.pathSegments.lastOrNull()?.takeIf { it.isNotBlank() } ?: return@withContext null
        for ((suffix, algorithm) in SIDE_FILES) {
            // Without the query: a signed link's token is for the file, not for its checksum.
            val url = base.newBuilder().setPathSegment(base.pathSize - 1, last + suffix).query(null).fragment(null).build()
            val text = try {
                fetchSmall(Request.Builder().url(url).session(session).build())
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                null
            } ?: continue
            parse(text, fileName, algorithm)?.let { return@withContext FoundChecksum(algorithm, it, url.toString()) }
        }
        null
    }

    private suspend fun fetchSmall(request: Request): String? = quick.executeCancellable(request) { response ->
        if (response.code != OK) return@executeCancellable null
        // A page sent instead (a site's own "not found" page with 200) is longer than any checksum file worth reading.
        val source = response.body.source()
        if (source.request(MAX_BYTES + 1L)) return@executeCancellable null
        source.buffer.readUtf8()
    }

    companion object {
        private const val OK = 200
        private const val MAX_BYTES = 8 * 1024
        private const val CALL_TIMEOUT_S = 6L
        private val SIDE_FILES = listOf(
            ".sha256" to HashAlgorithm.SHA256,
            ".sha512" to HashAlgorithm.SHA512,
            ".sha1" to HashAlgorithm.SHA1,
            ".md5" to HashAlgorithm.MD5,
        )

        /** The hash for [fileName] in a checksum file's [text], or the only hash it has; null when neither. */
        fun parse(text: String, fileName: String, algorithm: HashAlgorithm): String? {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            fun valid(line: String) = (HashInput.check(line, algorithm) as? HashInput.Check.Valid)?.hex
            // The line that names this very file: "disk.iso" is not "mydisk.iso" or "disk.iso.torrent".
            lines.firstOrNull { line -> nameIn(line)?.let { it == fileName || it.substringAfterLast('/') == fileName } == true && valid(line) != null }
                ?.let { return valid(it) }
            return lines.mapNotNull(::valid).singleOrNull().takeIf { lines.size == 1 }
        }

        private val GNU_LINE = Regex("""^[0-9A-Fa-f]+\s[ *]?(.+)$""")
        private val BSD_LINE = Regex("""^[A-Za-z0-9-]+\s*\((.+)\)\s*=\s*[0-9A-Fa-f]+$""")

        /** The file a checksum line is about: "<hash>  <name>", "<hash> *<name>" or "SHA256 (<name>) = <hash>". */
        private fun nameIn(line: String): String? =
            (BSD_LINE.find(line) ?: GNU_LINE.find(line))?.groupValues?.get(1)?.trim()
    }
}
