package com.tailrace.app.engine.http

import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.Links
import com.tailrace.app.engine.stream.StreamAddress
import com.tailrace.app.engine.stream.StreamLoader
import com.tailrace.app.engine.stream.StreamProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

/**
 * Asks the server about a link: HEAD first, then `GET Range: bytes=0-0` when HEAD is refused
 * (any error status, or the connection dropped) or says too little. The GET's answer is the one that counts. Redirects are followed by the client; [ProbeResult.finalUrl] is where they end.
 */
@Singleton
class HttpProber @Inject constructor(
    private val client: OkHttpClient,
    private val loader: StreamLoader = StreamLoader(client),
) : LinkProber {

    override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome {
        val normalized = Links.normalize(url) ?: return ProbeOutcome.InvalidUrl
        return withContext(Dispatchers.IO) {
            try {
                // A playlist link (or one the Browser found to be one, or one whose address hints
                // at it) is looked at as a stream first; if it turns out not to be one, as a file.
                val stream = if (StreamAddress.mightBeStream(normalized) || session?.knownStream == true) probeStream(normalized, session) else null
                stream ?: probeFile(normalized, session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                ProbeOutcome.Unreachable
            } catch (e: IllegalArgumentException) {
                ProbeOutcome.InvalidUrl
            }
        }
    }

    override suspend fun peek(url: String, session: BrowserSession?): ProbeOutcome? {
        val normalized = Links.normalize(url) ?: return ProbeOutcome.InvalidUrl
        val request = try {
            Request.Builder().url(normalized).head().header(ACCEPT_ENCODING, IDENTITY).session(session).build()
        } catch (e: IllegalArgumentException) {
            return ProbeOutcome.InvalidUrl
        }
        return withContext(Dispatchers.IO) {
            try {
                client.executeCancellable(request) { response ->
                    val length = HttpHeaders.contentLengthOf(response)?.takeIf { it > 0 }
                    val ranges = response.header(ACCEPT_RANGES)?.contains("bytes", ignoreCase = true) == true
                    when {
                        response.isSuccessful -> ProbeOutcome.Success(result(response, length, resumable = ranges && length != null))
                        response.code == NOT_FOUND || response.code == GONE -> ProbeOutcome.HttpError(response.code)
                        // Refused, as many do with HEAD: that says nothing of the file.
                        else -> null
                    }
                }
            } catch (e: IOException) {
                // Dropped for asking with HEAD says as little of the file as a refusal.
                if (isUnreachable(e)) ProbeOutcome.Unreachable else null
            }
        }
    }

    /**
     * Whether the server itself couldn't be reached, so asking it another way won't help. Anything
     * else (the connection closed or left silent once it was made) may be its answer to HEAD.
     */
    private fun isUnreachable(e: IOException): Boolean = when (e) {
        is UnknownHostException, is ConnectException, is NoRouteToHostException, is SSLException -> true
        is SocketTimeoutException -> e.message.orEmpty().contains("connect", ignoreCase = true)
        else -> false
    }

    private suspend fun probeFile(url: String, session: BrowserSession?): ProbeOutcome {
        // A server that never answers HEAD would hold the link up for as long as reading may take.
        val outcome = withTimeoutOrNull(HEAD_MS) { probeHead(url, session) } ?: probeRangeGet(url, session)
        // A link without a telling address, but served as a playlist.
        if (outcome is ProbeOutcome.Success && StreamAddress.isStreamType(outcome.result.mimeType)) {
            probeStream(outcome.result.finalUrl, session)?.let { return it }
        }
        return outcome
    }

    /** Null when the link isn't a playlist after all. */
    private suspend fun probeStream(url: String, session: BrowserSession?): ProbeOutcome? = when (val s = loader.probe(url, session)) {
        is StreamProbe.Success -> ProbeOutcome.Stream(s.info)
        is StreamProbe.Refused -> ProbeOutcome.StreamRefused(s.reason)
        is StreamProbe.HttpError -> ProbeOutcome.HttpError(s.code)
        StreamProbe.Unreachable -> ProbeOutcome.Unreachable
        StreamProbe.NotAStream -> null
    }

    /** Null when HEAD isn't good enough and the GET fallback should run. */
    private suspend fun probeHead(url: String, session: BrowserSession?): ProbeOutcome? {
        val request = Request.Builder().url(url).head().header(ACCEPT_ENCODING, IDENTITY).session(session).build()
        // Cancellable: a download removed while its link is being checked stops at once.
        return try {
            client.executeCancellable(request) { headAnswer(it) }
        } catch (e: IOException) {
            // Some servers close the connection on a HEAD, or never answer it.
            if (isUnreachable(e)) throw e
            null
        }
    }

    private fun headAnswer(response: Response): ProbeOutcome? {
        val length = HttpHeaders.contentLengthOf(response)
        val ranges = response.header(ACCEPT_RANGES)?.contains("bytes", ignoreCase = true) == true
        // Any refusal is asked again with a GET: links signed for GET only (S3, CloudFront)
        // turn HEAD away with 403, and some servers answer HEAD with 404 or 405.
        // A length of 0 is as often a server that leaves the size out of HEAD answers as an
        // empty file: the GET tells which.
        return if (!response.isSuccessful || length == null || length == 0L || !ranges) {
            null
        } else {
            ProbeOutcome.Success(result(response, length, resumable = true))
        }
    }

    private suspend fun probeRangeGet(url: String, session: BrowserSession?): ProbeOutcome {
        val request = Request.Builder().url(url)
            .header(ACCEPT_ENCODING, IDENTITY)
            .header(RANGE, HttpHeaders.rangeHeader(0, 0))
            .session(session)
            .build()
        return client.executeCancellable(request) { response ->
            when (response.code) {
                PARTIAL_CONTENT -> {
                    val total = HttpHeaders.parseContentRange(response.header(CONTENT_RANGE))?.total
                    ProbeOutcome.Success(result(response, total, resumable = total != null))
                }
                OK -> ProbeOutcome.Success(result(response, HttpHeaders.contentLengthOf(response), resumable = false))
                RANGE_NOT_SATISFIABLE -> {
                    val total = HttpHeaders.parseUnsatisfiedTotal(response.header(CONTENT_RANGE))
                    if (total == 0L) ProbeOutcome.Success(result(response, 0L, resumable = true)) else ProbeOutcome.HttpError(response.code)
                }
                else -> ProbeOutcome.HttpError(response.code, HttpHeaders.retryAfterOf(response))
            }
        }
    }

    private fun result(response: Response, totalBytes: Long?, resumable: Boolean): ProbeResult {
        val finalUrl = response.request.url.toString()
        val mime = response.header(CONTENT_TYPE)?.substringBefore(';')?.trim()?.lowercase()
            ?.takeIf { it.isNotEmpty() }
        val serverName = HttpHeaders.fileNameFromContentDisposition(response.header(CONTENT_DISPOSITION))
        val published = serverName ?: HttpHeaders.sanitizeFileName(Links.fileNameFrom(finalUrl)).ifBlank { FALLBACK_NAME }
        val name = if (serverName != null) FileExtensions.complete(published, mime) else FileExtensions.completeFromLink(published, mime)
        return ProbeResult(
            finalUrl = finalUrl,
            fileName = name,
            category = FileCategory.of(mime, name),
            mimeType = mime,
            totalBytes = totalBytes,
            resumable = resumable,
            etag = response.header(ETAG),
            lastModified = response.header(LAST_MODIFIED),
            nameFromServer = serverName != null,
            publishedName = published,
        )
    }

    companion object {
        /** How long a server has to answer HEAD before it is asked with a GET instead. */
        private const val HEAD_MS = 6_000L

        const val ACCEPT_ENCODING = "Accept-Encoding"
        /** Byte ranges must refer to the raw entity; transparent gzip would break them. */
        const val IDENTITY = "identity"
        const val RANGE = "Range"
        const val IF_RANGE = "If-Range"
        const val CONTENT_RANGE = "Content-Range"
        private const val ACCEPT_RANGES = "Accept-Ranges"
        private const val CONTENT_TYPE = "Content-Type"
        private const val CONTENT_DISPOSITION = "Content-Disposition"
        private const val ETAG = "ETag"
        private const val LAST_MODIFIED = "Last-Modified"
        private const val OK = 200
        private const val PARTIAL_CONTENT = 206
        private const val RANGE_NOT_SATISFIABLE = 416
        private const val NOT_FOUND = 404
        private const val GONE = 410
        private const val FALLBACK_NAME = "download"
    }
}
