package com.tailrace.app.domain.model

/** How the proxy is reached: not at all, an HTTP proxy (CONNECT for HTTPS), or SOCKS version 5. */
enum class ProxyType { OFF, HTTP, SOCKS5 }

/**
 * Settings → Network → Proxy. [forDownloads] covers links and video streams, [forBrowser] the
 * Browser tab's pages, [forTorrents] the torrent trackers (and DHT through SOCKS5). [forTorrentPeers]
 * (on by default; qBittorrent's "Use proxy for peer connections") also sends the peer
 * connections and web seeds of torrents through the proxy; it only counts while [forTorrents] is on.
 */
data class ProxySettings(
    val type: ProxyType = ProxyType.OFF,
    val host: String = "",
    val port: Int = 0,
    val auth: Boolean = false,
    val username: String = "",
    val password: String = "",
    val forDownloads: Boolean = true,
    val forBrowser: Boolean = true,
    val forTorrents: Boolean = true,
    val forTorrentPeers: Boolean = true,
) {
    /** On and complete enough to use. */
    val active: Boolean get() = type != ProxyType.OFF && isValidHost(host) && port in 1..65535

    fun appliesToDownloads(): Boolean = active && forDownloads

    fun appliesToBrowser(): Boolean = active && forBrowser

    fun appliesToTorrents(): Boolean = active && forTorrents

    fun appliesToTorrentPeers(): Boolean = appliesToTorrents() && forTorrentPeers

    /** Whether this stands in for a saved setting that couldn't be read (see [Unreadable]). */
    val unreadable: Boolean get() = this == Unreadable

    /** Without what signs in to the proxy: this may end up in a log. */
    override fun toString(): String = "ProxySettings($type, on=$active)"

    /** "socks5 · 10.0.0.2:1080" for the settings row. */
    val address: String get() = if (host.contains(':') && !host.startsWith('[')) "[$host]:$port" else "$host:$port"

    companion object {
        const val DEFAULT_HTTP_PORT = 8080
        const val DEFAULT_SOCKS_PORT = 1080

        /**
         * Used while the saved setting can't be read: a proxy nothing listens at, for everything. What
         * is not known to be allowed out directly stays in, until it is read or set again.
         */
        val Unreadable = ProxySettings(type = ProxyType.HTTP, host = "127.0.0.1", port = 1)

        /** A host name or an IPv4/IPv6 address, without a scheme, a path or spaces. */
        fun isValidHost(host: String): Boolean {
            val h = host.trim().removePrefix("[").removeSuffix("]")
            if (h.isEmpty() || h.length > 253) return false
            if (h.any { it.isWhitespace() || it == '/' || it == '@' || it == '?' || it == '#' }) return false
            if (h.contains(':')) return h.all { it.isLetterOrDigit() || it == ':' || it == '.' || it == '%' }
            return h.split('.').all { label -> label.isNotEmpty() && label.length <= 63 && label.all { it.isLetterOrDigit() || it == '-' } && !label.startsWith('-') && !label.endsWith('-') }
        }
    }
}

/**
 * A VPN as the app sees it: connected or not, the name of its network interface ("tun0"), and its
 * addresses there, which torrents bind to so nothing can leave by another way.
 */
data class VpnState(val connected: Boolean, val interfaceName: String? = null, val addresses: List<String> = emptyList()) {
    companion object {
        val None = VpnState(connected = false)
    }
}

/** What "Test" found: the proxy answered (and passed a request on) in [millis], or why not. */
sealed interface ProxyCheck {
    data class Works(val millis: Long) : ProxyCheck

    /** [reason]: what went wrong, as the network says it; [wrongLogin]: the proxy refused the user name or password. */
    data class Failed(val reason: String, val wrongLogin: Boolean = false) : ProxyCheck
}
