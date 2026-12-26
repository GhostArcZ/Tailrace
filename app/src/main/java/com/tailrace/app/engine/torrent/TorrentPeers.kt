package com.tailrace.app.engine.torrent

import com.tailrace.app.domain.model.TorrentPeer
import com.tailrace.app.domain.model.TorrentTracker
import com.tailrace.app.domain.model.TrackerState
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.PeerInfo
import org.libtorrent4j.swig.peer_info

/** libtorrent's trackers and peers, as the details screen shows them. */
internal object TorrentPeers {
    private val SEED = peer_info.seed.to_int()
    private val RC4 = peer_info.rc4_encrypted.to_int()
    private val PLAINTEXT_ENCRYPTED = runCatching { peer_info.plaintext_encrypted.to_int() }.getOrDefault(0)
    private val UTP = peer_info.utp_socket.to_int()
    private val OUTGOING = peer_info.outgoing_connection.to_int()

    /**
     * Where a peer it connected to listens ("host:port", IPv6 without brackets kept apart by the
     * last colon), or null for one that connected to it (its port is not one to dial) or a web seed.
     */
    fun dialable(p: PeerInfo): Pair<String, Int>? {
        if (p.flags() and OUTGOING == 0) return null
        if (p.connectionType() == PeerInfo.ConnectionType.WEB_SEED || p.connectionType() == PeerInfo.ConnectionType.HTTP_SEED) return null
        val address = p.ip()?.substringAfter("://") ?: return null
        val port = address.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val host = address.substringBeforeLast(':').removePrefix("[").removeSuffix("]").takeIf { it.isNotEmpty() } ?: return null
        return host to port
    }

    fun peerOf(p: PeerInfo): TorrentPeer {
        val flags = p.flags()
        return TorrentPeer(
            // libtorrent4j writes it as a link ("tcp://1.2.3.4:6881"): just the address and port.
            address = p.ip().substringAfter("://"),
            client = p.client().orEmpty().trim(),
            progress = p.progress().coerceIn(0f, 1f),
            downBytesPerSecond = p.downSpeed().toLong().coerceAtLeast(0),
            upBytesPerSecond = p.upSpeed().toLong().coerceAtLeast(0),
            downloadedBytes = p.totalDownload(),
            uploadedBytes = p.totalUpload(),
            seed = flags and SEED != 0 || p.progress() >= 1f,
            encrypted = flags and (RC4 or PLAINTEXT_ENCRYPTED) != 0,
            utp = flags and UTP != 0,
            incoming = flags and OUTGOING == 0,
            web = p.connectionType() == PeerInfo.ConnectionType.WEB_SEED || p.connectionType() == PeerInfo.ConnectionType.HTTP_SEED,
        )
    }

    /**
     * A tracker by what its endpoints (one per network the session listens on) last said: asking
     * now, working, or failing with its message; and the largest swarm any of them scraped.
     */
    fun trackerOf(e: AnnounceEntry): TorrentTracker {
        val hashes = runCatching { e.endpoints() }.getOrDefault(emptyList()).flatMap { ep ->
            listOfNotNull(runCatching { ep.infohashV1() }.getOrNull(), runCatching { ep.infohashV2() }.getOrNull())
        }
        val updating = hashes.any { runCatching { it.updating() }.getOrDefault(false) }
        val working = hashes.any { runCatching { it.isWorking }.getOrDefault(false) }
        val failed = hashes.any { runCatching { it.fails() > 0 }.getOrDefault(false) }
        val message = hashes.firstNotNullOfOrNull { h ->
            runCatching { h.message() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: runCatching { h.swig().last_error }.getOrNull()?.takeIf { it.value() != 0 }?.message()?.takeIf { it.isNotBlank() }
        }
        fun scraped(read: (org.libtorrent4j.swig.announce_infohash) -> Int): Int? =
            hashes.mapNotNull { h -> runCatching { read(h.swig()) }.getOrNull()?.takeIf { it >= 0 } }.maxOrNull()
        return TorrentTracker(
            url = e.url(),
            tier = e.tier(),
            state = when {
                updating -> TrackerState.UPDATING
                working -> TrackerState.WORKING
                failed || message != null -> TrackerState.ERROR
                else -> TrackerState.NOT_CONTACTED
            },
            message = message,
            seeds = scraped { it.scrape_complete },
            leechers = scraped { it.scrape_incomplete },
            downloaded = scraped { it.scrape_downloaded },
            nextAnnounceSeconds = hashes.mapNotNull { h ->
                runCatching { secondsUntil(h.swig().get_next_announce(), System.nanoTime()) }.getOrNull()
            }.minOrNull(),
        )
    }
}

/**
 * How long until [announceMs], a time on libtorrent's clock, which is the one [nowNanos] is read
 * from (CLOCK_MONOTONIC), in milliseconds. Null when that has passed or was never set.
 */
internal fun secondsUntil(announceMs: Long, nowNanos: Long): Long? {
    val now = nowNanos / 1_000_000
    // No tracker asks for a longer pause than this: a later one is not a time at all.
    if (announceMs <= now || announceMs > now + LONGEST_WAIT_MS) return null
    return (announceMs - now + 999) / 1000
}

private const val LONGEST_WAIT_MS = 7L * 24 * 60 * 60 * 1000
