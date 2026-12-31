package com.tailrace.app.engine.stream

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.http.HttpHeaders
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.http.executeCancellable
import com.tailrace.app.engine.http.streamSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream

/**
 * A manifest's text, and the address it was served from (after redirects), which its links resolve
 * against. [tooLarge]: it was bigger than the app reads, so [text] is null.
 */
class FetchedManifest(val code: Int, val finalUrl: String, val text: String?, val tooLarge: Boolean = false) {
    /** It as an HLS playlist and as a DASH manifest, null when it is none; worked out once, as long ones take a while. */
    val hls: HlsPlaylist? by lazy { HlsParser.parse(text.orEmpty(), finalUrl) }
    val dash: DashManifest? by lazy { DashParser.parse(text.orEmpty(), finalUrl) }
}

/** Where a master playlist's own playlists are read from: the network, or what was read of them already (see [ManifestReads]). */
fun interface ManifestSource {
    /** Throws as [ManifestFetcher.fetch] does. */
    suspend fun read(url: String): FetchedManifest
}

/** Reads each playlist once, however often it is asked for, and several at a time when told [ahead]. In [scope], from one coroutine. */
internal class ManifestReads(private val scope: CoroutineScope, private val source: ManifestSource) : ManifestSource {
    private val reads = LinkedHashMap<String, Deferred<FetchedManifest>>()
    private val places = Semaphore(AT_ONCE)

    override suspend fun read(url: String): FetchedManifest = start(url).await()

    /** They will be asked for: read from now on. */
    fun ahead(urls: Collection<String>) = urls.forEach { start(it) }

    /** What has been read so far, by address. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun done(): Map<String, FetchedManifest> = reads.filterValues { it.isCompleted && it.getCompletionExceptionOrNull() == null }.mapValues { it.value.getCompleted() }

    private fun start(url: String): Deferred<FetchedManifest> = reads.getOrPut(url) { scope.async { places.withPermit { source.read(url) } } }

    private companion object {
        /** What a browser asks of one server at once. */
        const val AT_ONCE = 6
    }
}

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

    /** The whole text, or null when it is longer than [max] bytes. Of something else than a manifest, only its start. */
    private fun readCapped(stream: InputStream, max: Int): String? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var looked = false
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > max) return null
            if (!looked && out.size() >= SURE_BYTES) {
                looked = true
                val start = out.toString(Charsets.UTF_8.name())
                // A video, say: there is no use in the megabytes that follow.
                if (!HlsParser.looksLikePlaylist(start) && !start.trimStart('\uFEFF', ' ', '\t', '\r', '\n').let { it.isEmpty() || it.startsWith("<") }) return start
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val MAX_BYTES = 16 * 1024 * 1024

        /** So much of a file tells whether it can be a manifest. */
        private const val SURE_BYTES = 1024
    }
}
