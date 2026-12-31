package com.tailrace.app.data.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.tailrace.app.di.BrowserProxy
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.http.executeCancellable
import com.tailrace.app.engine.http.session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The pictures pages show of their videos, small, for the list of videos and the New download sheet.
 * Asked for as the page would (its cookies and referrer, through the Browser's proxy). What a page
 * names is only ever read as one of the usual picture formats, up to [MAX_BYTES], and at a
 * fraction of its size; the last few stay in memory, those of a private tab apart.
 */
@Singleton
class PagePictures @Inject constructor(@BrowserProxy client: OkHttpClient) {
    private val client = client.newBuilder().callTimeout(TIMEOUT_S, TimeUnit.SECONDS).build()
    private val dispatcher = Dispatchers.IO.limitedParallelism(3)
    private val kept = object : LruCache<Pair<String, String?>, ImageBitmap>(KEEP_BYTES) {
        override fun sizeOf(key: Pair<String, String?>, value: ImageBitmap) = value.width * value.height * 4
    }

    /** The private tabs are closed: the pictures of their pages go too. */
    fun forgetPrivate() = kept.snapshot().keys.forEach { if (it.second != null) kept.remove(it) }

    fun clear() = kept.evictAll()

    /** Null when there is none to be had. */
    suspend fun load(url: String, session: BrowserSession?): ImageBitmap? {
        if (url.toHttpUrlOrNull() == null) return null
        val key = url to session?.privateSession
        kept.get(key)?.let { return it }
        return withContext(dispatcher) {
            try {
                fetch(url, session)?.let(::small)?.asImageBitmap()?.also { kept.put(key, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    private suspend fun fetch(url: String, session: BrowserSession?): ByteArray? {
        val request = Request.Builder().url(url).session(session).header("Accept", "image/webp,image/*;q=0.8").build()
        return client.executeCancellable(request) {
            if (!it.isSuccessful) return@executeCancellable null
            val body = Buffer()
            val source = it.body.source()
            while (body.size <= MAX_BYTES) {
                if (source.read(body, CHUNK) < 0) return@executeCancellable body.readByteArray().takeIf(::isPicture)
            }
            null
        }
    }

    private fun small(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        // A pixel or an icon says nothing of a video.
        if (options.outWidth < MIN_PX || options.outHeight < MIN_PX) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = sampleSize(options.outWidth, options.outHeight)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    companion object {
        private const val TIMEOUT_S = 15L
        private const val CHUNK = 64L * 1024
        private const val MAX_BYTES = 5L * 1024 * 1024
        private const val KEEP_BYTES = 6 * 1024 * 1024
        private const val MIN_PX = 40

        /** The shorter side a picture is kept at, at least: enough for the size it is shown at. */
        private const val SHOWN_PX = 200

        /** By what a picture is made smaller while it is read: its shorter side stays [SHOWN_PX] or more, and its longer one sane. */
        internal fun sampleSize(width: Int, height: Int): Int {
            var by = 1
            while (minOf(width, height) / (by * 2) >= SHOWN_PX || maxOf(width, height) / by > SHOWN_PX * 8) by *= 2
            return by
        }

        /** JPEG, PNG, GIF or WebP, by its first bytes, whatever the server calls it. */
        internal fun isPicture(bytes: ByteArray): Boolean {
            fun at(offset: Int, text: String) = bytes.size >= offset + text.length && text.indices.all { bytes[offset + it] == text[it].code.toByte() }
            return at(0, "\u00FF\u00D8\u00FF") || at(1, "PNG\r\n") || at(0, "GIF8") || (at(0, "RIFF") && at(8, "WEBP"))
        }
    }
}
