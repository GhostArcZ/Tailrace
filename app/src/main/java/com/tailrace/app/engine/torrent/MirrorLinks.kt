package com.tailrace.app.engine.torrent

import com.tailrace.app.data.db.WebSeedEntity
import com.tailrace.app.domain.model.WebSeed
import com.tailrace.app.domain.model.WebSeedProblem
import com.tailrace.app.domain.model.WebSeedState
import com.tailrace.app.util.NumericAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.libtorrent4j.PeerInfo
import org.libtorrent4j.TorrentHandle
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Links to a folder that mirrors the whole torrent (BEP 19 web seeds): libtorrent uses them
 * itself, as peers in its piece picker, so they need no fetcher of ours. They are added to the
 * torrent while web sources may run (not while "VPN only" waits for a VPN), taken off when removed
 * or after they keep failing, and shown by what libtorrent's web-seed connections do.
 */
internal class MirrorLinks(private val session: TorrentSession) {
    /** The mirror links of the last sync. */
    @Volatile
    private var urls: Set<String> = emptySet()

    /** A host's addresses, to tell which connection is which mirror's. */
    private val addresses = ConcurrentHashMap<String, Set<String>>()

    /** What each mirror sent. */
    private val sent = ConcurrentHashMap<String, SentBytes>()

    suspend fun sync(h: TorrentHandle, mirrorUrls: List<String>, scope: kotlinx.coroutines.CoroutineScope) = withContext(Dispatchers.IO) {
        val wanted = mirrorUrls.toSet()
        if (wanted.isEmpty() && urls.isEmpty()) return@withContext
        val hash = runCatching { h.infoHash().toHex() }.getOrNull() ?: return@withContext
        val onTorrent = runCatching { h.urlSeeds().toSet() }.getOrDefault(emptySet())
        // Removed by the user.
        (urls - wanted).forEach { url ->
            if (url in onTorrent) runCatching { h.removeUrlSeed(url) }
            session.forgetUrlSeed(hash, url)
            sent.remove(url)
        }
        val allowed = session.webSeedsAllowed()
        val lookupAllowed = allowed && !session.proxyBlocksLinks()
        wanted.forEach { url ->
            val use = allowed && session.urlSeedFailure(hash, url) == null
            if (use && url !in onTorrent) runCatching { h.addUrlSeed(url) }
            if (!use && url in onTorrent) runCatching { h.removeUrlSeed(url) }
            // Its addresses, looked up beside the torrent only when neither VPN-only nor a proxy forbids direct DNS.
            if (lookupAllowed && addresses.putIfAbsent(url, emptySet()) == null) {
                scope.launch(Dispatchers.IO) {
                    val host = url.toHttpUrlOrNull()?.host
                    // Asked again right before: the VPN may have gone since this was set off.
                    val resolved = host?.takeIf { session.webSeedsAllowed() && !session.proxyBlocksLinks() }?.let {
                        runCatching { InetAddress.getAllByName(it).mapTo(HashSet()) { addr -> plain(addr.hostAddress.orEmpty()) } }.getOrNull()
                    }
                    if (resolved != null && resolved.isNotEmpty()) {
                        addresses[url] = resolved
                    } else {
                        // Retry on a later sync if the phone was offline or DNS failed.
                        addresses.remove(url)
                    }
                }
            }
        }
        urls = wanted
    }

    /** Per-tick libtorrent snapshot shared across all mirrors of a torrent. */
    internal class SnapshotContext(
        val hash: String?,
        val webPeers: List<PeerInfo>,
        val nonLocalSeedCount: Int,
    )

    fun captureContext(h: TorrentHandle): SnapshotContext {
        val hash = runCatching { h.infoHash().toHex() }.getOrNull()
        val webPeers = runCatching { h.peerInfo() }.getOrDefault(emptyList()).filter {
            (it.connectionType() == PeerInfo.ConnectionType.WEB_SEED || it.connectionType() == PeerInfo.ConnectionType.HTTP_SEED) && !session.isLocalPeer(it.ip())
        }
        val nonLocalSeedCount = runCatching { h.urlSeeds().count { !LocalWebServer.isLocalSeed(it) } }.getOrDefault(0)
        return SnapshotContext(hash, webPeers, nonLocalSeedCount)
    }

    /** What the screens show for mirror [row]. */
    fun snapshot(ctx: SnapshotContext, row: WebSeedEntity, finished: Boolean): WebSeed {
        val failure = ctx.hash?.let { session.urlSeedFailure(it, row.url) }
        val web = ctx.webPeers
        // Its own connections: by address, or all of them when it is the only web seed there is.
        val known = addresses[row.url].orEmpty()
        val alone = urls.size == 1 && ctx.nonLocalSeedCount <= 1
        val mine = web.filter { p -> addressOf(p.ip()) in known || alone }
        val total = sent.getOrPut(row.url, ::SentBytes).with(mine.map { it.ip() to it.totalDownload() })
        val state = when {
            failure != null -> WebSeedState.Failed(WebSeedProblem.UNREACHABLE, failure)
            finished -> WebSeedState.Done
            !session.webSeedsAllowed() -> WebSeedState.Idle
            mine.isNotEmpty() -> WebSeedState.Active
            else -> WebSeedState.Checking
        }
        return WebSeed(row.id, row.url, row.fileIndex, state, total, if (state == WebSeedState.Active) mine.sumOf { it.downSpeed().toLong() } else 0)
    }

    /** "1.2.3.4:80" or "[::1]:80" → the address alone. */
    private fun addressOf(link: String): String {
        // libtorrent4j writes it as a link ("tcp://1.2.3.4:80").
        val endpoint = link.substringAfter("://")
        val address = when {
            endpoint.startsWith("[") -> endpoint.substringAfter('[').substringBefore(']')
            endpoint.count { it == ':' } == 1 -> endpoint.substringBefore(':')
            else -> endpoint
        }
        return plain(address)
    }

    /** One way of writing each address: IPv6 has several, one of them for IPv4 addresses. */
    private fun plain(address: String): String =
        NumericAddress.parse(address)?.let { InetAddress.getByAddress(it).hostAddress } ?: address
}

/**
 * What a mirror sent in all, from what each connection to it says it got. Those close and others open
 * (a count starts over with each): what a closed one had sent stays counted, and only that.
 */
internal class SentBytes {
    private var closed = 0L
    private var open = emptyMap<String, Long>()

    /** Everything so far, with the connections there are [now] (by address and port). */
    @Synchronized
    fun with(now: List<Pair<String, Long>>): Long {
        val next = now.toMap()
        open.forEach { (connection, bytes) -> if ((next[connection] ?: -1) < bytes) closed += bytes }
        open = next
        return closed + next.values.sum()
    }
}
