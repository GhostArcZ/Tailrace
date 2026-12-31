package com.tailrace.app.data.network

import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.ProtocolException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** State of the WebView proxy override, updated once WebView confirms the override is active. */
data class BrowserProxyState(
    val proxied: Boolean,
    val revision: Long = 0L,
    val ready: Boolean = false,
    /** The Browser is to use a proxy and this phone's WebView can't: nothing may be loaded. */
    val unsupported: Boolean = false,
)

/**
 * Where the app's HTTP requests go: straight out, or through the proxy in Settings → Network. A
 * client set up with [route] asks for the way out with every new connection, and a changed setting
 * also ends the connections made the old way ([closeOutdated]): OkHttp would keep using them, a
 * busy one for as long as it stays busy.
 *
 * A proxy that can't be reached fails the request: nothing falls back to a direct connection,
 * which is what someone who set a proxy expects.
 */
@Singleton
class ProxyRouting @Inject constructor() {
    @Volatile
    var current: ProxySettings = ProxySettings()
        private set

    /** Sign-ins for SOCKS proxies by "host:port", which Java's SOCKS code asks for (see [install]). */
    private val socksLogins = ConcurrentHashMap<String, PasswordAuthentication>()

    /** Draft SOCKS5 sign-in scoped to the thread running a proxy test (null value = explicitly unauthenticated). */
    private val testSocksLogin = ThreadLocal<Pair<String, PasswordAuthentication?>?>()

    /** Bumped whenever proxy endpoint or credentials change so proxied connections with old auth are invalidated. */
    private val authRevision = AtomicLong(0L)

    private val _browserProxyApplied = MutableStateFlow(BrowserProxyState(proxied = false))

    /** Updated by [ProxySync] once WebView's proxy override has taken effect (or been cleared). */
    val browserProxyApplied: StateFlow<BrowserProxyState> = _browserProxyApplied.asStateFlow()

    /** Open until the saved setting is first read, so nothing connects before it is known. */
    @Volatile
    private var loading: CountDownLatch? = null

    /** The saved setting is on its way ([update]): requests made before it arrives wait for it. */
    fun expectSettings() {
        loading = CountDownLatch(1)
    }

    fun update(settings: ProxySettings) {
        val prev = current
        current = settings
        if (prev.type != settings.type || prev.host != settings.host || prev.port != settings.port ||
            prev.auth != settings.auth || prev.username != settings.username || prev.password != settings.password
        ) {
            authRevision.incrementAndGet()
        }
        forgetDrafts()
        loading?.countDown()
        loading = null
    }

    /** Records that WebView's proxy override for the Browser is now active (or cleared), or that it can't have one ([unsupported]). */
    fun markBrowserProxyApplied(proxied: Boolean, unsupported: Boolean = false) {
        val next = _browserProxyApplied.value.revision + 1
        _browserProxyApplied.value = BrowserProxyState(proxied = proxied, revision = next, ready = true, unsupported = unsupported)
    }

    /** WebView is about to be given another proxy, or none: until it says it has it, nothing of the Browser's goes out (see [browserProxied]). */
    fun browserProxyChanging() {
        _browserProxyApplied.update { it.copy(ready = false) }
    }

    /** Keeps the saved sign-in only: not that of an older setting, or of one that was being tested. */
    fun forgetDrafts() {
        val settings = current
        val signsIn = settings.type == ProxyType.SOCKS5 && settings.auth
        socksLogins.keys.removeAll { !signsIn || it != key(settings) }
        if (signsIn) remember(settings)
    }

    /**
     * Whether the Browser goes through a proxy, without blocking the caller (safe on the main
     * thread). Returns true conservatively while the saved setting is still loading; once [ProxySync]
     * finishes applying the setting, [browserProxyApplied] reconciles open views.
     */
    fun browserProxied(): Boolean = if (loading != null) true else current.appliesToBrowser()

    /** The setting, waited for while it is read. One that doesn't come is not "no proxy": nothing connects. */
    private fun saved(): ProxySettings {
        val waiting = loading ?: return current
        return if (waiting.await(SETTINGS_WAIT_MS, TimeUnit.MILLISECONDS)) current else ProxySettings.Unreadable
    }

    /** Lets Java's SOCKS client sign in with [settings] (a draft being tested, or the saved one). */
    fun remember(settings: ProxySettings) {
        socksLogins[key(settings)] = PasswordAuthentication(settings.username, settings.password.toCharArray())
    }

    /** Runs [block] with [settings]'s SOCKS5 sign-in (or lack thereof) visible only on the current thread. */
    fun <T> withDraftSocksLogin(settings: ProxySettings, block: () -> T): T {
        val previous = testSocksLogin.get()
        val auth = if (settings.auth) PasswordAuthentication(settings.username, settings.password.toCharArray()) else null
        testSocksLogin.set(key(settings) to auth)
        return try {
            block()
        } finally {
            if (previous != null) testSocksLogin.set(previous) else testSocksLogin.remove()
        }
    }

    /** The way out for downloads, and the one for what the Browser needs looked up (the ad blocker). */
    private val forDownloads: () -> ProxySettings? = { saved().takeIf { it.appliesToDownloads() } }
    private val forBrowser: () -> ProxySettings? = { saved().takeIf { it.appliesToBrowser() } }
    val selector: ProxySelector = selecting(forDownloads)

    /** HTTP proxies that ask for a sign-in (407): the saved user name and password. */
    private val authenticator: Authenticator = proxyAuthenticator { current }

    /** Connections in use or kept for reuse, mapped to the [authRevision] when first acquired. */
    private val open = WeakHashMap<Connection, Long>()

    private val tracker = object : EventListener() {
        override fun connectionAcquired(call: Call, connection: Connection) {
            synchronized(open) { open.putIfAbsent(connection, authRevision.get()) }
        }
    }

