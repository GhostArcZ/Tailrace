package com.tailrace.app.domain.model

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class DuplicateKind {
    /** The same link is already a download. */
    SAME_LINK,

    /** A download from another link has the same file name. */
    SAME_NAME,
}

data class Duplicate(val kind: DuplicateKind, val download: Download)

/** Finds a download the new one would repeat. */
object DuplicateCheck {
    /** What a link to the answer of a form carries as its fragment, before the form's own id. */
    const val FORM_MARK = "tailrace-form="

    /**
     * The download that [url] / [fileName] repeat, or null. A link match wins over a name match.
     * Of several, one that isn't finished wins (it is still in the way), then the newest.
     * [downloads] should not hold downloads that were removed (they are in the undo window).
     */
    fun find(downloads: List<Download>, url: String, fileName: String): Duplicate? {
        val key = linkKey(url)
        val order = compareBy<Download> { it.status == DownloadStatus.COMPLETED }.thenByDescending { it.createdAt }
        downloads.filter { key != null && linkKey(it.url) == key }.minWithOrNull(order)
            ?.let { return Duplicate(DuplicateKind.SAME_LINK, it) }
        val name = fileName.trim()
        if (name.isEmpty()) return null
        return downloads.filter { it.fileName.equals(name, ignoreCase = true) }.minWithOrNull(order)
            ?.let { Duplicate(DuplicateKind.SAME_NAME, it) }
    }

    /**
     * The download of the video that [url] on the page [page] is, or null. A video's link often carries
     * a token that is new each time, so one found on the same page counts too: when it is the page's
     * [only] video, by its address without the query or by its name; else by both.
     */
    fun findVideo(downloads: List<Download>, url: String, page: String?, fileName: String, only: Boolean): Download? {
        find(downloads, url, "")?.let { return it.download }
        if (page == null) return null
        val place = placeOf(url)
        val name = fileName.substringBeforeLast('.')
        return downloads.filter { d ->
            if (d.browserSession?.referer != page) return@filter false
            val samePlace = place != null && placeOf(d.url) == place
            val sameName = name.isNotBlank() && d.fileName.substringBeforeLast('.').equals(name, ignoreCase = true)
            if (only) samePlace || sameName else samePlace && sameName
        }.maxWithOrNull(compareBy<Download> { it.status == DownloadStatus.COMPLETED }.thenBy { it.createdAt })
    }

    private fun placeOf(url: String): String? = url.toHttpUrlOrNull()?.let { "${it.host}${it.encodedPath}" }

    /** The links and torrents among [downloads], made ready once to look many up in. */
    class Added(downloads: List<Download>) {
        private val links = downloads.mapNotNullTo(HashSet()) { linkKey(it.url) }
        private val torrents = downloads.filter { it.isTorrent }.mapNotNullTo(HashSet()) { (it.torrent?.infoHash ?: MagnetLinks.infoHash(it.url))?.lowercase() }

        fun hasLink(url: String): Boolean = linkKey(url)?.let { it in links } == true

        fun hasTorrent(infoHash: String): Boolean = infoHash.lowercase() in torrents
    }

    /** Whether one of [downloads] is the torrent [infoHash] names: added twice, the two would fight over its files. */
    fun hasTorrent(downloads: List<Download>, infoHash: String): Boolean = downloads.any { d ->
        d.isTorrent && (d.torrent?.infoHash ?: MagnetLinks.infoHash(d.url)).equals(infoHash, ignoreCase = true)
    }

    /**
     * The link without its #fragment (or normalized magnet info-hash). Null if it isn't a link. A form's
     * mark stays: the same address asked with other fields filled in is another file.
     */
    private fun linkKey(url: String): String? {
        val trimmed = url.trim()
        MagnetLinks.infoHash(trimmed)?.let { return "magnet:$it" }
        val link = trimmed.toHttpUrlOrNull() ?: return null
        return link.newBuilder().fragment(link.fragment?.takeIf { it.startsWith(FORM_MARK) }).build().toString()
    }
}
