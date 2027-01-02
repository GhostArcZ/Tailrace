package com.tailrace.app.ui.browser

import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.tailrace.app.engine.http.FileExtensions
import com.tailrace.app.engine.http.HttpHeaders
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Base64
import java.util.UUID

/** A file a page made in its own memory and offers for saving. */
class PageFile internal constructor(
    val name: String,
    val mimeType: String?,
    /** Null when the page didn't say. */
    val sizeBytes: Long?,
    /** The site that made it, when it was in a frame of the page; null for the page itself. */
    val site: String? = null,
    /** Lets the page forget it: it was saved, or isn't wanted. Main thread. */
    internal val release: () -> Unit = {},
    /** Puts it in a file; throws [IOException] when the page can't give it (any more). */
    internal val writeTo: suspend (File) -> Unit,
)

/**
 * The files a tab's pages make themselves: a web app that exports a document, a picture or an
 * archive builds it in memory (a `Blob`) and "downloads" it through a `blob:` link, which exists
 * only inside the page, so no request can fetch it. A script at document start in every frame
 * ([SCRIPT]) notes such a link as it is clicked, with the name the page gives the file, and keeps
 * hold of the file itself: most pages take the link back at once. It is then read out in pieces, each
 * asked for when the one before has been written, so a big one doesn't have to fit in memory twice.
 * `data:` links hold the file in the link itself; only their name comes from the script.
 *
 * Main thread, except where said.
 */
class PageFiles {
    /** What a clicked link offers: [id] names it in its frame, which answers through [frame]. */
    private class Offer(val frame: JavaScriptReplyProxy, val id: Int, val key: String, val name: String?, val type: String?, val size: Long?, val site: String?)

    private val offers = MutableStateFlow<List<Offer>>(emptyList())

    /** The page's own frame, for a link nothing was heard of (opened by a script instead of clicked). */
    private var top: JavaScriptReplyProxy? = null

    /** A piece asked for. Any frame can send a message, but only the one asked knows [token]. */
    private class Reading(val token: String, val piece: CompletableDeferred<String?>)

    private var reading: Reading? = null
    private val oneAtATime = Mutex()

    fun install(view: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        runCatching {
            WebViewCompat.addWebMessageListener(view, CHANNEL, setOf("*")) { _, message, origin, isMainFrame, frame ->
                message.data?.let { heard(it, frame, origin.toString(), isMainFrame) }
            }
            WebViewCompat.addDocumentStartJavaScript(view, SCRIPT, setOf("*"))
        }
    }

    /** Any frame can send a message, an advert's too, and say what it likes in it: only [origin] and [isMainFrame] are the WebView's word. */
    private fun heard(message: String, frame: JavaScriptReplyProxy, origin: String, isMainFrame: Boolean) {
        if (message.startsWith(PIECE)) {
            if (message.length > MAX_PIECE_MESSAGE) return
            // "d:<token>:<base64>", or without the last part when it can't be read.
            val parts = message.split(':', limit = 3)
            val waiting = reading?.takeIf { it.token == parts.getOrNull(1) } ?: return
            waiting.piece.complete(parts.getOrNull(2))
            return
        }
        if (message.length > MAX_MESSAGE) return
        val obj = runCatching { Json.parseToJsonElement(message) as? JsonObject }.getOrNull() ?: return
        fun text(name: String) = (obj[name] as? JsonPrimitive)?.contentOrNull
        when (text("k")) {
            "hello" -> if (isMainFrame) top = frame
            "offer" -> {
                val key = text("u")?.takeIf { isOf(it, origin) } ?: return
                val id = text("id")?.toIntOrNull() ?: return
                val site = if (isMainFrame) null else origin.toHttpUrlOrNull()?.toString()
                val offer = Offer(frame, id, key, text("n")?.takeIf { it.isNotBlank() }, text("t")?.takeIf { it.isNotBlank() }, text("s")?.toDoubleOrNull()?.toLong(), site)
                offers.update { (it.filterNot { old -> old.key == key } + offer).takeLast(MAX_OFFERS) }
            }
        }
    }

    /** The file behind [url], a `blob:` or `data:` link the page wants downloaded; null when it can't be had. */
    suspend fun find(url: String, mimeType: String?): PageFile? {
        val data = url.startsWith("data:", ignoreCase = true)
        val key = keyOf(url)
        if (offers.value.none { it.key == key } && !data) top?.postMessage(message("find", "u" to key))
        // The click is reported on its own way, which may be the slower one.
        val offer = withTimeoutOrNull(if (data) DATA_WAIT_MS else OFFER_WAIT_MS) {
            offers.first { list -> list.any { it.key == key } }.last { it.key == key }
        }
        if (data) {
            val type = DataLink.typeOf(url) ?: mimeType
            return PageFile(nameFor(offer?.name, type), type, null, offer?.site) { target ->
                val bytes = withContext(Dispatchers.Default) { DataLink.decode(url) } ?: throw IOException("Not a readable data: link")
                withContext(Dispatchers.IO) { target.writeBytes(bytes) }
            }
        }
        if (offer == null) return null
        val type = offer.type ?: mimeType
        offer.frame.postMessage(message("hold", "id" to "${offer.id}"))
        return PageFile(
            nameFor(offer.name, type),
            type,
            offer.size,
            offer.site,
            release = { offer.frame.postMessage(message("done", "id" to "${offer.id}")) },
        ) { target -> read(offer, target) }
    }

