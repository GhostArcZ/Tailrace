package com.tailrace.app.engine.torrent

import android.content.Context
import android.net.Uri
import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.http.executeCancellable
import com.tailrace.app.engine.http.session
import com.tailrace.app.engine.writeAtomically
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches a `.torrent` file a web page links to, as the page's browser would ask for it (its user
 * agent, referrer and cookies, so a site that needs a login works), into the app's cache, for the
 * Add torrent sheet to read. Torrent sites serve them as `application/x-bittorrent`, as a link
 * ending in `.torrent`, or named so by `Content-Disposition`.
 */
@Singleton
class TorrentFileFetcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: OkHttpClient,
    private val proxyRouting: ProxyRouting,
) {
    private val browserClient: OkHttpClient by lazy {
        proxyRouting.route(client.newBuilder(), asBrowser = true).build()
    }

    private val dir: File get() = File(context.cacheDir, DIR)

    /** Those of private tabs, which go with the tabs. */
    private val privateDir: File get() = File(context.cacheDir, PRIVATE_DIR)

    /** The torrent file [url] serves, or null when it doesn't serve one. */
    suspend fun fetchBytes(url: String, session: BrowserSession?): ByteArray? = withContext(Dispatchers.IO) {
        val bytes = try {
            val request = Request.Builder().url(url.substringBefore('#')).session(session).build()
            val activeClient = if (session != null) browserClient else client
            activeClient.executeCancellable(request) { response ->
                if (!response.isSuccessful) return@executeCancellable null
                val declared = response.body.contentLength()
                if (declared > MAX_BYTES) return@executeCancellable null
                readCapped(response.body.byteStream())
            }
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null // Not a link OkHttp takes.
        } ?: return@withContext null
        // A torrent file is a bencoded dictionary; a page served in its place (a login, an error) isn't.
        bytes.takeIf(::looksLikeTorrent)
    }

    /** The fetched file as a `file://` link, or null when the link doesn't serve a torrent file. */
    suspend fun fetch(url: String, session: BrowserSession?): String? = withContext(Dispatchers.IO) {
        val bytes = fetchBytes(url, session) ?: return@withContext null
        // Ones fetched a while ago have been read (or the sheet was closed): they go.
        val now = System.currentTimeMillis()
        val dir = if (session?.privateSession != null) privateDir else dir
        dir.listFiles()?.filter { now - it.lastModified() > KEEP_MS }?.forEach { it.delete() }
        val target = File(dir, "${hex(bytes)}.torrent")
        target.writeAtomically(bytes)
        Uri.fromFile(target).toString()
    }

    /** Takes every fetched file away: they tell where the user has been. */
    suspend fun clear() = withContext(Dispatchers.IO) {
        dir.deleteRecursively()
        privateDir.deleteRecursively()
    }

    /** The same for those of private tabs alone. */
    suspend fun clearPrivate() = withContext(Dispatchers.IO) { privateDir.deleteRecursively() }

    private fun readCapped(stream: java.io.InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        stream.use {
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BYTES) return null
            }
        }
        return out.toByteArray()
    }

    private fun hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val DIR = "fetched-torrents"
        private const val PRIVATE_DIR = "private-torrents"
        private const val KEEP_MS = 24 * 60 * 60 * 1000L

        /** As the Add torrent sheet's own limit. */
        const val MAX_BYTES = 20 * 1024 * 1024

        const val MIME = "application/x-bittorrent"

        private val INFO_DICT_MARKER = "4:infod".toByteArray(Charsets.US_ASCII)
        private val TORRENT_DISPOSITION_REGEX = Regex("""(?i)filename\*?=[^;]*\.torrent\b""")

        /** A bencoded dictionary holding an `info` dictionary. */
        fun looksLikeTorrent(bytes: ByteArray): Boolean {
            if (bytes.size < 16 || bytes[0] != 'd'.code.toByte()) return false
            val needle = INFO_DICT_MARKER
            val lastStart = bytes.size - needle.size
            outer@ for (i in 1..lastStart) {
                if (bytes[i] != needle[0]) continue
                for (j in 1 until needle.size) {
                    if (bytes[i + j] != needle[j]) continue@outer
                }
                return true
            }
            return false
        }

        /**
         * Whether a link the browser was asked to download is a torrent file: by its type, the
         * name the server gives it, or its address.
         */
        fun isTorrentLink(url: String, mimeType: String?, contentDisposition: String?): Boolean {
            if (mimeType?.substringBefore(';')?.trim()?.equals(MIME, ignoreCase = true) == true) return true
            if (contentDisposition?.let { TORRENT_DISPOSITION_REGEX.containsMatchIn(it) } == true) return true
            val path = url.substringBefore('#').substringBefore('?')
            return path.endsWith(".torrent", ignoreCase = true)
        }
    }
}
