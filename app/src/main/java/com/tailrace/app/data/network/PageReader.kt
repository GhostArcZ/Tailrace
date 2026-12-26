package com.tailrace.app.data.network

import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.di.BrowserProxy
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.http.VideoHeader
import com.tailrace.app.engine.http.executeCancellable
import com.tailrace.app.engine.http.session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** What the Browser reads for itself about a page's videos, beside the page. */
interface PageReader {
    /** How long the video file at [url] is and its size, from its first bytes; null when they don't say, or not soon. */
    suspend fun facts(url: String, session: BrowserSession, file: ProbeResult): VideoHeader.Facts?

    /** The page at [url] as the server sends it now; null when it can't be had. */
    suspend fun text(url: String, session: BrowserSession): String?

    /** Reads nothing. */
    object None : PageReader {
        override suspend fun facts(url: String, session: BrowserSession, file: ProbeResult) = null
        override suspend fun text(url: String, session: BrowserSession) = null
    }
}

/** Asks as the page would (its cookies and referrer), through the Browser's proxy, and reads no more than it needs. */
@Singleton
class HttpPageReader @Inject constructor(@BrowserProxy private val client: OkHttpClient) : PageReader {
    override suspend fun facts(url: String, session: BrowserSession, file: ProbeResult): VideoHeader.Facts? = quietly(FACTS_MS) {
        val start = VideoHeader.read(part(url, session, 0) ?: return@quietly null)
        // The description is at the file's end: that part of it, where the server gives parts.
        val next = start.next?.takeIf { file.resumable && it < (file.totalBytes ?: 0) }
        if (next == null) start.facts else part(url, session, next)?.let(VideoHeader::read)?.facts
    }

    private suspend fun part(url: String, session: BrowserSession, from: Long): ByteArray? {
        val request = Request.Builder().url(url).session(session)
            .header(HttpProber.ACCEPT_ENCODING, HttpProber.IDENTITY)
            .header(HttpProber.RANGE, "bytes=$from-${from + PART - 1}")
            .build()
        return client.executeCancellable(request) { response ->
            // A server that gives no parts sends the whole file: its start will do, anything later won't.
            if (response.code != PARTIAL && (response.code != OK || from > 0)) null else response.start(PART)
        }
    }

    override suspend fun text(url: String, session: BrowserSession): String? = quietly(TEXT_MS) {
        client.executeCancellable(Request.Builder().url(url).session(session).header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5").build()) { response ->
            val type = response.header("Content-Type").orEmpty()
            if (!response.isSuccessful || !(type.isEmpty() || "html" in type || "xml" in type)) null else String(response.start(TEXT), Charsets.UTF_8)
        }
    }

    private fun Response.start(most: Long): ByteArray {
        val read = Buffer()
        val source = body.source()
        while (read.size < most && source.read(read, most - read.size) >= 0) Unit
        return read.readByteArray()
    }

    private suspend fun <T : Any> quietly(withinMs: Long, block: suspend () -> T?): T? = withTimeoutOrNull(withinMs) {
        withContext(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    private companion object {
        const val PART = 16L * 1024
        const val TEXT = 3L * 1024 * 1024
        const val FACTS_MS = 4_000L
        const val TEXT_MS = 10_000L
        const val OK = 200
        const val PARTIAL = 206
    }
}