    private suspend fun read(offer: Offer, target: File) {
        val size = offer.size ?: throw IOException("The page didn't say how big the file is")
        if (size !in 1..MAX_FILE_BYTES) throw IOException("The page's file has no size to save: $size")
        if (withContext(Dispatchers.IO) { (target.parentFile ?: target).usableSpace } < size) throw IOException("No room for the page's file")
        // One at a time: a second file waits for the first.
        oneAtATime.withLock { readPieces(offer, size, target) }
    }

    private suspend fun readPieces(offer: Offer, size: Long, target: File) {
        try {
            // Opened and written on the IO threads; asked for here, on the main one.
            withContext(Dispatchers.IO) { FileOutputStream(target) }.use { out ->
                var at = 0L
                while (at < size) {
                    val piece = CompletableDeferred<String?>()
                    val token = UUID.randomUUID().toString()
                    reading = Reading(token, piece)
                    offer.frame.postMessage(message("read", "id" to "${offer.id}", "at" to "$at", "n" to "$PIECE_BYTES", "t" to token))
                    val text = withTimeoutOrNull(PIECE_WAIT_MS) { piece.await() } ?: throw IOException("The page didn't give the file")
                    val written = withContext(Dispatchers.IO) {
                        val bytes = try {
                            Base64.getDecoder().decode(text)
                        } catch (e: IllegalArgumentException) {
                            throw IOException("The page gave something else", e)
                        }
                        out.write(bytes)
                        bytes.size
                    }
                    if (written == 0 || at + written > size) throw IOException("The page gave another size")
                    at += written
                }
            }
        } finally {
            reading = null
        }
    }

    /** The user doesn't want any more of this page's files: it kept offering them. */
    var refused = false
        private set
    private var declinedAt: Long? = null

    /** The user said no to a file, at [now]. A second no soon after means no to the page, until another one loads. */
    fun declined(now: Long) {
        refused = refused || declinedAt?.let { now - it < DECLINED_AGAIN_MS } == true
        declinedAt = now
    }

    fun pageStarted() {
        refused = false
        declinedAt = null
    }

    /** The WebView is gone, and every frame with it. */
    fun clear() {
        offers.value = emptyList()
        top = null
        reading?.piece?.complete(null)
    }

    private fun message(kind: String, vararg fields: Pair<String, String>) = buildJsonObject {
        put("k", kind)
        fields.forEach { (name, value) -> put(name, value) }
    }.toString()

