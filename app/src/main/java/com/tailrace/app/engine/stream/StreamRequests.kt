package com.tailrace.app.engine.stream

import com.tailrace.app.data.repository.session
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.engine.RateLimit
import com.tailrace.app.engine.RetryPolicy
import com.tailrace.app.engine.TransferException
import com.tailrace.app.engine.http.BurstReader
import com.tailrace.app.engine.http.executeCancellable
import com.tailrace.app.engine.http.streamSession
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.min
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** A stream's requests: under the speed limit, with the page's session, and the keys its parts are encrypted with. */
internal class StreamRequests(private val client: OkHttpClient, private val limiter: RateLimit?, private val session: () -> BrowserSession?) {
    private val keys = ConcurrentHashMap<String, ByteArray>()

    /** One fetch per key: the parts that need it wait for it rather than each fetching it; other keys don't wait. */
    private val keyLocks = ConcurrentHashMap<String, Mutex>()

    /** Runs [request] and hands its response to [read]; a pause or cancel stops the call at once, wherever it is. */
    suspend fun <T> execute(request: Request, read: suspend (Response) -> T): T = client.executeCancellable(request, read = read)

    /** [buffer] emptied, to be filled with [count] bytes at most, or fewer under a speed cap. */
    fun room(buffer: ByteBuffer, count: Long): ByteBuffer {
        buffer.clear()
        buffer.limit(min((limiter?.chunkSize(buffer.capacity()) ?: buffer.capacity()).toLong(), count).toInt())
        return buffer
    }

    suspend fun skip(source: BurstReader, count: Long) {
        var left = count
        val sink = ByteBuffer.allocate(BUFFER_BYTES)
        while (left > 0) {
            currentCoroutineContext().ensureActive()
            val n = source.read(room(sink, left))
            if (n < 0) throw IOException("connection closed while skipping")
            limiter?.acquire(n)
            left -= n
        }
    }

    /** The AES-128 CBC cipher of a part: its key (fetched once) and its IV (given, or the sequence number). */
    suspend fun cipherFor(key: StreamKey, sequence: Long): Cipher {
        val bytes = keys[key.url] ?: keyLocks.getOrPut(key.url) { Mutex() }.withLock { keys[key.url] ?: fetchKey(key.url).also { keys[key.url] = it } }
        val iv = key.iv ?: ByteArray(16).also { iv ->
            var n = sequence
            for (i in 15 downTo 8) {
                iv[i] = (n and 0xff).toByte()
                n = n shr 8
            }
        }
        return Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(bytes, "AES"), IvParameterSpec(iv)) }
    }

    private suspend fun fetchKey(url: String): ByteArray =
        execute(Request.Builder().url(url).streamSession(session()).build()) { response ->
            if (!response.isSuccessful) {
                throw RetryPolicy.forStatus(response.code) ?: TransferException(DownloadError.UNKNOWN, retryable = false, message = "HTTP ${response.code} for the key")
            }
            // At most one byte more than a key is read: a page sent instead of a key is no reason to fill the memory.
            val source = response.body.source()
            source.request(KEY_BYTES + 1L)
            val size = source.buffer.size
            if (size != KEY_BYTES.toLong()) {
                val got = if (size > KEY_BYTES) "more than $KEY_BYTES" else "$size"
                throw TransferException(DownloadError.STREAM_UNSUPPORTED, retryable = false, message = "The key is $got bytes, not $KEY_BYTES")
            }
            source.buffer.readByteArray()
        }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val KEY_BYTES = 16
    }
}

/** What went wrong on the way, for the download's details. */
internal fun causeOf(e: IOException): String = e.message?.let { "${e.javaClass.simpleName}: $it" } ?: e.javaClass.simpleName
