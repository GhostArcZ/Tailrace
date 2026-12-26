package com.tailrace.app.engine.stream

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.http.HttpHeaders
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.http.executeCancellable
import com.tailrace.app.engine.http.streamSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream

/**
 * A manifest's text, and the address it was served from (after redirects), which its links resolve
 * against. [tooLarge]: it was bigger than the app reads, so [text] is null.
 */
class FetchedManifest(val code: Int, val finalUrl: String, val text: String?, val tooLarge: Boolean = false)

/** Reads a manifest from the network, as the browser that found it would ask. */
class ManifestFetcher(private val client: OkHttpClient) {
    suspend fun fetch(url: String, session: BrowserSession?): FetchedManifest = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url.substringBefore('#')).streamSession(session).build()
        // A pause or a delete while the server takes its time must not wait for it.
        client.executeCancellable(request) { response ->
            val text = if (response.isSuccessful) readCapped(response.body.byteStream(), MAX_BYTES) else null
            // Cut short, a playlist would lose its end marker and pass for a live stream.
            val tooLarge = response.isSuccessful && text == null
            FetchedManifest(response.code, response.request.url.toString(), text, tooLarge)
        }
    }

    /**
     * How big the file at [url] is, asked with HEAD, as the browser that found it would ask. Null
     * when the server doesn't say, refuses HEAD or fails: it is only ever a hint.
     */
    suspend fun contentLength(url: String, session: BrowserSession?): Long? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url.substringBefore('#')).head().streamSession(session).build()
        try {
            client.executeCancellable(request) { response ->
                if (response.isSuccessful) response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } else null
            }
        } catch (e: java.io.IOException) {
            null
        }
    }

    /**
     * How big the file at [url] is when the server hands out pieces of it, asked for with its first
     * byte. Null when it doesn't. Throws when there is no telling now, so that it can be asked again.
     */
    suspend fun rangedLength(url: String, session: BrowserSession?): Long? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url.substringBefore('#'))
            .header(HttpProber.ACCEPT_ENCODING, HttpProber.IDENTITY)
            .header(HttpProber.RANGE, HttpHeaders.rangeHeader(0, 0))
            .streamSession(session)
            .build()
        client.executeCancellable(request) { response ->
            when (response.code) {
                206 -> response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.takeIf { it > 0 }
                // Everything from the start, an empty file, or no such request: no pieces.
                in 200..299, 400, 405, 416, 501 -> null
                else -> throw StreamException.Status(response.code)
            }
        }
    }

    /** The whole text, or null when it is longer than [max] bytes. */
    private fun readCapped(stream: InputStream, max: Int): String? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > max) return null
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val MAX_BYTES = 16 * 1024 * 1024
    }
}