    companion object {
        private const val CHANNEL = "tailraceFiles"
        private const val PIECE = "d:"
        private const val MAX_MESSAGE = 16 * 1024
        private const val MAX_OFFERS = 20
        private const val DECLINED_AGAIN_MS = 10_000L

        /** How much of a link names it; a `data:` link can be megabytes long. */
        private const val KEY_LENGTH = 512
        private const val PIECE_BYTES = 768 * 1024

        /** A piece as text (four letters for three bytes), and the token before it. */
        private const val MAX_PIECE_MESSAGE = PIECE_BYTES / 3 * 4 + 64

        /** More than any page can hold in memory. */
        private const val MAX_FILE_BYTES = 8L * 1024 * 1024 * 1024
        private const val OFFER_WAIT_MS = 2_000L
        private const val DATA_WAIT_MS = 300L
        private const val PIECE_WAIT_MS = 30_000L

        fun isPageLink(url: String) = url.startsWith("blob:", ignoreCase = true) || url.startsWith("data:", ignoreCase = true)

        /** Whether [key] can be a frame of [origin]'s to offer: a `blob:` link names the site it was made on. */
        internal fun isOf(key: String, origin: String): Boolean =
            !key.startsWith("blob:", ignoreCase = true) || key.substring("blob:".length).startsWith("$origin/", ignoreCase = true)

        /** As the script makes it: the start of the link and its length. */
        internal fun keyOf(url: String): String = if (url.length <= KEY_LENGTH) url else url.take(KEY_LENGTH) + "#" + url.length

        /** The name the page gave, made safe and with an extension; "download" when it gave none. */
        internal fun nameFor(name: String?, mimeType: String?): String {
            // Only the name: a page can't choose a folder.
            val safe = HttpHeaders.sanitizeFileName(name.orEmpty().substringAfterLast('/').substringAfterLast('\\')).ifBlank { "download" }
            return FileExtensions.complete(safe, mimeType?.substringBefore(';')?.trim()?.lowercase())
        }

        /**
         * The page side. Blobs are held for as long as the page itself holds their link; one whose
         * link was clicked a few minutes longer, or until the user has answered (`hold`, `done`). One that a
         * worker of the page made is asked for by its link, at once, before the page takes that back.
         * `click()` and `dispatchEvent` on a link that isn't in the page reach no listener, so those two are
         * wrapped for links alone.
         */
        internal const val SCRIPT = """(function(){
var port=window.tailraceFiles;if(!port||port.__dt)return;try{port.__dt=true;}catch(e){}
var blobs=new Map(),wanted=new Map(),timers=new Map(),ids=0,KEEP=300000,B=window.Blob,get=window.fetch;
function key(u){return u.length<=512?u:u.slice(0,512)+'#'+u.length;}
function post(o){try{port.postMessage(JSON.stringify(o));}catch(e){}}
function offer(u,name,had){var b=had||blobs.get(u)||null;if(!b&&!/^data:/i.test(u)){
if(get)get.call(window,u).then(function(r){return r.blob();}).then(function(b){offer(u,name,b);}).catch(function(){});return;}var id=++ids;
if(b){wanted.set(id,b);timers.set(id,setTimeout(function(){wanted.delete(id);timers.delete(id);},KEEP));}
post({k:'offer',id:id,u:key(u),n:String(name||'').slice(0,300),t:b?String(b.type).slice(0,200):'',s:b?b.size:null});}
var U=window.URL,make=U&&U.createObjectURL,drop=U&&U.revokeObjectURL;if(!make||!B)return;
U.createObjectURL=function(o){var u=make.apply(this,arguments);try{if(o instanceof B)blobs.set(u,o);}catch(e){}return u;};
U.revokeObjectURL=function(u){blobs.delete(String(u));return drop.apply(this,arguments);};
function clicked(a){try{var u=a.href;if(typeof u==='string'&&/^(blob|data):/i.test(u))offer(u,a.download);}catch(e){}}
document.addEventListener('click',function(e){var p=e.composedPath?e.composedPath():[e.target];
for(var i=0;i<p.length;i++)if(p[i] instanceof HTMLAnchorElement){clicked(p[i]);return;}},true);
var A=HTMLAnchorElement.prototype,click=A.click,send=A.dispatchEvent;
A.click=function(){if(!this.isConnected)clicked(this);return click.apply(this,arguments);};
A.dispatchEvent=function(e){if(e&&e.type==='click'&&!this.isConnected)clicked(this);return send.apply(this,arguments);};
port.onmessage=function(e){var m;try{m=JSON.parse(e.data);}catch(x){return;}
if(m.k==='find'){var known=false;blobs.forEach(function(b,u){if(key(u)===m.u){known=true;offer(u,'');}});if(!known&&/^blob:/i.test(m.u))offer(m.u,'');return;}
if(m.k==='hold'||m.k==='done'){clearTimeout(timers.get(+m.id));timers.delete(+m.id);if(m.k==='done')wanted.delete(+m.id);return;}
if(m.k!=='read')return;var head='d:'+m.t,b=wanted.get(+m.id);if(!b){port.postMessage(head);return;}
var r=new FileReader();r.onload=function(){var s=String(r.result);port.postMessage(head+':'+s.slice(s.indexOf(',')+1));};
r.onerror=function(){port.postMessage(head);};r.readAsDataURL(b.slice(+m.at,+m.at+(+m.n)));};
if(window===window.top)post({k:'hello'});
})();"""
    }
}

/** Reads `data:` links (RFC 2397): `data:[type][;base64],content`. */
internal object DataLink {
    fun typeOf(url: String): String? =
        url.substringBefore(',').drop("data:".length).substringBefore(';').trim().lowercase().takeIf { '/' in it }

    /** The content, or null when it can't be read. */
    fun decode(url: String): ByteArray? {
        val comma = url.indexOf(',')
        if (!url.startsWith("data:", ignoreCase = true) || comma < 0) return null
        val base64 = url.substring(0, comma).trimEnd().endsWith(";base64", ignoreCase = true)
        val content = url.substring(comma + 1)
        return try {
            if (base64) {
                val text = if ('%' in content) unescape(content).toString(Charsets.ISO_8859_1) else content
                // As browsers read it: spaces and line breaks don't count, nor does a missing "=" at the end.
                Base64.getDecoder().decode(text.filterNot { it.isWhitespace() }.trimEnd('='))
            } else {
                unescape(content)
            }
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Percent escapes undone, byte by byte; what isn't an escape stays, as UTF-8. */
    private fun unescape(text: String): ByteArray {
        val bytes = text.toByteArray()
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val high = if (bytes[i] == '%'.code.toByte() && i + 2 < bytes.size) Character.digit(bytes[i + 1].toInt(), 16) else -1
            val low = if (high >= 0) Character.digit(bytes[i + 2].toInt(), 16) else -1
            if (low >= 0) {
                out.write(high * 16 + low)
                i += 3
            } else {
                out.write(bytes[i].toInt())
                i++
            }
        }
        return out.toByteArray()
    }
}
