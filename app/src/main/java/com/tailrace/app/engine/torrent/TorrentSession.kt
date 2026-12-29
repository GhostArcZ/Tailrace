package com.tailrace.app.engine.torrent

import android.content.Context
import android.util.Log
import androidx.core.net.toUri
import com.tailrace.app.data.network.ProxyRouting.Companion.sendingThrough
import com.tailrace.app.engine.writeAtomically
import com.tailrace.app.BuildConfig
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.engine.http.withSeparateConnections
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import com.tailrace.app.domain.model.TorrentFile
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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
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
 * Each torrent's state is kept as libtorrent resume data in [dataDir] (`<id>.resume`), which also
 * holds its file list once known, so a magnet link is never asked for twice.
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

    /** Resume data and file lists, by download. Made once, then made again only if it went. */
    val dataDir: File get() = ensured(File(context.filesDir, "torrents"))

    /** Where a magnet link's file list is fetched: nothing is written there (upload mode). */
    private val scratchDir: File get() = ensured(File(context.cacheDir, "torrent-metadata"))

    private fun ensured(dir: File): File = dir.also { if (!it.isDirectory) it.mkdirs() }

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

    /**
     * Takes mirror [url] out of a stopped torrent's resume data (which keeps a torrent's web seeds):
     * removed while it wasn't running, it would come back with it.
     */
    fun dropUrlSeed(id: Long, url: String) {
        editResume(id) { params ->
            val seeds = params.urlSeeds.orEmpty()
            if (url !in seeds) return@editResume false
            params.urlSeeds = seeds.filter { it != url }
            true
        }
    }

    /** Changes a stopped torrent's resume data: [change] says whether it changed anything. */
    fun editResume(id: Long, change: (AddTorrentParams) -> Boolean) {
        val file = resumeFile(id).takeIf { it.isFile } ?: return
        val params = readResume(file.readBytes()) ?: return
        if (!change(params)) return
        val bytes = runCatching { AddTorrentParams.writeResumeDataBuf(params) }.getOrNull() ?: return
        file.writeAtomically(bytes)
    }

    /** Whether peers are found through the DHT, peer exchange and local discovery, as the session is set now. */
    data class PeerSources(val dht: Boolean, val pex: Boolean, val lsd: Boolean)

    @Volatile
    var peerSources = PeerSources(dht = true, pex = true, lsd = true)
        private set

    /** A saved state as last read by [liveFromResume], and the file it was read from as it was then. */
    private class ReadResume(val id: Long, val modified: Long, val size: Long, val live: com.tailrace.app.domain.model.TorrentLive?)

    @Volatile
    private var lastRead: ReadResume? = null

    /**
     * What a stopped torrent's saved data says of it: its trackers, and what its file says of
     * itself. The details screen asks every second: the file (megabytes, for a big torrent) is
     * read again only once it has changed.
     */
    fun liveFromResume(id: Long): com.tailrace.app.domain.model.TorrentLive? {
        val file = resumeFile(id)
        val modified = file.lastModified()
        val size = file.length()
        val read = lastRead?.takeIf { it.id == id && it.modified == modified && it.size == size }
            ?: ReadResume(id, modified, size, readLive(file)).also { lastRead = it }
        val live = read.live ?: return null
        // Settings, not the torrent: they can change meanwhile.
        val sources = peerSources
        return live.copy(dht = sources.dht && !live.isPrivate, pex = sources.pex && !live.isPrivate, lsd = sources.lsd && !live.isPrivate)
    }

    private fun readLive(file: File): com.tailrace.app.domain.model.TorrentLive? {
        val params = file.takeIf { it.isFile }?.readBytes()?.let(::readResume) ?: return null
        val swig = params.swig()
        val tiers = runCatching { params.trackerTiers }.getOrNull()
        val trackers = params.trackers.orEmpty().mapIndexed { i, url ->
            com.tailrace.app.domain.model.TorrentTracker(url, tier = tiers?.getOrNull(i)?.coerceAtLeast(0) ?: 0)
        }
        val private = params.torrentInfo?.isPrivate == true
        return com.tailrace.app.domain.model.TorrentLive(
            trackers = trackers,
            comment = runCatching { swig.comment }.getOrNull()?.takeIf { it.isNotBlank() },
            createdBy = runCatching { swig.created_by }.getOrNull()?.takeIf { it.isNotBlank() },
            createdAt = runCatching { swig.creation_date }.getOrNull()?.takeIf { it > 0 }?.let { java.time.Instant.ofEpochSecond(it) },
            isPrivate = private,
            savePath = runCatching { swig.save_path }.getOrNull()?.takeIf { it.isNotBlank() },
            activeSeconds = runCatching { swig.active_time.toLong() }.getOrDefault(0),
            seedingSeconds = runCatching { swig.seeding_time.toLong() }.getOrDefault(0),
        )
    }

    /**
     * The torrent's `.torrent` file, from its resume data (the file list as it came, its trackers
     * in their tiers and its web seeds); null before a magnet link's file list is known.
     */
    fun torrentFile(id: Long): ByteArray? {
        val bytes = resumeFile(id).takeIf { it.isFile }?.readBytes() ?: return null
        val params = readResume(bytes) ?: return null
        val swig = params.swig()
        val urls = params.trackers.orEmpty()
        val tiers = runCatching { params.trackerTiers }.getOrNull()
        val grouped = urls.withIndex().groupBy { (i, _) -> tiers?.getOrNull(i) ?: 0 }.toSortedMap().values.map { group -> group.map { it.value } }
        return TorrentFileWriter.fromResume(
            resume = bytes,
            trackers = grouped,
            urlSeeds = params.urlSeeds.orEmpty().filter { !LocalWebServer.isLocalSeed(it) },
            comment = runCatching { swig.comment }.getOrNull(),
            createdBy = runCatching { swig.created_by }.getOrNull(),
            creationDate = runCatching { swig.creation_date }.getOrNull(),
        )
    }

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
        // The same one while the proxy stays the same: fetchers are made again only when it changes.
        webSeedClient?.takeIf { it.first == proxy && it.second.base === base }?.let { return it.second.client }
        val made = buildWebSeedClient(base, proxy)
        webSeedClient = proxy to ClientFor(base, made)
        return made
    }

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

    private class ClientFor(val base: okhttp3.OkHttpClient, val client: okhttp3.OkHttpClient)

    @Volatile
    private var webSeedClient: Pair<com.tailrace.app.domain.model.ProxySettings?, ClientFor>? = null

    private fun buildWebSeedClient(base: okhttp3.OkHttpClient, proxy: com.tailrace.app.domain.model.ProxySettings?): okhttp3.OkHttpClient {
        return base.newBuilder()
            // A pool of its own: a connection made some other way must not be taken over.
            .connectionPool(okhttp3.ConnectionPool())
            .socketFactory(VpnBoundSockets { if (lastSettings?.torrentVpnOnly == true) vpn.state.value.addresses else null })
            .sendingThrough { proxy }
            .proxyAuthenticator(com.tailrace.app.data.network.ProxyRouting.proxyAuthenticator { proxy ?: com.tailrace.app.domain.model.ProxySettings() })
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
            var way = wayOut(initial.first)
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
                        runCatching { manager.applySettings(pack) }
                        val next = wayOut(s)
                        if (next != way) {
                            way = next
                            _rerouted.tryEmit(Unit)
                        }
                    }
            }
        }
        manager
    }

    /** The proxy torrents go through (including credentials), or null when direct. */
    private fun wayOut(s: AppSettings): com.tailrace.app.domain.model.ProxySettings? =
        s.proxy.takeIf { it.appliesToTorrents() }?.copy(forDownloads = false, forBrowser = false)

    private val _rerouted = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The proxy torrents use changed, and the session has the new one. libtorrent takes it for new
     * connections only and keeps the peers it has: the engine starts the running torrents again.
     */
    val rerouted: SharedFlow<Unit> = _rerouted

    /** What the session's settings depend on, to apply them only when one of these changes. */
    private fun key(s: AppSettings, v: VpnState) = listOf(
        s.proxy, s.torrentRequireEncryption, s.torrentUploadLimit, s.speedLimit, s.torrentVpnOnly,
        v.connected.takeIf { s.torrentVpnOnly }, v.addresses.takeIf { s.torrentVpnOnly },
    )

    /** libtorrent's settings for the app's: see the class comment. */
    private fun pack(s: AppSettings, v: VpnState): SettingsPack {
        val pack = SettingsPack()
        pack.setString(settings_pack.string_types.user_agent.swigValue(), "Tailrace/${BuildConfig.VERSION_NAME} libtorrent/${runCatching { libtorrent.version() }.getOrDefault("2")}")
        pack.setInteger(settings_pack.int_types.alert_mask.swigValue(), ALERT_MASK)
        // The engine runs and pauses torrents itself: libtorrent's own queue must not hold any back.
        pack.activeDownloads(-1)
        pack.activeSeeds(-1)
        pack.activeLimit(-1)
        pack.connectionsLimit(CONNECTIONS)
        // A torrent with very many files has a file list over libtorrent's 3 MB: a magnet link to it never got one.
        pack.setInteger(settings_pack.int_types.max_metadata_size.swigValue(), MAX_METADATA_BYTES)
        pack.setInteger(settings_pack.int_types.urlseed_wait_retry.swigValue(), WEB_SEED_RETRY_S)
        pack.setInteger(settings_pack.int_types.urlseed_max_request_bytes.swigValue(), WEB_SEED_REQUEST_BYTES)
        pack.setInteger(settings_pack.int_types.max_web_seed_connections.swigValue(), WEB_SEED_CONNECTIONS)
        // Files are written where the user wants them (Download/), which goes through Android's
        // shared-storage layer (MediaProvider's FUSE daemon). Its node tracking has crashed under many
        // threads opening and memory-mapping files at once (seen on Android 17), so: one disk
        // thread, every file opened once and kept open, plain reads and writes, no memory mapping.
        pack.setInteger(settings_pack.int_types.aio_threads.swigValue(), 1)
        pack.setInteger(settings_pack.int_types.hashing_threads.swigValue(), 1)
        pack.setInteger(settings_pack.int_types.file_pool_size.swigValue(), FILE_POOL)
        pack.setInteger(settings_pack.int_types.close_file_interval.swigValue(), 0)
        pack.setInteger(settings_pack.int_types.disk_write_mode.swigValue(), settings_pack.mmap_write_mode_t.always_pwrite.swigValue())
        pack.setInteger(settings_pack.int_types.mmap_file_size_cutoff.swigValue(), Int.MAX_VALUE)
        pack.uploadRateLimit(s.torrentUploadLimit.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
        // The engine shares this out among files and torrents ([SpeedShare]); here it only holds the torrents together to it.
        pack.downloadRateLimit(s.speedLimit.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())

        val forced = s.torrentRequireEncryption
        val policy = if (forced) settings_pack.enc_policy.pe_forced else settings_pack.enc_policy.pe_enabled
        pack.setInteger(settings_pack.int_types.out_enc_policy.swigValue(), policy.swigValue())
        pack.setInteger(settings_pack.int_types.in_enc_policy.swigValue(), policy.swigValue())
        pack.setInteger(
            settings_pack.int_types.allowed_enc_level.swigValue(),
            (if (forced) settings_pack.enc_level.pe_rc4 else settings_pack.enc_level.pe_both).swigValue(),
        )

        // Bound to the VPN's own addresses: once it drops they are gone, and so is every way out.
        val vpnAddresses = v.addresses.filter { it.isNotBlank() }.takeIf { s.torrentVpnOnly && v.connected }.orEmpty()
        // A VPN is required and missing (or has no bindable addresses yet): nothing may leave at all.
        val sealed = s.torrentVpnOnly && (!v.connected || vpnAddresses.isEmpty())
        if (sealed) {
            pack.listenInterfaces("127.0.0.1:$PORT")
            pack.setString(settings_pack.string_types.outgoing_interfaces.swigValue(), "127.0.0.1")
        } else if (vpnAddresses.isNotEmpty()) {
            pack.listenInterfaces(vpnAddresses.joinToString(",") { a -> if (a.contains(':')) "[$a]:$PORT" else "$a:$PORT" })
            pack.setString(settings_pack.string_types.outgoing_interfaces.swigValue(), vpnAddresses.joinToString(","))
        } else {
            pack.listenInterfaces("0.0.0.0:$PORT,[::]:$PORT")
            pack.setString(settings_pack.string_types.outgoing_interfaces.swigValue(), "")
        }

        val proxy = s.proxy.takeIf { it.appliesToTorrents() }
        val route = torrentProxyPolicy(s.proxy, vpnAddresses, sealed)
        if (proxy != null) {
            val type = when (proxy.type) {
                ProxyType.HTTP -> if (proxy.auth) settings_pack.proxy_type_t.http_pw else settings_pack.proxy_type_t.http
                else -> if (proxy.auth) settings_pack.proxy_type_t.socks5_pw else settings_pack.proxy_type_t.socks5
            }
            pack.setInteger(settings_pack.int_types.proxy_type.swigValue(), type.swigValue())
            pack.setString(settings_pack.string_types.proxy_hostname.swigValue(), proxy.host.removePrefix("[").removeSuffix("]"))
            pack.setInteger(settings_pack.int_types.proxy_port.swigValue(), proxy.port)
            pack.setString(settings_pack.string_types.proxy_username.swigValue(), if (proxy.auth) proxy.username else "")
            pack.setString(settings_pack.string_types.proxy_password.swigValue(), if (proxy.auth) proxy.password else "")
            pack.setBoolean(settings_pack.bool_types.proxy_hostnames.swigValue(), true)
            // "Use proxy for peer connections" (qBittorrent's): off, peers and web seeds connect directly.
            pack.setBoolean(settings_pack.bool_types.proxy_peer_connections.swigValue(), route.proxyPeers)
            pack.setBoolean(settings_pack.bool_types.proxy_tracker_connections.swigValue(), route.proxyTrackers)
        } else {
            pack.setInteger(settings_pack.int_types.proxy_type.swigValue(), settings_pack.proxy_type_t.none.swigValue())
            pack.setBoolean(settings_pack.bool_types.proxy_peer_connections.swigValue(), false)
        }
        // With peers through the proxy nothing may go around it: no µTP, no port mapping on the
        // router, no local discovery, and over HTTP (which carries no UDP) no DHT either.
        pack.setBoolean(settings_pack.bool_types.enable_outgoing_utp.swigValue(), route.enableUtp)
        pack.setBoolean(settings_pack.bool_types.enable_incoming_utp.swigValue(), route.enableUtp)
        pack.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), route.enableUpnp)
        pack.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), route.enableNatPmp)
        pack.setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), route.enableLsd)
        pack.setBoolean(settings_pack.bool_types.enable_dht.swigValue(), route.enableDht)
        peerSources = route.peerSources
        return pack
    }

    // region Adding and removing

    /** Torrents in the session only for their file list (the Add torrent sheet), by info-hash. */
    private val peeking = ConcurrentHashMap<String, TorrentHandle>()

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
        val best = params.infoHashes.best
        peeking.remove(best.toHex())?.let { peek -> if (peek.isValid) runCatching { session.remove(peek) } }
        // Removing is asynchronous in libtorrent: a peek taken out just now may still be found for a moment.
        var waited = 0L
        while (session.find(best)?.isValid == true && waited < REMOVE_WAIT_MS) {
            delay(REMOVE_POLL_MS)
            waited += REMOVE_POLL_MS
        }
        session.find(best)?.takeIf { it.isValid }?.let {
            throw TransferException(DownloadError.UNKNOWN, retryable = true, message = "The torrent is already running")
        }
        currentCoroutineContext().ensureActive()
        return addRaw(session, params).also(onAdded)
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

    fun resumeFile(id: Long): File = File(dataDir, "$id.resume")

    /** File lists by download, read once: from a running torrent, or a stopped one's resume data. */
    private val metaCache = ConcurrentHashMap<Long, TorrentMeta>()

    fun cachedMeta(id: Long, compute: () -> TorrentMeta): TorrentMeta = metaCache.getOrPut(id) { compute().withoutBytes() }

    /** The list alone: the metadata itself (megabytes for a big torrent) is on disk. */
    private fun TorrentMeta.withoutBytes() = if (bytes.isEmpty()) this else copy(bytes = ByteArray(0))

    /**
     * A stopped torrent's file list, from the small file written beside its resume data (no
     * native code on the way: the lists ask for it often); null while a magnet link's list isn't known.
     */
    fun storedMeta(id: Long): TorrentMeta? = metaCache[id] ?: runCatching {
        val file = filesFile(id).takeIf { it.isFile } ?: return metaFromResume(id)
        Json.decodeFromString(StoredFiles.serializer(), file.readText()).toMeta()
    }.getOrNull()?.also { metaCache[id] = it }

    /** Ids whose resume data was looked at for a file list and had none: not read again. */
    private val noMeta = ConcurrentHashMap.newKeySet<Long>()

    /**
     * A torrent finished before its file list was kept beside its resume data:
     * the list read from the resume data once, and kept for next time.
     */
    private fun metaFromResume(id: Long): TorrentMeta? {
        if (id in noMeta) return null
        val bytes = resumeFile(id).takeIf { it.isFile }?.readBytes()
        val meta = bytes?.let(::readResume)?.let { params -> params.torrentInfo?.let { metaOf(it, params) } }
        if (meta == null) {
            noMeta += id
            return null
        }
        remember(id, meta)
        return meta
    }

    /** Saves download [id]'s resume data, which may hold a file list it didn't before. */
    fun saveResume(id: Long, bytes: ByteArray) {
        resumeFile(id).writeAtomically(bytes)
        noMeta -= id
    }

    /** Saves a new torrent's resume data ([TorrentMeta.bytes]) and file list for download [id]. */
    fun store(id: Long, meta: TorrentMeta) {
        if (meta.bytes.isNotEmpty()) resumeFile(id).writeAtomically(meta.bytes)
        remember(id, meta)
    }

    /**
     * What "Open" opens for a finished torrent: its one file, or the biggest file it was asked for
     * in the folder it made (a folder can't be opened); the folder copied to a picked folder as is.
     * With the name and type of what it is.
     */
    fun openable(d: com.tailrace.app.data.db.DownloadEntity): Triple<String, String, String?>? {
        val final = d.finalPath ?: return null
        val meta = storedMeta(d.id)
        if (meta == null || !meta.rootIsFolder) return Triple(final, d.fileName, d.mimeType)
        val main = meta.files.filter { d.priorityOf(it.index) != com.tailrace.app.domain.model.FilePriority.SKIP }.maxByOrNull { it.sizeBytes }
            ?: return Triple(final, d.fileName, d.mimeType)
        // A folder copied to a picked folder: its main file's document, when it can be named.
        val path = com.tailrace.app.engine.android.AndroidPartFiles.fileInTorrent(final, main.path) ?: return Triple(final, d.fileName, d.mimeType)
        return Triple(path, main.name, com.tailrace.app.engine.android.AndroidPartFiles.mimeTypeOf(main.name, null))
    }

    /** Keeps [meta]'s file list for download [id] (when it arrives, for a magnet link). */
    fun remember(id: Long, meta: TorrentMeta) {
        metaCache[id] = meta.withoutBytes()
        noMeta -= id
        runCatching { filesFile(id).writeAtomically(Json.encodeToString(StoredFiles.serializer(), StoredFiles.of(meta)).toByteArray()) }
    }

    /**
     * The copy in a picked folder that download [id]'s checked files will replace (Check files
     * copied it back to app storage): kept on disk, so a restart in between still replaces it.
     */
    fun replacedCopyFile(id: Long): File = File(dataDir, "$id.replaces")

    /** Kept beside a torrent that goes on from files that were there: their paths, once it has started. */
    private fun existingFile(id: Long): File = File(dataDir, "$id.existing")

    /** The user chose to go on from the files already in the folder of download [id]. */
    fun useExisting(id: Long) = existingFile(id).writeAtomically(ByteArray(0))

    fun usesExisting(id: Long): Boolean = existingFile(id).isFile

    fun noteExisting(id: Long, paths: List<String>) = existingFile(id).writeAtomically(Json.encodeToString(paths).toByteArray())

    /** There while the folder of download [id] may still change: its name, so what it could meet there, isn't known yet. */
    private fun undecidedFile(id: Long): File = File(dataDir, "$id.undecided")

    /**
     * Whether download [id] is a magnet link that hasn't settled on its folder ([TorrentStorage.startingDir]).
     * Its resume data can't tell: that may hold the file list already, saved as it was stopped just then.
     */
    fun isFolderUndecided(id: Long): Boolean = undecidedFile(id).isFile

    fun setFolderUndecided(id: Long, undecided: Boolean) {
        val file = undecidedFile(id)
        if (undecided) file.writeAtomically(ByteArray(0)) else file.delete()
    }

    /** Files that were there before download [id] started (relative to its folder): the user's, not the download's. */
    fun existingBefore(id: Long): Set<String> = runCatching {
        existingFile(id).takeIf { it.isFile }?.readText()?.takeIf { it.isNotEmpty() }?.let { Json.decodeFromString<List<String>>(it) }.orEmpty().toSet()
    }.getOrDefault(emptySet())

    /** Forgets everything kept for download [id]: it was removed. */
    fun discard(id: Long) {
        val hash = metaCache.remove(id)?.sessionHash
        resumeFile(id).delete()
        filesFile(id).delete()
        replacedCopyFile(id).delete()
        existingFile(id).delete()
        undecidedFile(id).delete()
        noMeta -= id
        if (hash != null) {
            fileErrors.remove(hash)
            localSeedBans.remove(hash)
            urlSeedErrors.keys.removeIf { it.startsWith("$hash ") }
        }
    }

    private fun filesFile(id: Long): File = File(dataDir, "$id.files.json")

    /** Params to add a torrent from its saved resume data, or null when there is none (or it is damaged). */
    fun readResume(bytes: ByteArray): AddTorrentParams? = synchronized(nativeLock) {
        // Held in a variable and deleted after: a temporary could be collected (and its native
        // buffer freed) while libtorrent is still reading it.
        val buffer = Vectors.bytes2byte_vector(bytes)
        val ec = error_code()
        try {
            val p = libtorrent.read_resume_data_ex(buffer, ec)
            if (ec.value() != 0) null else AddTorrentParams(p)
        } finally {
            buffer.delete()
        }
    }

    // endregion

    // region TorrentInspector

    override suspend fun parse(bytes: ByteArray): TorrentMeta = withContext(Dispatchers.IO) { synchronized(nativeLock) { parseLocked(bytes) } }

    private fun parseLocked(bytes: ByteArray): TorrentMeta {
        // libtorrent reads a .torrent from a file, trackers and all (they aren't part of its info).
        val file = File.createTempFile("add", ".torrent", scratchDir)
        try {
            file.writeBytes(bytes)
            val ec = error_code()
            // The app's own limit has been checked: libtorrent's is lower.
            val limits = org.libtorrent4j.swig.load_torrent_limits().apply { max_buffer_size = maxOf(max_buffer_size, bytes.size) }
            val raw = libtorrent.load_torrent_file(file.absolutePath, ec, limits)
            val ti = raw.ti_ptr()
            if (ec.value() != 0 || ti == null || !ti.is_valid) {
                throw TransferException(DownloadError.TORRENT_INVALID, retryable = false, message = ec.message().ifBlank { "Not a valid torrent" })
            }
            return metaOf(TorrentInfo(ti), AddTorrentParams(raw))
        } catch (e: TransferException) {
            throw e
        } catch (e: Exception) {
            throw TransferException(DownloadError.TORRENT_INVALID, retryable = false, message = e.message ?: e.toString(), cause = e)
        } finally {
            file.delete()
        }
    }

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
        // A download already running this torrent knows its list: it is read from there, never removed.
        val existing = session.find(params.infoHashes.best)?.takeIf { it.isValid && peeking[key] != it }
        val handle = existing ?: run {
            params.savePath = scratchDir.absolutePath
            // Only the file list: upload mode writes nothing, and the torrent isn't queued.
            val flags = params.flags.and_(TorrentFlagsAutoManaged.inv()).and_(TorrentFlagsPaused.inv()).or_(TorrentFlagsUploadMode)
            params.flags = flags
            withContext(Dispatchers.IO) { addRaw(session, params) }.also { peeking[key] = it }
        }
        try {
            var deadline = System.currentTimeMillis() + METADATA_TIMEOUT_MS
            while (true) {
                // Taken over by a download meanwhile: the sheet's job is done or no longer wanted.
                if (!handle.isValid) return@flow
                val status = handle.status()
                if (status.hasMetadata()) {
                    val info = handle.torrentFile()
                    val full = AddTorrentParams()
                    full.setTorrentInfo(info)
                    full.trackers = params.trackers
                    full.peers(params.peers())
                    full.urlSeeds = params.urlSeeds
                    emit(MetadataProgress.Found(metaOf(info, full)))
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
                    handle.pause()
                    emit(MetadataProgress.WaitingForVpn)
                    vpnHold.first { !it }
                    deadline += (System.currentTimeMillis() - pausedAt).coerceAtLeast(0L)
                    handle.resume()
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
        /** libtorrent's parsing, one at a time. */
        private val nativeLock = Any()

        private const val TAG = "TorrentSession"
        const val PORT = 6881
        private const val CONNECTIONS = 200
        private const val LINK_CHECKS = 4
        private const val MAX_METADATA_BYTES = 30 * 1024 * 1024

        /** Open files kept, across all torrents: enough that none is closed and opened again. */
        private const val FILE_POOL = 1_000
        private const val RESUME_TIMEOUT_MS = 5_000L
        private const val METADATA_TIMEOUT_MS = 180_000L
        private const val POLL_MS = 500L

        /**
         * libtorrent retries a mirror a few seconds after an error ([WEB_SEED_RETRY_S]); after this many
         * in a row (each less than [URL_SEED_FORGET_MS] after the last) it is shown as not working and taken off.
         */
        private const val URL_SEED_TRIES = 8
        private const val URL_SEED_FORGET_MS = 120_000L

        /** libtorrent waits this long (it waits 30 s) before asking a web seed again after an error: a file the local seed has no link for is answered 404. */
        private const val WEB_SEED_RETRY_S = 3

        /** Bytes of one request to a web seed: neighbouring pieces in one range, but not so many that a slower seed holds pieces others finish (and sends the rest twice). */
        private const val WEB_SEED_REQUEST_BYTES = 1 shl 19

        /** Connections to web seeds at once, for one torrent (libtorrent's is 3). */
        private const val WEB_SEED_CONNECTIONS = 16
        private const val REMOVE_WAIT_MS = 3_000L
        private const val REMOVE_POLL_MS = 100L

        /** error | storage | tracker | status: what the session reports on. */
        private const val ALERT_MASK = 1 or 8 or 16 or 64

        val TorrentFlagsAutoManaged: torrent_flags_t get() = org.libtorrent4j.TorrentFlags.AUTO_MANAGED
        val TorrentFlagsPaused: torrent_flags_t get() = org.libtorrent4j.TorrentFlags.PAUSED
        val TorrentFlagsUploadMode: torrent_flags_t get() = org.libtorrent4j.TorrentFlags.UPLOAD_MODE
        val TorrentFlagsSequential: torrent_flags_t get() = org.libtorrent4j.TorrentFlags.SEQUENTIAL_DOWNLOAD

        /** The files and figures of [info], with [params] (holding it) as resume data to add it from. */
        fun metaOf(info: TorrentInfo, params: AddTorrentParams): TorrentMeta {
            val storage = info.files()
            val name = info.name()
            // A torrent with a "files" list makes a folder (even for one file); a single-file one doesn't.
            val first = storage.filePath(0).replace('\\', '/')
            val rootIsFolder = first.contains('/')
            val root = if (rootIsFolder) first.substringBefore('/') else first
            val files = (0 until storage.numFiles()).filterNot { storage.padFileAt(it) }.map { i ->
                val path = storage.filePath(i).replace('\\', '/')
                TorrentFile(
                    index = i,
                    // Inside the torrent's own folder: the folder is the torrent, not part of each file.
                    path = if (rootIsFolder) path.removePrefix("$root/") else path,
                    sizeBytes = storage.fileSize(i),
                )
            }
            val trackers = params.trackers.size
            val magnet = runCatching { libtorrent.make_magnet_uri(params.swig()) }.getOrNull()
                ?: "magnet:?xt=urn:btih:${info.infoHash().toHex()}"
            val hash = hashOf(info)
            Log.d(TAG, "Read torrent $hash: ${files.size} files")
            return TorrentMeta(
                name = name,
                infoHash = hash,
                files = files,
                pieceSize = info.pieceLength().toLong(),
                pieceCount = info.numPieces(),
                trackers = trackers,
                magnet = MagnetLinks.shortened(magnet),
                bytes = AddTorrentParams.writeResumeDataBuf(params),
                root = root,
                rootIsFolder = rootIsFolder,
                sessionHash = info.infoHash().toHex(),
            )
        }

        /**
         * The hash [info] is known by (see [TorrentMeta.infoHash]). libtorrent's own
         * `info_hash()` is the start of the v2 one for a torrent that has both, which no magnet
         * link has: the same torrent then counted as another.
         */
        fun hashOf(info: TorrentInfo): String {
            val hashes = info.infoHashes().swig()
            return if (hashes.has_v1()) hashes.v1.to_hex() else hashes.v2.to_hex()
        }
    }
}

/** A torrent's file list as kept in `<id>.files.json`. */
@Serializable
private data class StoredFiles(
    val name: String,
    val infoHash: String,
    val pieceSize: Long,
    val pieceCount: Int,
    val trackers: Int,
    val magnet: String,
    val files: List<StoredFile>,
    val root: String? = null,
    val rootIsFolder: Boolean? = null,
    val sessionHash: String? = null,
) {
    @Serializable
    data class StoredFile(val index: Int, val path: String, val size: Long)

    fun toMeta() = TorrentMeta(
        name = name,
        infoHash = infoHash,
        files = files.map { TorrentFile(it.index, it.path, it.size) },
        pieceSize = pieceSize,
        pieceCount = pieceCount,
        trackers = trackers,
        magnet = magnet,
        bytes = ByteArray(0),
        root = root ?: name,
        rootIsFolder = rootIsFolder ?: (files.size > 1),
        sessionHash = sessionHash ?: infoHash,
    )

    companion object {
        fun of(meta: TorrentMeta) = StoredFiles(
            meta.name, meta.infoHash, meta.pieceSize, meta.pieceCount, meta.trackers, meta.magnet,
            meta.files.map { StoredFile(it.index, it.path, it.sizeBytes) },
            meta.root,
            meta.rootIsFolder,
            meta.sessionHash,
        )
    }
}

/**
 * What libtorrent is told for a proxy and the VPN state, as plain values (so a JVM test can check
 * them without libtorrent's native code). [proxyPeers] is "Use proxy for peer connections"
 * (`proxy_peer_connections`, on by default): peers and web seeds go through the proxy only when set.
 * With them through it, nothing may go around it (no µTP, port mapping or local discovery, and no
 * DHT over HTTP, which carries no UDP). A sealed session (VPN only, no VPN) turns every way of finding peers off.
 */
internal data class TorrentProxyPolicy(
    val useProxy: Boolean,
    val proxyPeers: Boolean,
    val proxyTrackers: Boolean,
    val enableUtp: Boolean,
    val enableUpnp: Boolean,
    val enableNatPmp: Boolean,
    val enableLsd: Boolean,
    val enableDht: Boolean,
    val peerSources: TorrentSession.PeerSources,
    /** libtorrent would send even the loopback web seed through the proxy, which can't reach it. */
    val blocksLocalLinks: Boolean,
)

internal fun torrentProxyPolicy(proxy: ProxySettings, vpnAddresses: List<String>, sealed: Boolean): TorrentProxyPolicy {
    val active = proxy.takeIf { it.appliesToTorrents() }
    val proxyPeers = active != null && active.forTorrentPeers
    val udp = !proxyPeers || active.type == ProxyType.SOCKS5
    val localDiscovery = !proxyPeers && vpnAddresses.isEmpty() && !sealed
    val dht = udp && !sealed
    return TorrentProxyPolicy(
        useProxy = active != null,
        proxyPeers = proxyPeers,
        proxyTrackers = active != null,
        enableUtp = !proxyPeers,
        enableUpnp = localDiscovery,
        enableNatPmp = localDiscovery,
        enableLsd = localDiscovery,
        enableDht = dht,
        peerSources = TorrentSession.PeerSources(dht = dht, pex = !sealed, lsd = localDiscovery),
        blocksLocalLinks = proxyPeers,
    )
}
