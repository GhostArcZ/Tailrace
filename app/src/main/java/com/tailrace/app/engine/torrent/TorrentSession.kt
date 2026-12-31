package com.tailrace.app.engine.torrent

import android.content.Context
import android.util.Log
import androidx.core.net.toUri
import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.data.network.ProxyRouting.Companion.sendingThrough
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.engine.http.withSeparateConnections
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.VpnState
import com.tailrace.app.engine.TimeSource
import com.tailrace.app.engine.TransferException
import com.tailrace.app.engine.withLimitOfTheHour
import com.tailrace.app.engine.VpnMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.info_hash_t
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one libtorrent session every torrent runs in, started the first time a torrent needs it.
 * It follows the settings while it runs: the proxy (Settings → Network), encryption and the
 * upload cap (Settings → Torrents), and, with "Only over a VPN", the VPN's addresses, which it
 * binds to so no peer connection can leave another way.
 *
 * Torrents are never auto-managed: the download engine decides which run, as it does for files.
 * Each torrent's state is kept in [records], with its file list once known, so a magnet link is
 * never asked for twice.
 */
@Singleton
class TorrentSession @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val vpn: VpnMonitor,
    @param:ApplicationScope private val scope: CoroutineScope,
    time: TimeSource,
) : TorrentInspector {
    /** With the speed limit as it is at this time of day. */
    private val currentSettings = settings.settings.withLimitOfTheHour(time)

    /** What is kept on disk of each torrent. */
    val records = TorrentRecords(context) { peerSources }

    /** Where a magnet link's file list is fetched: nothing is written there (upload mode). */
    private val scratchDir: File get() = File(context.cacheDir, "torrent-metadata").also { if (!it.isDirectory) it.mkdirs() }

    private val manager by lazy { SessionManager(false) }
    private val startLock = Mutex()

    @Volatile
    private var started = false

    /** Resume data asked for, by info-hash (hex): the alert completes it. */
    private val resumeWaiters = ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()

    private val alerts = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.SAVE_RESUME_DATA_FAILED.swig(),
            AlertType.URL_SEED.swig(),
            AlertType.FILE_ERROR.swig(),
            AlertType.TORRENT_CHECKED.swig(),
        )

        override fun alert(alert: Alert<*>) {
            val handle = (alert as? org.libtorrent4j.alerts.TorrentAlert<*>)?.handle() ?: return
            val key = runCatching { handle.infoHash().toHex() }.getOrNull() ?: return
            if (alert is org.libtorrent4j.alerts.FileErrorAlert) {
                val error = runCatching { alert.error() }.getOrNull()
                val file = runCatching { alert.filename() }.getOrNull().orEmpty()
                val message = runCatching { error?.message }.getOrNull().orEmpty().ifBlank { "disk error" }
                Log.w(TAG, "file error ($key): $message ${file.substringAfterLast('/')}")
                fileErrors[key] = FileError(code = runCatching { error?.value ?: 0 }.getOrDefault(0), message = if (file.isBlank()) message else "$message: ${file.substringAfterLast('/')}")
                return
            }
            if (alert is org.libtorrent4j.alerts.TorrentCheckedAlert) {
                checkedNow += key
                return
            }
            if (alert is org.libtorrent4j.alerts.UrlSeedAlert) {
                val url = runCatching { alert.serverUrl() }.getOrNull() ?: return
                val message = runCatching { alert.errorMessage().ifBlank { alert.error().message } }.getOrNull().orEmpty()
                // The local server's own seed (links to single files): a 404 for a file with no link is
                // its normal answer. Only a ban, for pieces that failed their check, matters.
                if (LocalWebServer.isLocalSeed(url)) {
                    if (message.contains("banned", ignoreCase = true)) localSeedBans.merge(key, 1, Int::plus)
                    return
                }
                val now = System.currentTimeMillis()
                urlSeedErrors.merge("$key $url", UrlSeedErrors(1, message, now)) { old, new ->
                    // Failures a long while apart are not "keeps failing".
                    UrlSeedErrors(if (now - old.at > URL_SEED_FORGET_MS) 1 else old.count + 1, new.message, now)
                }
                return
            }
            val waiter = resumeWaiters.remove(key) ?: return
            val bytes = (alert as? SaveResumeDataAlert)?.let {
                runCatching {
                    val params = it.params()
                    // The local server's seed is of this run only: another port and token next time.
                    params.urlSeeds = params.urlSeeds.orEmpty().filter { url -> !LocalWebServer.isLocalSeed(url) }
                    AddTorrentParams.writeResumeDataBuf(params)
                }.getOrNull()
            }
            waiter.complete(bytes)
        }
    }

    /** A torrent's disk error: its errno (0 when not one) and what it says, with the file's name. */
    data class FileError(val code: Int, val message: String)

    /**
     * Disk errors by info-hash (libtorrent's file_error alerts). libtorrent doesn't fail a torrent
     * for one: it puts it in upload mode (drops its seeds and waits) and tries again ten minutes
     * later, so a full disk or a folder it may no longer write in looked like a stalled download.
     */
    private val fileErrors = ConcurrentHashMap<String, FileError>()

    /** Torrents whose check ended since last asked, by info-hash. */
    private val checkedNow = ConcurrentHashMap.newKeySet<String>()

    /** Whether a check of torrent [handle] ended since last asked: a small one is over before it is seen to run. */
    fun takeChecked(handle: TorrentHandle): Boolean =
        runCatching { handle.infoHash().toHex() }.getOrNull()?.let { checkedNow.remove(it) } == true

    /** Times libtorrent banned the local server's seed (pieces from it failed their check), by info-hash, until taken. */
    private val localSeedBans = ConcurrentHashMap<String, Int>()

    /** How many times the local server's seed of torrent [handle] was banned since last asked. */
    fun takeLocalSeedBans(handle: TorrentHandle): Int {
        val key = runCatching { handle.infoHash().toHex() }.getOrNull() ?: return 0
        return localSeedBans.remove(key) ?: 0
    }

    /** The disk error torrent [handle] hit since last asked, if any. */
    fun takeFileError(handle: TorrentHandle): FileError? =
        runCatching { handle.infoHash().toHex() }.getOrNull()?.let { fileErrors.remove(it) }

    /** Mirror links' errors (libtorrent's url_seed alerts), by "info-hash url": how many, and the last. */
    private val urlSeedErrors = ConcurrentHashMap<String, UrlSeedErrors>()

    private class UrlSeedErrors(val count: Int, val message: String, val at: Long)

    /** Why mirror [url] of torrent [infoHash] is given up on, once it has failed [URL_SEED_TRIES] times; else null. */
    fun urlSeedFailure(infoHash: String, url: String): String? =
        urlSeedErrors["$infoHash $url"]?.takeIf { it.count >= URL_SEED_TRIES }?.message?.ifBlank { "failed" }

    fun forgetUrlSeed(infoHash: String, url: String) {
        urlSeedErrors.remove("$infoHash $url")
    }

    @Volatile
    var peerSources = PeerSources(dht = true, pex = true, lsd = true)
        private set

    /**
     * Writes [bytes] to the document [uri] (one the user made with the system's save dialog); with
     * nothing to write, or when writing fails, the empty document it made is taken away again.
     */
    fun writeDocument(uri: String, bytes: ByteArray?): Boolean {
        val doc = uri.toUri()
        val written = bytes != null && runCatching {
            context.contentResolver.openOutputStream(doc, "wt")?.use { it.write(bytes) } != null
        }.getOrDefault(false)
        if (!written) runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, doc) }
        return written
    }

    /** The settings the session was last given: web sources follow the same proxy. */
    @Volatile
    private var lastSettings: AppSettings? = null

    /**
     * The HTTP client web sources fetch with: [base] (cookies, timeouts) through the proxy when
     * torrent peer connections use it (Settings → Network → Use proxy for peer connections), not
     * the one for downloads.
     */
    fun webSeedClient(base: okhttp3.OkHttpClient): okhttp3.OkHttpClient {
        val proxy = lastSettings?.proxy?.takeIf { it.appliesToTorrentPeers() }
        val vpnOnly = vpnOnly(lastSettings, vpn.state.value)
        // The same one while the way out stays the same: fetchers are made again only when it changes.
        val last = webSeedClient
        last?.takeIf { it.proxy == proxy && it.vpnOnly == vpnOnly && it.base === base }?.let { return it.client }
        val made = buildWebSeedClient(base, proxy)
        webSeedClient = ClientFor(base, proxy, vpnOnly, made)
        // Connections made the old way aren't kept for the next request.
        last?.client?.connectionPool?.evictAll()
        return made
    }

    /** The VPN's addresses connections are bound to with "Only over a VPN"; null without that. */
    private fun vpnOnly(s: AppSettings?, v: VpnState): List<String>? = v.addresses.takeIf { s?.torrentVpnOnly == true }

    /** Connections to each web link: as many as a download gets (Settings → Default connections). */
    fun webSeedConnections(): Int = lastSettings?.defaultConnections ?: 1

    /** Whether torrents and their web sources may connect, by the settings as they are now (the session may not have started). */
    suspend fun mayConnect(): Boolean = !settings.settings.first().torrentVpnOnly || vpn.state.value.connected

    /** Web sources may fetch: not while "VPN only" is on and no VPN is connected (nothing may leave then). */
    fun webSeedsAllowed(): Boolean = !(lastSettings?.torrentVpnOnly == true && !vpn.state.value.connected)

    /**
     * Links to single files are a web seed on this phone's own address, which libtorrent would
     * send through the proxy when peer connections use it: that can't reach it, so they wait then.
     */
    fun proxyBlocksLinks(): Boolean = lastSettings?.proxy?.appliesToTorrentPeers() == true

    /** The server libtorrent's web seed for links to single files is: one for the app, started when first wanted. */
    internal fun webServer(): LocalWebServer = localWebServer ?: synchronized(this) {
        localWebServer ?: LocalWebServer { webSeedsAllowed() && !proxyBlocksLinks() }.also { localWebServer = it }
    }

    @Volatile
    private var localWebServer: LocalWebServer? = null

    /** What all web links keep of what they fetched, and how many of them are checked at once. */
    internal val linkChunks = ChunkCache()
    internal val linkChecks = kotlinx.coroutines.sync.Semaphore(LINK_CHECKS)

    /** Links whose first check passed, until the app is closed: a pause and resume doesn't read a piece from them again. */
    private val verifiedLinks = ConcurrentHashMap.newKeySet<String>()

    fun isLinkVerified(key: String): Boolean = key in verifiedLinks

    fun markLinkVerified(key: String) {
        verifiedLinks += key
    }

    fun forgetLinkVerified(key: String) {
        verifiedLinks -= key
    }

    /** Whether [endpoint] ("127.0.0.1:port", a peer's address) is a connection to the local server. */
    fun isLocalPeer(endpoint: String): Boolean {
        return LocalWebServer.isLocalEndpoint(endpoint, localWebServer?.port ?: 0)
    }

    private class ClientFor(
        val base: okhttp3.OkHttpClient,
        val proxy: com.tailrace.app.domain.model.ProxySettings?,
        val vpnOnly: List<String>?,
        val client: okhttp3.OkHttpClient,
    )

    @Volatile
    private var webSeedClient: ClientFor? = null

    private fun buildWebSeedClient(base: okhttp3.OkHttpClient, proxy: com.tailrace.app.domain.model.ProxySettings?): okhttp3.OkHttpClient {
        val names = ProxyRouting.directNames(base.dns)
        return base.newBuilder()
            // A pool of its own: a connection made some other way must not be taken over.
            .connectionPool(okhttp3.ConnectionPool())
            .socketFactory(VpnBoundSockets { vpnOnly(lastSettings, vpn.state.value) })
            // Names are asked for through the VPN too, or not at all: once it is gone the question would
            // go out over the plain network.
            .sendingThrough({ host -> if (webSeedsAllowed()) names.lookup(host) else throw UnknownHostException("No VPN to look a name up through") }) { proxy }
            .proxyAuthenticator(ProxyRouting.proxyAuthenticator { proxy ?: com.tailrace.app.domain.model.ProxySettings() })
            .build()
            .withSeparateConnections()
    }

    /** The running session; starts it (and its settings follower) the first time. */
    suspend fun session(): SessionManager = startLock.withLock {
        if (!started) {
            val initial = withContext(Dispatchers.IO) {
                val first = currentSettings.first()
                val initialVpn = vpn.state.value
                lastSettings = first
                val pack = pack(first, initialVpn)
                manager.addListener(alerts)
                manager.start(SessionParams(pack))
                first to initialVpn
            }
            started = true
            var lastKey = key(initial.first, initial.second)
            var way = wayOut(initial.first, initial.second)
            scope.launch {
                combine(currentSettings, vpn.state) { s, v ->
                    lastSettings = s
                    Triple(s, v, key(s, v))
                }
                    .distinctUntilChanged { a, b -> a.third == b.third }
                    .collect { (s, v, k) ->
                        if (k == lastKey) return@collect
                        lastKey = k
                        val pack = pack(s, v)
                        withContext(Dispatchers.IO) { runCatching { manager.applySettings(pack) } }
                        val next = wayOut(s, v)
                        // Without the VPN it needs, the engine stops them all; they start afresh with the next one.
                        if (next != way && !(s.torrentVpnOnly && !v.connected)) {
                            way = next
                            _rerouted.tryEmit(Unit)
                        }
                    }
            }
        }
        manager
    }

    /** How torrents get out: the proxy they go through (including credentials), and the VPN's addresses with "Only over a VPN". */
    private fun wayOut(s: AppSettings, v: VpnState) =
        s.proxy.takeIf { it.appliesToTorrents() }?.copy(forDownloads = false, forBrowser = false) to vpnOnly(s, v)

    private val _rerouted = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The proxy or the VPN torrents use changed, and the session has the new one. libtorrent takes it for new
     * connections only and keeps the peers it has: the engine starts the running torrents again.
     */
    val rerouted: SharedFlow<Unit> = _rerouted

    /** What the session's settings depend on, to apply them only when one of these changes. */
    private fun key(s: AppSettings, v: VpnState) = listOf(
        s.proxy, s.torrentRequireEncryption, s.torrentUploadLimit, s.speedLimit, s.torrentVpnOnly,
        v.connected.takeIf { s.torrentVpnOnly }, v.addresses.takeIf { s.torrentVpnOnly },
    )

    private fun pack(s: AppSettings, v: VpnState): SettingsPack {
        val (pack, sources) = sessionPack(s, v)
        peerSources = sources
        return pack
    }

    // region Adding and removing

    /** Torrents in the session only for their file list (the Add torrent sheet), by info-hash. */
    private val peeking = ConcurrentHashMap<String, TorrentHandle>()

    /**
     * Held while a torrent is looked for in the session and added to it, for a download or its file
     * list: what one of them just added would otherwise be another's "already running".
     */
    private val adding = Mutex()

    /** Every hash [hashes] names a torrent by: one with both a v1 and a v2 hash is found by either. */
    private fun hashesOf(hashes: info_hash_t): List<Sha1Hash> = listOfNotNull(
        Sha1Hash(hashes.get_best()),
        if (hashes.has_v1()) Sha1Hash(hashes.v1) else null,
    ).distinctBy { it.toHex() }

    /** The torrent of [params] in the session, by any of its hashes. */
    private fun find(session: SessionManager, params: AddTorrentParams): TorrentHandle? =
        hashesOf(params.infoHashes.swig()).firstNotNullOfOrNull { hash -> session.find(hash)?.takeIf { it.isValid } }

    /** The peek that is torrent [handle], if any: a magnet link may have asked for it by its other hash. */
    private fun peekOf(handle: TorrentHandle): String? = peeking.entries.firstOrNull { it.value == handle }?.key

    /**
     * Adds the torrent described by [params] to the session for a download. One that is there
     * only for its file list is taken out first (its fetch notices and stops), so the download
     * owns its handle; one another download runs is an error.
     */
    suspend fun add(params: AddTorrentParams): TorrentHandle {
        var added: TorrentHandle? = null
        try {
            return withContext(Dispatchers.IO) { addAlone(params) { added = it } }
        } catch (e: CancellationException) {
            // Paused or removed as it was added: with nobody left holding it, it would run on, and
            // the download couldn't start again.
            added?.let { withContext(NonCancellable) { remove(it) } }
            throw e
        }
    }

    private suspend fun addAlone(params: AddTorrentParams, onAdded: (TorrentHandle) -> Unit): TorrentHandle {
        val session = session()
        return adding.withLock {
            find(session, params)?.let { there ->
                peekOf(there)?.let { key ->
                    peeking.remove(key)
                    runCatching { session.remove(there) }
                }
            }
            // Removing is asynchronous in libtorrent: a peek taken out just now may still be found for a moment.
            var waited = 0L
            while (find(session, params) != null && waited < REMOVE_WAIT_MS) {
                delay(REMOVE_POLL_MS)
                waited += REMOVE_POLL_MS
            }
            if (find(session, params) != null) {
                throw TransferException(DownloadError.UNKNOWN, retryable = true, message = "The torrent is already running")
            }
            currentCoroutineContext().ensureActive()
            addRaw(session, params).also(onAdded)
        }
    }

    private fun addRaw(session: SessionManager, params: AddTorrentParams): TorrentHandle {
        val ec = error_code()
        val handle = session.swig().add_torrent(params.swig(), ec)
        if (ec.value() != 0 || !handle.is_valid) {
            throw TransferException(DownloadError.TORRENT_INVALID, retryable = false, message = ec.message())
        }
        return TorrentHandle(handle)
    }

    /** Takes the torrent out of the session; its files stay (and so does its resume data). */
    suspend fun remove(handle: TorrentHandle) = withContext(Dispatchers.IO) {
        if (handle.isValid) runCatching { session().remove(handle) }
    }

    /** The torrent's resume data now, or null when libtorrent couldn't give it in time. */
    suspend fun resumeData(handle: TorrentHandle): ByteArray? {
        if (!handle.isValid) return null
        val key = handle.infoHash().toHex()
        // Asked twice at once (Check files tapped twice): both get libtorrent's one answer.
        var asked = false
        val waiter = resumeWaiters.computeIfAbsent(key) { asked = true; CompletableDeferred() }
        if (asked) {
            try {
                // Asked for even when cancelled right here: the save made as the torrent stops would
                // otherwise wait for this one's answer, which never came.
                withContext(NonCancellable + Dispatchers.IO) { handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
            } catch (e: Exception) {
                resumeWaiters.remove(key, waiter)
                throw e
            }
        }
        return withTimeoutOrNull(RESUME_TIMEOUT_MS) { waiter.await() }.also { resumeWaiters.remove(key, waiter) }
    }

    /** Forgets everything kept for download [id]: it was removed. */
    fun discard(id: Long) {
        val hash = records.discard(id)
        if (hash != null) {
            fileErrors.remove(hash)
            localSeedBans.remove(hash)
            urlSeedErrors.keys.removeIf { it.startsWith("$hash ") }
        }
    }

    // endregion

    // region TorrentInspector

    override suspend fun parse(bytes: ByteArray): TorrentMeta = withContext(Dispatchers.IO) { TorrentReader.parse(bytes, scratchDir) }

    override fun fetch(magnet: String): Flow<MetadataProgress> = flow {
        val params = try {
            AddTorrentParams.parseMagnetUri(magnet)
        } catch (e: Exception) {
            emit(MetadataProgress.Failed(DownloadError.TORRENT_INVALID, e.message))
            return@flow
        }
        // With "Only over a VPN", not even the file list is asked for without one.
        val vpnHold = combine(settings.settings, vpn.state) { st, v -> st.torrentVpnOnly && !v.connected }
        if (vpnHold.first()) {
            emit(MetadataProgress.WaitingForVpn)
            vpnHold.first { !it }
        }
        val session = session()
        val key = params.infoHashes.best.toHex()
        var existing: TorrentHandle? = null
        val handle = adding.withLock {
            // A download already running this torrent knows its list: it is read from there, never removed.
            existing = find(session, params)?.takeIf { peekOf(it) == null }
            existing ?: run {
                params.savePath = scratchDir.absolutePath
                // Only the file list: upload mode writes nothing, and the torrent isn't queued.
                val flags = params.flags.and_(TorrentFlagsAutoManaged.inv()).and_(TorrentFlagsPaused.inv()).or_(TorrentFlagsUploadMode)
                params.flags = flags
                addRaw(session, params).also { peeking[key] = it }
            }
        }
        try {
            var deadline = System.currentTimeMillis() + METADATA_TIMEOUT_MS
            while (true) {
                // Taken over by a download meanwhile: the sheet's job is done or no longer wanted.
                if (!handle.isValid) return@flow
                val status = runCatching { handle.status() }.getOrNull() ?: return@flow
                if (status.hasMetadata()) {
                    // Taken out between the two: libtorrent has nothing left to say of it.
                    val info = runCatching { handle.torrentFile() }.getOrNull()?.takeIf { it.isValid } ?: return@flow
                    val full = AddTorrentParams()
                    full.setTorrentInfo(info)
                    full.trackers = params.trackers
                    full.peers(params.peers())
                    full.urlSeeds = params.urlSeeds
                    emit(MetadataProgress.Found(TorrentReader.metaOf(info, full)))
                    return@flow
                }
                if (System.currentTimeMillis() > deadline) {
                    emit(MetadataProgress.Failed(DownloadError.TORRENT_NO_METADATA))
                    return@flow
                }
                if (existing == null && vpnHold.first()) {
                    // The VPN dropped while asking: stop asking until it is back, pausing the timeout.
                    // (A download's own torrent is the engine's to stop, never paused from here.)
                    val pausedAt = System.currentTimeMillis()
                    runCatching { handle.pause() }
                    emit(MetadataProgress.WaitingForVpn)
                    vpnHold.first { !it }
                    deadline += (System.currentTimeMillis() - pausedAt).coerceAtLeast(0L)
                    runCatching { handle.resume() }
                }
                emit(MetadataProgress.Searching(status.numPeers()))
                delay(POLL_MS)
            }
        } finally {
            // Only its own peek, and only if no download took it over meanwhile.
            if (existing == null && peeking.remove(key, handle)) withContext(NonCancellable) { remove(handle) }
        }
    }.flowOn(Dispatchers.IO)

    // endregion

    companion object {
        private const val TAG = "TorrentSession"
        const val PORT = 6881
        private const val LINK_CHECKS = 4

        private const val RESUME_TIMEOUT_MS = 5_000L
        private const val METADATA_TIMEOUT_MS = 180_000L
        private const val POLL_MS = 500L

        /**
         * libtorrent retries a mirror a few seconds after an error (see [sessionPack]); after this many
         * in a row (each less than [URL_SEED_FORGET_MS] after the last) it is shown as not working and taken off.
         */
        private const val URL_SEED_TRIES = 8
        private const val URL_SEED_FORGET_MS = 120_000L

        private const val REMOVE_WAIT_MS = 3_000L
        private const val REMOVE_POLL_MS = 100L

        val TorrentFlagsAutoManaged: torrent_flags_t get() = org.libtorrent4j.TorrentFlags.AUTO_MANAGED
        val TorrentFlagsPaused: torrent_flags_t get() = org.libtorrent4j.TorrentFlags.PAUSED
        val TorrentFlagsUploadMode: torrent_flags_t get() = org.libtorrent4j.TorrentFlags.UPLOAD_MODE
        val TorrentFlagsSequential: torrent_flags_t get() = org.libtorrent4j.TorrentFlags.SEQUENTIAL_DOWNLOAD
    }
}
