package com.tailrace.app.ui.browser

import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.SearchEngine
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Turns what was typed in the address bar into a page to load, and a page into what to show. */
object BrowserAddress {
    // "mailto:", "javascript:", "file:" ... but not "localhost:8080" (a colon and a port).
    private val schemePrefix = Regex("""^[a-z][a-z0-9+.\-]*:(?!\d)""", RegexOption.IGNORE_CASE)
    private val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    /**
     * A link is loaded as it is; "example.com/file.zip" gets https; "localhost:8080" and local
     * addresses get http; anything else is a search using [engine]. Never a scheme other than
     * http(s): the browser only shows web pages.
     */
    fun resolve(input: String, engine: SearchEngine = SearchEngine.DUCKDUCKGO): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        Links.normalize(text)?.let { return it }
        if (text.none { it.isWhitespace() } && !schemePrefix.containsMatchIn(text) && '@' !in text) {
            val withScheme = "https://$text".toHttpUrlOrNull()
            if (withScheme != null && looksLikeHost(withScheme.host)) {
                return if (isLocal(withScheme.host)) "http://$text" else "https://$text"
            }
        }
        return engine.baseUrl.toHttpUrl().newBuilder().addQueryParameter(engine.queryParam, text).build().toString()
    }

    /** The address as the bar shows it while it isn't being edited: no scheme, no "www.". */
    fun display(url: String): String =
        url.removePrefix("https://").removePrefix("http://").removePrefix("www.").removeSuffix("/")

    private fun looksLikeHost(host: String): Boolean =
        host == "localhost" || host.contains('.') || host.contains(':')

    private fun isLocal(host: String): Boolean =
        host == "localhost" || ipv4.matches(host) || host.endsWith(".local")
}
