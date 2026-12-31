package com.tailrace.app.engine.torrent

import com.tailrace.app.data.db.WebSeedEntity
import com.tailrace.app.domain.model.WebSeed
import com.tailrace.app.domain.model.WebSeedProblem
import com.tailrace.app.domain.model.WebSeedState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import org.libtorrent4j.TorrentHandle
import java.util.concurrent.ConcurrentHashMap

/**
 * A torrent's links to single files, given to libtorrent as one web seed on the local server
 * ([LocalWebServer]): the files that have a link are answered from it, the others with 404.
 *
 * Which piece libtorrent takes from them, and when, is libtorrent's choice (it treats the seed
 * like any other peer, with its end game and its timeouts), so nothing here decides what is
 * fetched. This only keeps the seed right: the URLs libtorrent knows are the connections wanted
 * and are made again when the set of usable links changes (libtorrent remembers a file a seed
 * answered 404 for), a link is checked before libtorrent meets it ([WebLink.probe]), and a seed
 * libtorrent bans for wrong data sends each link to be checked again to find the one at fault.
 *
 * "Use proxy for peer connections" turns it off: libtorrent would send even this loopback seed
 * through the proxy, which can't reach this phone's own address.
 */
internal class LocalLinks(private val session: TorrentSession) {
    private var route: LocalWebServer.Route? = null
    private val links = ConcurrentHashMap<Long, WebLink>()

    /** Rows whose file isn't one of the torrent's: shown as failed, never served. */
    private val invalid = ConcurrentHashMap.newKeySet<Long>()

    /** The torrent's files, once its file list is known. */
    private var layout: TorrentLayout? = null
    private var info: org.libtorrent4j.TorrentInfo? = null
    private var paths: List<String> = emptyList()

    /** What libtorrent was given for the last signature, and for which handle. */
    private var signature = ""

    /** Makes the seed's URLs new when the links are looked at again (changed from the beat and from the checks). */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    private var givenTo: TorrentHandle? = null

    @Volatile
    private var scope: CoroutineScope? = null
    private var reprobing: Job? = null

    /** Times libtorrent banned the seed (a ban of all its connections at once is one), since a link was found at fault. */
    private val bans = java.util.concurrent.atomic.AtomicInteger()

    /** Connections libtorrent has open to the local server now (they are not peers: the screens leave them out). */
    val connections: Int get() = route?.connections?.get() ?: 0

    /** Whether links can't be used for the proxy the torrents go through. */
    private val blockedByProxy: Boolean get() = session.proxyBlocksLinks()

    /**
     * Once a beat: makes the route, the links and the seed URLs match [rows] (links to single
     * files). [allowed] is false while web sources may not run at all.
     */
    suspend fun sync(h: TorrentHandle, rows: List<WebSeedEntity>, connections: Int, client: OkHttpClient?, allowed: Boolean, work: CoroutineScope) {
        scope = work
        val on = allowed && rows.isNotEmpty() && client != null && !blockedByProxy
        if (!on) {
            withdraw(h)
            return
        }
        // Read once (a native object each time): its files don't change while the torrent runs.
        val info = this.info ?: withContext(Dispatchers.IO) { h.torrentFile()?.takeIf { it.isValid } }?.also { this.info = it } ?: return
        val shape = layout ?: TorrentLayout(info).also {
            layout = it
            paths = withContext(Dispatchers.IO) { List(it.numFiles) { i -> info.files().filePath(i) } }
        }
        val http = client
        val server = session.webServer()
        val current = route ?: server.newRoute().also { route = it }
        val ids = rows.mapTo(HashSet()) { it.id }
        links.keys.filter { it !in ids }.forEach { links.remove(it)?.close() }
        invalid.retainAll(ids)
        rows.forEach { row ->
            if (links.containsKey(row.id) || row.id in invalid) return@forEach
            if (row.fileIndex !in 0 until shape.numFiles) {
                invalid += row.id
                return@forEach
            }
            val key = "${row.id}|${row.url}"
            val link = WebLink(
                row, shape.fileSize(row.fileIndex), http, MAX_CONNECTIONS, alreadyVerified = session.isLinkVerified(key),
                allowed = { session.webSeedsAllowed() && !blockedByProxy },
                chunks = session.linkChunks,
            )
            links[row.id] = link
            // A link that passed on an earlier run of this torrent (a pause and resume) isn't asked again.
            if (!link.verified) {
                // A few at a time: a torrent can have a link for each of hundreds of files, and each check
                // holds a piece in memory.
                work.launch(Dispatchers.IO) {
                    session.linkChecks.withPermit { link.probe(listOfNotNull(WebLink.planFor(shape, info, row.fileIndex) { own -> own.first })) }
                    if (link.verified) session.markLinkVerified(key)
                }
            }
        }
        // A seed banned for wrong data waits for the links to be checked again before serving any.
        if (reprobing?.isActive == true) {
            current.files = emptyMap()
            return
        }
        val usable = rows.filter { links[it.id]?.usable == true }
        // Several links to one file are all served from (the server picks the least busy).
        current.files = usable.groupBy({ paths[it.fileIndex] }, { links.getValue(it.id) })
        val wanted = connections.coerceIn(1, MAX_CONNECTIONS)
        // Read once: a check that ends in between makes the next beat give new URLs.
        val round = generation.get()
        val now = usable.map { it.id }.sorted().joinToString(",") + "/$wanted/$round"
        if (now == signature && givenTo === h) return
        withContext(Dispatchers.IO) {
            runCatching { h.urlSeeds().filter(LocalWebServer::isLocalSeed).forEach { h.removeUrlSeed(it) } }
            if (usable.isNotEmpty()) (1..wanted).forEach { n -> runCatching { h.addUrlSeed(server.url(current, round, n)) } }
        }
        signature = now
        givenTo = h
    }

