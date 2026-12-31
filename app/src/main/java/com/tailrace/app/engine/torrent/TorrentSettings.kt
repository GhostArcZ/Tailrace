package com.tailrace.app.engine.torrent

import android.system.Os
import android.system.OsConstants
import com.tailrace.app.BuildConfig
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import com.tailrace.app.domain.model.VpnState
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack

/** Whether peers are found through the DHT, peer exchange and local discovery, as the session is set now. */
data class PeerSources(val dht: Boolean, val pex: Boolean, val lsd: Boolean)

/** libtorrent's settings for the app's ([s]) and the VPN as it is ([v]), and where they let it look for peers. */
internal fun sessionPack(s: AppSettings, v: VpnState): Pair<SettingsPack, PeerSources> {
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
    pack.setInteger(settings_pack.int_types.file_pool_size.swigValue(), filePool(openFilesAllowed()))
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
        pack.listenInterfaces("127.0.0.1:${TorrentSession.PORT}")
        pack.setString(settings_pack.string_types.outgoing_interfaces.swigValue(), "127.0.0.1")
    } else if (vpnAddresses.isNotEmpty()) {
        pack.listenInterfaces(vpnAddresses.joinToString(",") { a -> if (a.contains(':')) "[$a]:${TorrentSession.PORT}" else "$a:${TorrentSession.PORT}" })
        pack.setString(settings_pack.string_types.outgoing_interfaces.swigValue(), vpnAddresses.joinToString(","))
    } else {
        pack.listenInterfaces("0.0.0.0:${TorrentSession.PORT},[::]:${TorrentSession.PORT}")
        pack.setString(settings_pack.string_types.outgoing_interfaces.swigValue(), "")
    }

    val route = torrentProxyPolicy(s.proxy, vpnAddresses, sealed)
    val proxy = s.proxy.takeIf { route.useProxy }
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
        pack.setBoolean(settings_pack.bool_types.proxy_tracker_connections.swigValue(), false)
        // The settings are applied over the last ones: nothing of a proxy turned off stays.
        pack.setString(settings_pack.string_types.proxy_hostname.swigValue(), "")
        pack.setInteger(settings_pack.int_types.proxy_port.swigValue(), 0)
        pack.setString(settings_pack.string_types.proxy_username.swigValue(), "")
        pack.setString(settings_pack.string_types.proxy_password.swigValue(), "")
    }
    // With peers through the proxy nothing may go around it: no peers coming in directly, no µTP, no
    // port mapping on the router, no local discovery, and over HTTP (which carries no UDP) no DHT either.
    pack.setBoolean(settings_pack.bool_types.enable_outgoing_tcp.swigValue(), route.enableOutgoingTcp)
    pack.setBoolean(settings_pack.bool_types.enable_incoming_tcp.swigValue(), route.enableIncomingTcp)
    // Nor is this phone's own address told to a tracker or a peer on the other side.
    pack.setBoolean(settings_pack.bool_types.anonymous_mode.swigValue(), route.anonymous)
    pack.setBoolean(settings_pack.bool_types.enable_outgoing_utp.swigValue(), route.enableUtp)
    pack.setBoolean(settings_pack.bool_types.enable_incoming_utp.swigValue(), route.enableUtp)
    pack.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), route.enableUpnp)
    pack.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), route.enableNatPmp)
    pack.setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), route.enableLsd)
    pack.setBoolean(settings_pack.bool_types.enable_dht.swigValue(), route.enableDht)
    return pack to route.peerSources
}

/**
 * What libtorrent is told for a proxy and the VPN state, as plain values (so a JVM test can check
 * them without libtorrent's native code). [proxyPeers] is "Use proxy for peer connections"
 * (`proxy_peer_connections`, on by default): peers and web seeds go through the proxy only when set.
 * With them through it, nothing may go around it (no peers coming in, µTP, port mapping or local
 * discovery, and no DHT over HTTP, which carries no UDP). A sealed session (VPN only, no VPN) turns
 * every way of finding peers off, and every kind of connection.
 */
internal data class TorrentProxyPolicy(
    val useProxy: Boolean,
    val proxyPeers: Boolean,
    val proxyTrackers: Boolean,
    val enableOutgoingTcp: Boolean,
    val enableIncomingTcp: Boolean,
    val anonymous: Boolean,
    val enableUtp: Boolean,
    val enableUpnp: Boolean,
    val enableNatPmp: Boolean,
    val enableLsd: Boolean,
    val enableDht: Boolean,
    val peerSources: PeerSources,
    /** libtorrent would send even the loopback web seed through the proxy, which can't reach it. */
    val blocksLocalLinks: Boolean,
)

internal fun torrentProxyPolicy(proxy: ProxySettings, vpnAddresses: List<String>, sealed: Boolean): TorrentProxyPolicy {
    // Sealed, not even the proxy is connected to: one on this phone could still be reached.
    val active = proxy.takeIf { it.appliesToTorrents() && !sealed }
    val proxyPeers = active != null && active.forTorrentPeers
    val udp = !proxyPeers || active.type == ProxyType.SOCKS5
    val localDiscovery = !proxyPeers && vpnAddresses.isEmpty() && !sealed
    val dht = udp && !sealed
    return TorrentProxyPolicy(
        useProxy = active != null,
        proxyPeers = proxyPeers,
        proxyTrackers = active != null,
        enableOutgoingTcp = !sealed,
        enableIncomingTcp = !sealed && !proxyPeers,
        anonymous = proxyPeers,
        enableUtp = !proxyPeers && !sealed,
        enableUpnp = localDiscovery,
        enableNatPmp = localDiscovery,
        enableLsd = localDiscovery,
        enableDht = dht,
        peerSources = PeerSources(dht = dht, pex = !sealed, lsd = localDiscovery),
        blocksLocalLinks = proxyPeers,
    )
}

private const val CONNECTIONS = 200
private const val MAX_METADATA_BYTES = 30 * 1024 * 1024
/** Open files kept, across all torrents: enough that none is closed and opened again. */
private const val FILE_POOL = 1_000
private const val FEWEST_FILES = 40

/** How many files libtorrent may keep open, of the [allowed] ones: the rest is for connections, the database and Android's own. */
internal fun filePool(allowed: Long): Int = (allowed / 3).coerceIn(FEWEST_FILES.toLong(), FILE_POOL.toLong()).toInt()

/** The files and connections Android lets the app have open at once: about a thousand on older phones, 32 thousand on newer ones. */
private fun openFilesAllowed(): Long = runCatching { Os.sysconf(OsConstants._SC_OPEN_MAX) }.getOrDefault(0L).takeIf { it > 0 } ?: 1_024L

/** libtorrent waits this long (it waits 30 s) before asking a web seed again after an error: a file the local seed has no link for is answered 404. */
private const val WEB_SEED_RETRY_S = 3
/** Bytes of one request to a web seed: neighbouring pieces in one range, but not so many that a slower seed holds pieces others finish (and sends the rest twice). */
private const val WEB_SEED_REQUEST_BYTES = 1 shl 19
/** Connections to web seeds at once, for one torrent (libtorrent's is 3). */
private const val WEB_SEED_CONNECTIONS = 16
/** error | storage | status: what the session reports on. */
private const val ALERT_MASK = 1 or 8 or 64
