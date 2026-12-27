package com.tailrace.app.data.repository

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamRefusal

data class ProbeResult(
    val finalUrl: String,
    val fileName: String,
    val category: FileCategory,
    val mimeType: String?,
    val totalBytes: Long?,
    val resumable: Boolean,
    val etag: String?,
    val lastModified: String?,
    /** The server named the file (`Content-Disposition`): a better name than one made from the link or the page. */
    val nameFromServer: Boolean = false,
    /** The name the site itself uses, before an extension was added to it: a checksum file lists this one. */
    val publishedName: String = fileName,
)

sealed interface ProbeOutcome {
    data class Success(val result: ProbeResult) : ProbeOutcome
    data object InvalidUrl : ProbeOutcome
    data object Unreachable : ProbeOutcome

    /** The server answered with an error status, and may say in how many seconds to ask again. */
    data class HttpError(val code: Int, val retryAfterSeconds: Long? = null) : ProbeOutcome

    /** A streaming video (an HLS playlist) that can be saved as a file. */
    data class Stream(val info: StreamInfo) : ProbeOutcome

    /** A streaming video that can't be saved: live, protected or in a format the app doesn't handle. */
    data class StreamRefused(val reason: StreamRefusal) : ProbeOutcome
}

/** Asks the server about a link before downloading (HEAD, falling back to a 1-byte range GET). */
interface LinkProber {
    /** [session]: asked as the Browser tab would (user agent, referrer, the WebView's cookies). */
    suspend fun probe(url: String, session: BrowserSession? = null): ProbeOutcome

    /**
     * As [probe], but without asking for any of the file: some links work only once, and it is for the
     * user to use them. Null when the server doesn't say what is there that way.
     */
    suspend fun peek(url: String, session: BrowserSession? = null): ProbeOutcome? = probe(url, session)
}

/** A page to read rather than a file, unless the server says that it is one to save. */
fun ProbeResult.isWebPage(): Boolean = !nameFromServer && WebPages.isType(mimeType)

object WebPages {
    private val types = setOf("text/html", "application/xhtml+xml")
    private val names = setOf("html", "htm", "xhtml", "xht", "shtml", "php", "asp", "aspx", "jsp")

    fun isType(mime: String?): Boolean = mime?.substringBefore(';')?.trim()?.lowercase() in types

    /** Whether a file asked for as [fileName], said to be [mime] then (null: not known), can be a page. */
    fun mayBe(fileName: String, mime: String?): Boolean =
        isType(mime) || fileName.substringAfterLast('.', "").lowercase().let { it in names || (it.isEmpty() && mime == null) }
}
