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

    /**
     * [display] for the narrow bar, which shows the beginning only: of a long host its end stays,
     * which says whose page it is ("…evil.example" and not "www.bank.example.a-long-name").
     */
    fun inBar(url: String): String {
        val shown = display(url)
        val host = shown.takeWhile { it != '/' && it != '?' && it != '#' }
        if (host.length <= MAX_HOST_SHOWN || host.startsWith('[')) return shown
        val labels = host.split('.')
        // A site's name takes two labels, three where the last ones are like "co.uk".
        var kept = if ((labels.getOrNull(labels.size - 2)?.length ?: 0) <= SHORT_LABEL) 3 else 2
        while (kept < labels.size && labels.takeLast(kept + 1).joinToString(".").length < MAX_HOST_SHOWN) kept++
        if (kept >= labels.size) return shown
        return "…" + labels.takeLast(kept).joinToString(".") + shown.removePrefix(host)
    }

    private const val MAX_HOST_SHOWN = 26
    private const val SHORT_LABEL = 3

    private fun looksLikeHost(host: String): Boolean =
        host == "localhost" || host.contains('.') || host.contains(':')

    private fun isLocal(host: String): Boolean =
        host == "localhost" || ipv4.matches(host) || host.endsWith(".local")
}