    /** Takes the seed off the torrent (nothing may use the links now), keeping the links as they are. */
    private suspend fun withdraw(h: TorrentHandle) {
        links.values.forEach { it.cancelRequests() }
        if (signature.isEmpty() && route == null) return
        withContext(Dispatchers.IO) { runCatching { h.urlSeeds().filter(LocalWebServer::isLocalSeed).forEach { h.removeUrlSeed(it) } } }
        route?.files = emptyMap()
        signature = ""
        givenTo = null
    }

    /** The torrent was added to the session again (a new handle): its seed is given to it afresh. */
    fun handleReplaced() {
        signature = ""
        givenTo = null
    }

    /**
     * libtorrent banned the seed ([count] connections of it, which is one ban): pieces from it failed their check. Every link is
     * looked at again, with a few pieces picked at random, and the seed is given afresh. A link
     * whose pieces are wrong is [WebSeedProblem.BAD_DATA] then and leaves the seed. Banned again
     * and again with every link passing, the seed isn't given again (the peers go on without it).
     */
    fun banned(count: Int) {
        if (count <= 0) return
        val work = scope ?: return
        bans.incrementAndGet()
        if (reprobing?.isActive == true) return
        reprobing = work.launch(Dispatchers.IO) {
            route?.files = emptyMap()
            var found = false
            ArrayList(links.values).filter { it.usable }.forEach { link ->
                val key = "${link.seed.id}|${link.seed.url}"
                session.forgetLinkVerified(key)
                link.reset()
                link.probe(plansFor(link.seed, PROBE_PIECES_AFTER_BAN))
                if (!link.usable) found = true
                if (link.verified) session.markLinkVerified(key)
            }
            if (found) {
                // The one at fault is out: the others start with a clean slate.
                bans.set(0)
            } else if (bans.get() >= MAX_BANS) {
                links.values.forEach {
                    if (it.usable) {
                        session.forgetLinkVerified("${it.seed.id}|${it.seed.url}")
                        it.failBadData()
                    }
                }
            }
            generation.incrementAndGet()
        }
    }

    /** Up to [count] probes of [row]'s file, from pieces picked at random. */
    private fun plansFor(row: WebSeedEntity, count: Int): List<ProbePlan> {
        val shape = layout ?: return emptyList()
        val info = info ?: return emptyList()
        return List(count) { WebLink.planFor(shape, info, row.fileIndex) { own -> own.random() } }.filterNotNull()
    }

    /** "Try again" on a link that failed: checked once more, and the seed given afresh. */
    fun retry(rowId: Long) {
        val link = links[rowId] ?: return
        val key = "${link.seed.id}|${link.seed.url}"
        session.forgetLinkVerified(key)
        link.reset()
        bans.set(0)
        val work = scope ?: return
        work.launch(Dispatchers.IO) {
            link.probe(plansFor(link.seed, 1))
            if (link.verified) session.markLinkVerified(key)
            generation.incrementAndGet()
        }
    }

    /** Measures every link's speed; called once a beat. */
    fun measure(nowMs: Long) = links.values.forEach { it.measure(nowMs) }

    /** What the screens show for link [row]. */
    fun snapshot(row: WebSeedEntity, fileDone: Boolean, finished: Boolean, allowed: Boolean): WebSeed {
        if (blockedByProxy) return WebSeed(row.id, row.url, row.fileIndex, WebSeedState.Failed(WebSeedProblem.PROXY))
        if (row.id in invalid) return WebSeed(row.id, row.url, row.fileIndex, WebSeedState.Failed(WebSeedProblem.SIZE_MISMATCH))
        return links[row.id]?.snapshot(fileDone, finished, allowed) ?: WebSeed(row.id, row.url, row.fileIndex, if (finished) WebSeedState.Done else WebSeedState.Checking)
    }

    /** The torrent stops: its route goes, and the seed with it (it isn't kept in resume data). */
    fun close(h: TorrentHandle?) {
        runCatching { h?.takeIf { it.isValid }?.urlSeeds()?.filter(LocalWebServer::isLocalSeed)?.forEach { h.removeUrlSeed(it) } }
        route?.let { session.webServer().remove(it) }
        route = null
        links.values.forEach { it.close() }
        links.clear()
        signature = ""
        givenTo = null
    }

    private companion object {
        const val MAX_CONNECTIONS = 16

        /** A seed banned this many times fails its links: the data isn't the torrent's. */
        const val MAX_BANS = 3

        /** Pieces of a link's file read to find out whether its data is wrong, after a ban. */
        const val PROBE_PIECES_AFTER_BAN = 3
    }
}
