package com.tailrace.app.ui.browser

import android.text.Html
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/** What a page gets back for a request the ad blocker stops (see [com.tailrace.app.data.adblock.AdBlocker]). */
object AdBlockPage {
    private const val FORBIDDEN = 403

    /** A part of a page (a script, a picture, a frame's ad): nothing, refused, as a failed load. */
    fun blockedPart(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", FORBIDDEN, "Blocked", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))

    /** A page the user opened whose host is on the list: a short page saying so, not a blank one. */
    fun blockedPage(title: String, body: String): WebResourceResponse {
        val html = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${Html.escapeHtml(title)}</title><style>
:root{color-scheme:light dark}body{font-family:sans-serif;margin:0;padding:48px 24px;line-height:1.5}
h1{font-size:22px;font-weight:600;margin:0 0 8px}p{margin:0;opacity:.75}
</style></head><body><h1>${Html.escapeHtml(title)}</h1><p>${Html.escapeHtml(body)}</p></body></html>"""
        return WebResourceResponse("text/html", "utf-8", FORBIDDEN, "Blocked", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(html.toByteArray()))
    }
}
