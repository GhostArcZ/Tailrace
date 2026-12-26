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

    /** The server answered with an error status. */
    data class HttpError(val code: Int) : ProbeOutcome

    /** A streaming video (an HLS playlist) that can be saved as a file. */
    data class Stream(val info: StreamInfo) : ProbeOutcome

    /** A streaming video that can't be saved: live, protected or in a format the app doesn't handle. */
    data class StreamRefused(val reason: StreamRefusal) : ProbeOutcome
}

/** Asks the server about a link before downloading (HEAD, falling back to a 1-byte range GET). */
interface LinkProber {
    /** [session]: asked as the Browser tab would (user agent, referrer, the WebView's cookies). */
    suspend fun probe(url: String, session: BrowserSession? = null): ProbeOutcome
}
