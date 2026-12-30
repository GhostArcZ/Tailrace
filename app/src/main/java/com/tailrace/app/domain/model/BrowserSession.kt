package com.tailrace.app.domain.model

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.Serializable

/**
 * What a page in the Browser tab asked a download with, so the app's own request looks the same
 * to the server: the browser's user agent and the page it came from. Cookies are not kept here:
 * they are read from the WebView's cookie store at each request (see `SessionCookieInterceptor`),
 * so they are never stored by the app and a renewed login is picked up by a resume.
 */
data class BrowserSession(
    val userAgent: String?,
    val referer: String?,
    /** The title of the page, a good name for a video found on it. Not sent to any server and not stored. */
    val pageTitle: String? = null,
    /**
     * The name of the video, when the link is one the user picked from the page's videos (the
     * video button), so the file is named after it as the list showed it. Null for anything else
     * (a link long-pressed, a file the page started), which keeps its own name. Not stored.
     */
    val videoTitle: String? = null,
    /**
     * For a stream picked from a page's videos, the quality the page's player was on: the playlist
     * it asked for last and the height of the picture it showed. The sheet starts on that quality.
     * Not stored.
     */
    val playingPlaylist: String? = null,
    val playingHeight: Int? = null,
    /**
     * The Browser already read the link and found a stream's manifest (its address may not say so:
     * "/api/stream/42"): it is checked as a stream first. Not stored.
     */
    val knownStream: Boolean = false,
    /** Found in a private tab: the cookies are the private tabs', not the Browser's. */
    val privateSession: String? = null,
    /** The video picked in the Browser, as the New download sheet shows it in place of the link. Not stored. */
    val video: VideoCard? = null,
) : Serializable {
    /** What the page says of a video: its name, the site it is on, a picture of it, how long it is. */
    data class VideoCard(
        val title: String?,
        val site: String?,
        val picture: String? = null,
        val seconds: Double? = null,
    ) : Serializable

    companion object {
        /**
         * [pageUrl] becomes the referrer without its fragment, or a name and password in it, as browsers send it. Values a
         * header can't carry are left out rather than failing every request.
         */
        fun of(userAgent: String?, pageUrl: String?, pageTitle: String? = null): BrowserSession = BrowserSession(
            userAgent = userAgent?.takeIf { it.isNotBlank() && it.all(::isHeaderChar) }?.trim(),
            referer = pageUrl?.toHttpUrlOrNull()?.newBuilder()?.username("")?.password("")?.fragment(null)?.build()?.toString(),
            pageTitle = pageTitle?.trim()?.takeIf { it.isNotEmpty() },
        )

        private fun isHeaderChar(c: Char) = c.code in 0x20..0x7E
    }
}