    /**
     * No request leaves over a connection made another way than the setting now says (one being
     * opened while the setting changed). A [ProtocolException], which OkHttp doesn't retry by
     * itself (it would take the same way again): the download's own retry starts afresh.
     */
    private val guard = Interceptor { chain ->
        val connection = chain.connection()
        if (connection != null && connection.isOutdated()) {
            runCatching { connection.socket().close() }
            throw ProtocolException("The proxy setting changed")
        }
        chain.proceed(chain.request())
    }

    /** Sends a client's requests the way Settings says: as downloads go, or as the Browser goes. */
    fun route(builder: OkHttpClient.Builder, asBrowser: Boolean = false): OkHttpClient.Builder = builder
        .sendingThrough(settings = if (asBrowser) forBrowser else forDownloads)
        .proxyAuthenticator(authenticator)
        .apply { if (networkInterceptors().none { it === guard }) addNetworkInterceptor(guard) }
        .eventListener(tracker)

    /**
     * Ends every connection that goes another way than it would now. A download using one retries
     * at once and connects the new way.
     */
    fun closeOutdated() {
        val all = synchronized(open) { open.entries.map { it.key to it.value } }
        all.filter { (conn, rev) -> conn.isOutdated(rev) }.forEach { (conn, _) -> runCatching { conn.socket().close() } }
    }

    private fun Connection.isOutdated(acquiredRevision: Long = synchronized(open) { open[this] } ?: authRevision.get()): Boolean {
        val route = route()
        val uri = route.address.url.toUri()
        // A client with its own selector (the proxy test, a torrent's web links) is judged by that one.
        if (route.proxy !in route.address.proxySelector.select(uri)) return true
        // Changing proxy credentials keeps the same java.net.Proxy address but invalidates existing proxied connections.
        return route.proxy != Proxy.NO_PROXY && acquiredRevision != authRevision.get()
    }

    /**
     * Java's SOCKS code asks the process-wide [java.net.Authenticator] for a user name and password;
     * this one answers only for a SOCKS proxy the app knows the sign-in of.
     */
    fun install() {
        java.net.Authenticator.setDefault(
            object : java.net.Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication? {
                    // Only Java's SOCKS client: a web server asking for a login gets nothing from here.
                    if (requestingProtocol?.startsWith("SOCKS", ignoreCase = true) != true) return null
                    val lookup = "${requestingHost?.lowercase()}:$requestingPort"
                    testSocksLogin.get()?.takeIf { it.first == lookup }?.let { return it.second }
                    return socksLogins[lookup]
                }
            },
        )
    }

    /**
     * Looks a name up only for a request that may go out directly. OkHttp connects without asking the
     * [ProxySelector] to a host java.net.URI can't read ("a_b.example.com"): with a proxy set, that
     * would tell the network and the site who asks. Only the proxy's own name is looked up then, and
     * such a request fails.
     */
    private class ProxiedDns(val plain: Dns, private val settings: () -> ProxySettings?) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val proxy = settings()?.takeIf { it.active }
            if (proxy != null && !hostname.equals(bare(proxy.host), ignoreCase = true)) {
                throw UnknownHostException("The proxy can't be asked for this address")
            }
            return plain.lookup(hostname)
        }
    }

    companion object {
        /**
         * Sends the client's connections and name lookups through the proxy [settings] gives, asked each time
         * (null: directly). [names] looks up what goes out directly: the client's own way unless given.
         */
        fun OkHttpClient.Builder.sendingThrough(names: Dns? = null, settings: () -> ProxySettings?): OkHttpClient.Builder {
            return proxySelector(selecting(settings)).dns(ProxiedDns(directNames(names ?: build().dns), settings))
        }

        /** How [dns] looks names up when nothing goes through a proxy. */
        fun directNames(dns: Dns): Dns = (dns as? ProxiedDns)?.plain ?: dns

        private fun selecting(settings: () -> ProxySettings?): ProxySelector = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = listOf(proxyFor(settings()))

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        }

        private fun bare(host: String) = host.removePrefix("[").removeSuffix("]")

        /** [settings] as a [Proxy], or no proxy at all when it is off (or null). */
        fun proxyFor(settings: ProxySettings?): Proxy {
            if (settings == null || !settings.active) return Proxy.NO_PROXY
            // Unresolved: a SOCKS proxy looks the name up itself (no DNS request leaves the phone);
            // an HTTP one is reached by name as well.
            val address = InetSocketAddress.createUnresolved(settings.host.removePrefix("[").removeSuffix("]"), settings.port)
            return Proxy(if (settings.type == ProxyType.HTTP) Proxy.Type.HTTP else Proxy.Type.SOCKS, address)
        }

        /** Answers an HTTP proxy's 407 with Basic credentials, once (a second 407 means they're wrong). */
        fun proxyAuthenticator(settings: () -> ProxySettings): Authenticator = object : Authenticator {
            override fun authenticate(route: Route?, response: Response): Request? {
                val p = settings()
                if (p.type != ProxyType.HTTP || !p.auth) return null
                // Asked by a proxy that was set before: this one's password isn't for it.
                if (route != null && route.proxy != proxyFor(p)) return null
                if (response.request.header(PROXY_AUTH) != null) return null
                return response.request.newBuilder()
                    .header(PROXY_AUTH, Credentials.basic(p.username, p.password, Charsets.UTF_8))
                    .build()
            }
        }

        private fun key(settings: ProxySettings) = "${settings.host.removePrefix("[").removeSuffix("]").lowercase()}:${settings.port}"

        private const val PROXY_AUTH = "Proxy-Authorization"
        private const val SETTINGS_WAIT_MS = 3_000L
    }
}
