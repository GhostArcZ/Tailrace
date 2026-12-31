package com.tailrace.app.engine.http

import android.content.Context
import com.tailrace.app.domain.model.DuplicateCheck
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a page gave the app that can't be asked for with a plain link, kept so that a download can
 * use it like one, also after a pause or a restart:
 * - a stream's playlist that is only in the page (written in a script, or put together by its
 *   player): it gets an address of the app's own ([playlist]), answered from here;
 * - the form a download button sends (POST): its link carries a mark ([form]) that turns each
 *   request for it into the form's.
 *
 * In memory while pages are looked at; written to a file only once something is downloaded with it
 * ([persist]), and never for a private tab. The files are left out of backups and go after [KEEP_DAYS]
 * days without use.
 */
@Singleton
class KeptPageData(private val dir: File?) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.noBackupFilesDir, "page-data"))

    private class Entry(val text: String, val private: Boolean)

    /** The least recently used first. */
    private val entries = LinkedHashMap<String, Entry>(16, LOAD_FACTOR, true)
    private var chars = 0L

    /** An address for the playlist [text] found in a page of [pageHost]; the same text has the same one. */
    fun playlist(text: String, pageHost: String?, dash: Boolean, private: Boolean): String {
        val id = idOf(text)
        remember(id, text, private)
        return HttpUrl.Builder().scheme("https").host(PLAYLIST_HOST)
            .addPathSegment(pageHost?.ifEmpty { null } ?: "page")
            .addPathSegment(id + if (dash) ".mpd" else ".m3u8")
            .build().toString()
    }

    /** The link of what [action] answers to a form with [body] (URL-encoded). */
    fun form(action: String, body: String, private: Boolean): String {
        val plain = action.substringBefore('#')
        val id = formId(plain, body) ?: return action
        remember(id, body, private)
        return "$plain#$FORM_MARK$id"
    }

    /** [url] is going to be downloaded: what it stands for has to outlive the app's process. Not on the main thread. */
    fun persist(url: String) {
        val id = idIn(url.toHttpUrlOrNull() ?: return) ?: return
        val entry = synchronized(entries) { entries[id] } ?: return
        if (entry.private || dir == null) return
        try {
            dir.mkdirs()
            val oldest = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(KEEP_DAYS)
            dir.listFiles()?.forEach { if (it.lastModified() < oldest) it.delete() }
            // Whole or not at all: a playlist cut short is another one.
            val part = File(dir, "$id.part")
            part.writeText(entry.text)
            if (!part.renameTo(File(dir, id))) part.delete()
        } catch (e: IOException) {
            // Still in memory: the download works until the app is closed.
            android.util.Log.w("Tailrace", "Couldn't keep a page's data", e)
        }
    }

    private fun remember(id: String, text: String, private: Boolean) {
        synchronized(entries) {
            val before = entries[id]
            // Found in an ordinary tab too: it may be kept.
            entries[id] = Entry(text, private && before?.private != false)
            chars += text.length - (before?.text?.length ?: 0)
            val oldest = entries.values.iterator()
            while (chars > MAX_CHARS && entries.size > 1) {
                chars -= oldest.next().text.length
                oldest.remove()
            }
        }
    }

    /**
     * The private tabs are closed: what their pages gave goes, unless one of [inUse], the links still
     * being downloaded, needs it.
     */
    fun forgetPrivate(inUse: Collection<String>) {
        val needed = inUse.mapNotNullTo(HashSet()) { url -> url.toHttpUrlOrNull()?.let(::idIn) }
        synchronized(entries) {
            entries.entries.removeAll { (id, entry) -> (entry.private && id !in needed).also { if (it) chars -= entry.text.length } }
        }
    }

    private fun textOf(id: String): String? {
        synchronized(entries) { entries[id] }?.let { return it.text }
        val file = File(dir ?: return null, id)
        return try {
            if (!file.isFile) return null
            file.setLastModified(System.currentTimeMillis())
            file.readText()
        } catch (e: IOException) {
            null
        }
    }

    /** Answers requests for a kept playlist, and sends the form of a link that stands for one. An application interceptor. */
    val interceptor = Interceptor { chain ->
        val request = chain.request()
        val id = idIn(request.url) ?: return@Interceptor chain.proceed(request)
        val text = textOf(id)
        when {
            // Forgotten (a private tab's, a backup from another phone): as a link that has run out.
            text == null -> answer(request, GONE, "")
            request.url.host == PLAYLIST_HOST -> answer(request, OK, text)
            // A link only stands for the very form it was made of.
            formId(request.url.toString().substringBefore('#'), text) != id -> answer(request, GONE, "")
            // A form has no HEAD: the usual way on is a GET, which is sent as the form.
            request.method == "HEAD" -> answer(request, NOT_ALLOWED, "")
            else -> {
                val page = request.header("Referer")?.toHttpUrlOrNull()
                val sent = request.newBuilder().method("POST", text.toRequestBody(FORM_TYPE))
                if (page != null) sent.header("Origin", page.origin)
                chain.proceed(sent.build())
            }
        }
    }

    private fun answer(request: Request, code: Int, text: String): Response {
        val type = if (request.url.encodedPath.endsWith(".mpd")) "application/dash+xml" else "application/vnd.apple.mpegurl"
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Kept by the app")
            .body((if (request.method == "HEAD") "" else text).toResponseBody(type.toMediaType()))
            .build()
    }

    companion object {
        /** Never a real server's name (RFC 2606). */
        const val PLAYLIST_HOST = "in-page.invalid"
        private const val FORM_MARK = DuplicateCheck.FORM_MARK
        private const val KEEP_DAYS = 60L
        private const val MAX_CHARS = 8_000_000L
        private const val LOAD_FACTOR = 0.75f
        private const val OK = 200
        private const val NOT_ALLOWED = 405
        private const val GONE = 410
        private const val ID_LENGTH = 32
        private val ID = Regex("[0-9a-f]{$ID_LENGTH}")
        private val FORM_TYPE = "application/x-www-form-urlencoded".toMediaType()

        /** The address as OkHttp writes it, so the one asked for later makes the same id. */
        private fun formId(action: String, body: String): String? = action.toHttpUrlOrNull()?.let { idOf("$it\n$body") }

        private fun idOf(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }.take(ID_LENGTH)

        private fun idIn(url: HttpUrl): String? = when {
            url.host == PLAYLIST_HOST -> url.pathSegments.last().substringBefore('.')
            else -> url.fragment?.takeIf { it.startsWith(FORM_MARK) }?.removePrefix(FORM_MARK)
        }?.takeIf(ID::matches)
    }
}
