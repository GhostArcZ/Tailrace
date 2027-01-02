package com.tailrace.app.engine.torrent

import org.libtorrent4j.AddTorrentParams
import java.net.URLDecoder
import java.net.URLEncoder

/** http(s) and udp links to some host only: what a tracker can be. */
internal fun isTrackerUrl(url: String): Boolean {
    if ("://" !in url || url.substringBefore("://").lowercase() !in setOf("http", "https", "udp")) return false
    val place = url.substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }.substringAfterLast('@')
    val host = if (place.startsWith("[")) place.substringBefore(']').drop(1) else place.substringBefore(':')
    return host.isNotEmpty() && host.none { it.isWhitespace() }
}

/** Adds [urls] in a tier of their own after the others; false when it has them all. */
internal fun AddTorrentParams.addTrackers(urls: List<String>): Boolean {
    val now = trackers.orEmpty()
    val added = urls.filter { it !in now }
    if (added.isEmpty()) return false
    val tiers = trackerTiers.orEmpty()
    val next = (tiers.maxOrNull() ?: -1) + 1
    trackers = now + added
    if (tiers.size == now.size) trackerTiers = tiers + added.map { next }
    return true
}

/** Takes tracker [url] out, or puts [replacement] in its place and tier; false when it isn't there. */
internal fun AddTorrentParams.removeTracker(url: String, replacement: String?): Boolean {
    val now = trackers.orEmpty()
    val i = now.indexOf(url)
    if (i < 0) return false
    val tiers = trackerTiers.orEmpty().takeIf { it.size == now.size }
    if (replacement != null) {
        trackers = now.toMutableList().also { it[i] = replacement }
    } else {
        trackers = now.filterIndexed { j, _ -> j != i }
        if (tiers != null) trackerTiers = tiers.filterIndexed { j, _ -> j != i }
    }
    return true
}

/** A magnet link without tracker [url] (its `tr=` parameter, however it was encoded). */
internal fun withoutTracker(magnet: String, url: String): String {
    val query = magnet.substringAfter('?', "")
    if (query.isEmpty()) return magnet
    val kept = query.split('&').filterNot { part ->
        part.startsWith("tr=", ignoreCase = true) &&
            runCatching { URLDecoder.decode(part.substring(3), "UTF-8") }.getOrDefault(part.substring(3)) == url
    }
    return magnet.substringBefore('?') + "?" + kept.joinToString("&")
}

/** A magnet link with tracker [url] too. */
internal fun withTracker(magnet: String, url: String): String =
    magnet + (if ('?' in magnet) "&" else "?") + "tr=" + URLEncoder.encode(url, "UTF-8")

/** "address:port" or "[v6 address]:port" as (address, port); null for anything else. */
internal fun parsePeer(text: String): Pair<String, Int>? {
    val t = text.trim()
    val (host, port) = if (t.startsWith("[")) {
        val end = t.indexOf(']').takeIf { it > 0 } ?: return null
        if (t.getOrNull(end + 1) != ':') return null
        t.substring(1, end) to t.substring(end + 2)
    } else {
        if (t.count { it == ':' } != 1) return null
        t.substringBefore(':') to t.substringAfter(':')
    }
    val p = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return if (host.isNotBlank()) host to p else null
}
