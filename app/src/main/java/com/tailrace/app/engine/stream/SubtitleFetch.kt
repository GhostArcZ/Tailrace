package com.tailrace.app.engine.stream

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.repository.session
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.engine.RetryPolicy
import com.tailrace.app.engine.RetrySignal
import com.tailrace.app.engine.TransferException
import com.tailrace.app.engine.http.BurstReader
import com.tailrace.app.engine.http.HttpHeaders
import com.tailrace.app.engine.http.HttpProber
import com.tailrace.app.engine.http.streamSession
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.Request

/** The subtitles of a stream, as one WebVTT file in the stream's folder. */
internal class SubtitleFetch(
    private val requests: StreamRequests,
    private val loader: StreamLoader,
    private val retry: RetryPolicy,
    private val retrySignal: RetrySignal,
    /** Their address as the master playlist gives it now, for the one it gave before. */
    private val currentAddress: suspend (download: DownloadEntity, stored: String) -> String?,
) {
    /**
     * The chosen subtitles, fetched into the stream's folder as one WebVTT file ([StreamTask.SUBTITLES_FILE]);
     * [com.tailrace.app.engine.Finisher] saves them beside the video once the video has its final
     * name, which can differ from the one asked for ("video (1).mp4"). Fetched once: a later start
     * finds them there. HLS gives them as a playlist of WebVTT pieces, joined here; DASH as one
     * file. Which of the two is told by the answer (`#EXTM3U`), not by the address, which often
     * says nothing. Subtitles that can't be had don't fail the video: it is saved without them.
     */
    suspend fun fetch(download: DownloadEntity, dir: File, linksRanOut: Boolean) {
        val stored = download.subtitleUrl ?: return
        if (download.subtitlePath != null) return
        val target = File(dir, StreamTask.SUBTITLES_FILE)
        if (target.exists()) return
        // The video's links ran out on the way, so theirs, from the same playlist, will have too.
        val url = if (linksRanOut) freshUrl(download, stored) else stored
        val text = try {
            val pieces = if (StreamAddress.isDashSubtitle(url)) {
                val parts = loader.dashSubtitleParts(url, download.session()) ?: return
                Subtitles.pieces(parts, fetchParts(download, parts) ?: return)
            } else {
                val (first, finalUrl) = withRetries { fetchText(download, url) } ?: return
                val body = first.removePrefix("\uFEFF")
                if (body.trimStart().startsWith("#EXTM3U")) {
                    val media = HlsParser.parse(body, finalUrl) as? HlsPlaylist.Media ?: return
                    // Subtitles packed in an MP4 have an init part, and can't be made a text file.
                    if (media.init != null) return
                    Subtitles.pieces(media.parts, fetchParts(download, media.parts) ?: return)
                } else {
                    listOf(Subtitles.Piece(first))
                }
            }
            Subtitles.join(pieces) ?: return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        runCatching {
            val temp = File(dir, "${StreamTask.SUBTITLES_FILE}.tmp")
            temp.writeText(text)
            if (!temp.renameTo(target)) temp.delete()
        }
    }

    /** The subtitles' current address, from the master playlist; [stored] when that isn't possible. */
    private suspend fun freshUrl(download: DownloadEntity, stored: String): String {
        if (StreamAddress.isDashSubtitle(stored) || StreamAddress.isDashQuality(download.streamVideoUrl.orEmpty())) return stored
        return try {
            currentAddress(download, stored) ?: stored
        } catch (e: TransferException) {
            stored
        }
    }

    /** Fetches HLS WebVTT segments in parallel with bounded concurrency, retries, decryption, and a cumulative byte cap. */
    private suspend fun fetchParts(download: DownloadEntity, parts: List<StreamPart>): List<String>? {
        if (parts.isEmpty()) return emptyList()
        val results = arrayOfNulls<String>(parts.size)
        val totalBytes = AtomicLong(0L)
        val aborted = AtomicBoolean(false)
        val queue = Channel<Pair<Int, StreamPart>>(parts.size)
        parts.forEachIndexed { index, part -> queue.trySend(index to part) }
        queue.close()
        coroutineScope {
            val workers = minOf(download.connections.coerceIn(1, AppSettings.MAX_STREAM_CONNECTIONS), parts.size)
            repeat(workers) {
                launch {
                    for ((index, part) in queue) {
                        if (aborted.get()) return@launch
                        val remaining = (Subtitles.MAX_BYTES - totalBytes.get()).coerceAtLeast(0L)
                        if (remaining <= 0L) {
                            aborted.set(true)
                            return@launch
                        }
                        val piece = withRetries { fetchPart(download, part, remaining) }
                        if (piece == null || totalBytes.addAndGet(piece.length.toLong()) > Subtitles.MAX_BYTES) {
                            aborted.set(true)
                            return@launch
                        }
                        results[index] = piece
                    }
                }
            }
        }
        if (aborted.get()) return null
        return results.map { it ?: return null }
    }

    private suspend fun fetchPart(download: DownloadEntity, part: StreamPart, maxBytes: Long): String? {
        val request = Request.Builder().url(part.url).header(HttpProber.ACCEPT_ENCODING, HttpProber.IDENTITY).streamSession(download.session())
        val offset = part.offset
        val length = part.length
        val ranged = offset != null && length != null
        if (offset != null && length != null) request.header(HttpProber.RANGE, HttpHeaders.rangeHeader(offset, offset + length - 1))
        val cipher = part.key?.let { requests.cipherFor(it, part.sequence) }
        return requests.execute(request.build()) { response ->
            val code = response.code
            if (code != 200 && code != 206) {
                throw RetryPolicy.forStatus(code, HttpHeaders.retryAfterOf(response))
                    ?: TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP $code")
            }
            if (code == 206 && offset != null) {
                val sent = HttpHeaders.parseContentRange(response.header(HttpProber.CONTENT_RANGE))
                if (sent != null && sent.start != offset) throw IOException("Asked for byte $offset on, got ${sent.start} on")
            }
            val source = BurstReader(response.body.source())
            if (offset != null && ranged && code == 200) requests.skip(source, offset)
            val cap = minOf(maxBytes, length ?: maxBytes)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteBuffer.allocate(16 * 1024)
            var left = length ?: Long.MAX_VALUE
            while (left > 0) {
                val n = source.read(requests.room(buffer, left))
                if (n < 0) break
                left -= n
                // Null for less than a block: it comes with the bytes after it.
                val data = if (cipher == null) buffer.array() else cipher.update(buffer.array(), 0, n) ?: continue
                val count = if (cipher == null) n else data.size
                if (out.size() + count > cap) return@execute null
                out.write(data, 0, count)
            }
            if (length != null && left > 0) throw IOException("connection closed at ${length - left} of $length")
            if (cipher != null) {
                // Cut short on the way, or another file: it is asked for again like any piece that didn't come whole.
                val tail = try {
                    cipher.doFinal()
                } catch (e: GeneralSecurityException) {
                    throw IOException("Couldn't decrypt: ${e.message}", e)
                }
                if (out.size() + tail.size > cap) return@execute null
                out.write(tail)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    /** The text at [url] and the address it came from after redirects (pieces of a playlist are relative to it). */
    private suspend fun fetchText(download: DownloadEntity, url: String): Pair<String, String>? =
        requests.execute(Request.Builder().url(url).streamSession(download.session()).build()) { response ->
            if (!response.isSuccessful) {
                throw RetryPolicy.forStatus(response.code, HttpHeaders.retryAfterOf(response))
                    ?: TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP ${response.code}")
            }
            val source = response.body.source()
            if (source.request(Subtitles.MAX_BYTES + 1L)) return@execute null
            source.buffer.readUtf8() to response.request.url.toString()
        }

    /** What [read] gives, tried a few times; null when it can't be had. */
    private suspend fun <T> withRetries(read: suspend () -> T?): T? {
        var retries = 0
        while (true) {
            val since = retrySignal.mark()
            val failure = try {
                return read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: TransferException) {
                if (!e.retryable) return null
                e
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                TransferException(DownloadError.CONNECTION_LOST, retryable = true, message = causeOf(e), cause = e)
            }
            if (!retry.shouldRetry(retries, failure) || retries >= MAX_RETRIES) return null
            retrySignal.wait(retry.delayMs(retries, failure), since)
            retries++
        }
    }

    companion object {
        const val MAX_RETRIES = 3
    }
}
