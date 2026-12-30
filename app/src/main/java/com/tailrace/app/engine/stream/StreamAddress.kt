package com.tailrace.app.engine.stream

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Which links name a streaming manifest, by address or by the content type a server gives it. */
object StreamAddress {
    /** The last named part of the path ("a/b.m3u8/" is "b.m3u8"), without `;parameters`, in lower case. */
    private fun lastSegment(url: HttpUrl?): String =
        url?.pathSegments?.lastOrNull { it.isNotEmpty() }.orEmpty().substringBefore(';').lowercase()

    /** `….m3u8`, or a media server's `Manifest(format=m3u8-aapl)` (Azure, Unified Streaming). */
    fun isHls(url: String): Boolean = isHlsName(lastSegment(url.toHttpUrlOrNull()))

    private fun isHlsName(last: String) = last.endsWith(".m3u8") || "format=m3u8" in last

    /** `….mpd`, or `Manifest(format=mpd-time-csf)`. */
    fun isDash(url: String): Boolean = isDashName(lastSegment(url.toHttpUrlOrNull()))

    private fun isDashName(last: String) = last.endsWith(".mpd") || "format=mpd" in last

    fun isStream(url: String): Boolean = isHls(url) || isDash(url)

    /** Pieces of a stream, never a manifest, whatever the rest of their address says. */
    private val pieceExtensions = setOf("ts", "m4s", "mp4", "m4a", "m4v", "aac", "mp3", "vtt", "webm", "key", "jpg", "png", "cmfv", "cmfa")

    /** Query parameters players and CDNs use to name the format of what they serve. */
    private val formatParameters = setOf("format", "type", "ext", "output", "protocol", "streamtype", "mode")
    private val streamFormats = setOf("hls", "m3u8", "m3u", "dash", "mpd", "application/x-mpegurl", "application/vnd.apple.mpegurl", "application/dash+xml")

    /**
     * An address that may be a stream's manifest though it doesn't say so the usual way: a
     * playlist in the middle of the path (`/v.m3u8/master`), an `.m3u` one, or a query naming the
     * format (`?format=hls`). Read to find out (see [StreamLoader.look]); never a stream's piece.
     */
    fun mightBeStream(url: String): Boolean = url.toHttpUrlOrNull()?.let(::mightBeStream) == true

    fun mightBeStream(parsed: HttpUrl): Boolean {
        val last = lastSegment(parsed)
        if (isHlsName(last) || isDashName(last)) return true
        if (last.substringAfterLast('.', "") in pieceExtensions) return false
        if (last.endsWith(".m3u")) return true
        if (parsed.pathSegments.any { segment -> segment.substringBefore(';').lowercase().let { it.endsWith(".m3u8") || it.endsWith(".mpd") } }) return true
        return (0 until parsed.querySize).any { i ->
            parsed.queryParameterName(i).lowercase() in formatParameters && parsed.queryParameterValue(i)?.lowercase() in streamFormats
        }
    }

    /**
     * A chosen quality of a DASH stream. Its link is the manifest's with a `#rep=` id, whatever
     * the manifest's own address looks like: one found by its content type needn't end in `.mpd`.
     */
    fun isDashQuality(url: String): Boolean = representationOf(url) != null || isDash(url)

    val hlsTypes = setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/mpegurl", "audio/mpegurl", "audio/x-mpegurl")
    val dashTypes = setOf("application/dash+xml")

    fun isStreamType(mime: String?): Boolean = mime != null && (mime in hlsTypes || mime in dashTypes)

    /** DASH keeps the chosen representation in the link's #fragment, which never goes to the server. */
    fun withRepresentation(manifestUrl: String, id: String): String =
        manifestUrl.substringBefore('#') + "#rep=" + java.net.URLEncoder.encode(id, "UTF-8")

    /** Null when the link names none, or names it with a broken escape (a link typed by hand). */
    fun representationOf(url: String): String? =
        url.substringAfter("#rep=", "").takeIf { it.isNotEmpty() }?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }

    /** Segmented or multi-period DASH WebVTT subtitle track encoded in the manifest's #fragment. */
    fun withSubtitle(manifestUrl: String, id: String): String =
        manifestUrl.substringBefore('#') + "#sub=" + java.net.URLEncoder.encode(id, "UTF-8")

    fun subtitleOf(url: String): String? =
        url.substringAfter("#sub=", "").takeIf { it.isNotEmpty() }?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }

    fun isDashSubtitle(url: String): Boolean = subtitleOf(url) != null
}
