package com.tailrace.app.ui.browser

import com.tailrace.app.engine.stream.DashParser
import com.tailrace.app.engine.stream.HlsParser
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The playlists a page has without fetching them from an address: written in one of its scripts, or
 * put together by its player and handed over as a `blob:`. The page's script hook reports their text
 * (see [StreamHook]); here its links are made whole, so that it can be read like any other playlist.
 *
 * A script often keeps only the names of the pieces and puts their folder before them itself. So a
 * playlist with such names waits until the page has asked for one of its pieces, whose address tells
 * the folder (and a token its script adds); [settle] takes the page's own folder for what still waits.
 *
 * Any thread.
 */
internal class InPagePlaylists(
    /** Keeps a playlist (its text, the host of its page, whether it is DASH) and gives its address. */
    private val keep: (text: String, host: String?, dash: Boolean) -> String,
    /** A playlist can be read at an address; with the page it was found on. */
    private val onFound: (url: String, page: String?) -> Unit,
) {
    private class Waiting(val text: String, val page: String?, val blob: String?, val links: List<String>)

    private val waiting = ArrayList<Waiting>()

    /** What the page asked for lately, the newest last. */
    private val asked = ArrayDeque<HttpUrl>()

    /** The address given to what a `blob:` address holds: a master playlist names its qualities by those. */
    private val blobs = HashMap<String, String>()

    /** [text] is in the page at [page], at [blob] if it has such an address; [base]: where it came from, when that is known. */
    fun heard(text: String, page: String?, blob: String? = null, base: String? = null) {
        val hls = HlsParser.looksLikePlaylist(text)
        val links = if (hls) linksIn(text) else emptyList()
        if (hls) {
            // Not a player's own code, which has the same words in it.
            if (links.isEmpty() || links.any(NOT_A_LINK::containsMatchIn)) return
        } else if (!DashParser.looksLikeManifest(text)) {
            return
        }
        val found = synchronized(this) {
            if (waiting.size >= MAX_WAITING) waiting.removeAt(0)
            waiting += Waiting(text, page, blob, links)
            ready { base?.toHttpUrlOrNull()?.let(::Place) }
        }
        found.forEach { (url, at) -> onFound(url, at) }
    }

    /** The page asked for [url]. */
    fun requested(url: String) {
        val parsed = url.toHttpUrlOrNull() ?: return
        val found = synchronized(this) {
            if (asked.size >= MAX_ASKED) asked.removeFirst()
            asked.addLast(parsed)
            if (waiting.isEmpty()) return
            ready { null }
        }
        found.forEach { (at, page) -> onFound(at, page) }
    }

    /** Nothing more is to be waited for (the user asks for the page's videos): names count from the page's own folder. */
    fun settle() {
        val found = synchronized(this) { ready { w -> w.page?.toHttpUrlOrNull()?.let(::Place) } }
        found.forEach { (url, page) -> onFound(url, page) }
    }

    /** A new page. */
    fun clear() = synchronized(this) {
        waiting.clear()
        asked.clear()
        blobs.clear()
    }

    /** Where names count from, and the query its script puts after each. */
    private class Place(val base: HttpUrl, val query: String? = null)

    /** Called inside the lock: the waiting ones whose links can all be made whole now; [otherwise]: the place when nothing asked for tells it. */
    private fun ready(otherwise: (Waiting) -> Place?): List<Pair<String, String?>> {
        val found = ArrayList<Pair<String, String?>>()
        // Again while one leads to another: a master playlist waits for its qualities.
        do {
            val before = found.size
            val each = waiting.iterator()
            while (each.hasNext()) {
                val w = each.next()
                val dash = DashParser.looksLikeManifest(w.text)
                val whole = (if (dash) wholeDash(w.text, w.page) else wholeHls(w, otherwise(w))) ?: continue
                each.remove()
                val url = keep(whole, w.page?.toHttpUrlOrNull()?.host, dash)
                w.blob?.let { blobs[it] = url }
                found += url to w.page
            }
        } while (found.size > before && waiting.isNotEmpty())
        return found
    }

    private fun wholeHls(waiting: Waiting, fallback: Place?): String? {
        val names = waiting.links.filter { !hasScheme(it) }
        val place = if (names.isEmpty()) null else placeOf(names) ?: fallback ?: return null
        fun whole(link: String): String? = when {
            link.startsWith("blob:") -> blobs[link]
            hasScheme(link) -> link
            else -> place?.let { p ->
                p.base.resolve(link)?.let { if (it.query == null && p.query != null) it.newBuilder().encodedQuery(p.query).build() else it }?.toString()
            }
        }
        // Without its empty lines: the same playlist, in a script and in a player's hands, is one.
        val lines = waiting.text.lines().map(String::trim).filter(String::isNotEmpty)
        return lines.map { line ->
            if (line.startsWith("#")) {
                val links = URI_VALUE.findAll(line).associate { it.value to (whole(it.groupValues[1]) ?: return null) }
                URI_VALUE.replace(line) { "URI=\"${links.getValue(it.value)}\"" }
            } else {
                whole(line) ?: return null
            }
        }.joinToString("\n")
    }

    private fun linksIn(text: String): List<String> = text.lineSequence().map(String::trim).filter { it.isNotEmpty() }.flatMap { line ->
        if (line.startsWith("#")) URI_VALUE.findAll(line).map { it.groupValues[1] } else sequenceOf(line)
    }.toList()

    /** Where the page asked for one of [names], the latest first. */
    private fun placeOf(names: List<String>): Place? {
        val paths = names.mapTo(HashSet()) { pathOf(it) }
        for (url in asked.asReversed()) {
            val path = url.encodedPath
            // The longest name first: "a/1.ts" tells more than a "1.ts" also in the list.
            var at = path.indexOf('/')
            while (at >= 0) {
                val name = path.substring(at + 1)
                if (name.isNotEmpty() && (name in paths || "/$name" in paths)) {
                    val base = url.newBuilder().encodedPath(path.substring(0, at + 1)).query(null).fragment(null).build()
                    return Place(base, url.encodedQuery)
                }
                at = path.indexOf('/', at + 1)
            }
        }
        return null
    }

    private fun pathOf(name: String) = name.substringBefore('?').substringBefore('#').removePrefix("./")

    /** DASH says itself where its names count from; when it doesn't, from its page. */
    private fun wholeDash(text: String, page: String?): String? {
        val head = text.substringBefore("<Period")
        val own = BASE_URL.find(head)
        if (own != null && hasScheme(own.groupValues[1].trim())) return text
        val base = page?.toHttpUrlOrNull() ?: return null
        val whole = if (own == null) base else base.resolve(own.groupValues[1].trim().replace("&amp;", "&")) ?: return null
        val element = "<BaseURL>${whole.toString().replace("&", "&amp;")}</BaseURL>"
        if (own != null) return text.replaceRange(own.range, element)
        val root = ROOT.find(text) ?: return null
        return text.replaceRange(root.range, root.value + element)
    }

    private fun hasScheme(link: String) = SCHEME.containsMatchIn(link)

    private companion object {
        const val MAX_WAITING = 40
        const val MAX_ASKED = 300
        val URI_VALUE = Regex("URI=\"([^\"]*)\"")
        val NOT_A_LINK = Regex("[\\s\"'`<>(){}]")
        val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        val BASE_URL = Regex("<BaseURL[^>]*>([^<]*)</BaseURL>")
        val ROOT = Regex("<MPD\\b[^>]*>")
    }
}
