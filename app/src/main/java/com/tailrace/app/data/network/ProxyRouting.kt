package com.tailrace.app.data.network

import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Credentials
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.ProtocolException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where the app's HTTP requests go: straight out, or through the proxy in Settings → Network. A
 * client set up with [route] asks for the way out with every new connection, and a changed setting
 * also ends the connections made the old way ([closeOutdated]): OkHttp would keep using them, a
 * busy one for as long as it stays busy.
 *
 * A proxy that can't be reached fails the request: nothing falls back to a direct connection,
 * which is what someone who set a proxy expects.
 */
/** State of the WebView proxy override, updated once WebView confirms the override is active. */
data class BrowserProxyState(
    val proxied: Boolean,
    val revision: Long = 0L,
    val ready: Boolean = false,
)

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

    /** Records that WebView's proxy override for the Browser is now active (or cleared). */
    fun markBrowserProxyApplied(proxied: Boolean) {
        val next = _browserProxyApplied.value.revision + 1
        _browserProxyApplied.value = BrowserProxyState(proxied = proxied, revision = next, ready = true)
    }

    /** Keeps the saved sign-in only: not that of an older setting, or of one that was being tested. */
    fun forgetDrafts() {
        val settings = current
        socksLogins.keys.removeAll { it != key(settings) || !settings.auth }
        if (settings.type == ProxyType.SOCKS5 && settings.auth) remember(settings)
    }

    /**
     * Whether the Browser goes through a proxy, without blocking the caller (safe on the main
     * thread). Returns true conservatively while the saved setting is still loading; once [ProxySync]
     * finishes applying the setting, [browserProxyApplied] reconciles open views.
     */
    fun browserProxied(): Boolean = if (loading != null) true else current.appliesToBrowser()

    private fun saved(): ProxySettings {
        loading?.await(SETTINGS_WAIT_MS, TimeUnit.MILLISECONDS)
        return current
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
    val selector: ProxySelector = selecting { it.appliesToDownloads() }
    private val browser: ProxySelector = selecting { it.appliesToBrowser() }

    private fun selecting(applies: (ProxySettings) -> Boolean): ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> = listOf(proxyFor(saved().takeIf(applies)))

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    }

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
        .proxySelector(if (asBrowser) browser else selector)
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
        // OkHttp connects directly, without asking, to an address java.net.URI can't read.
        if (uri.host == null) return false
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

    companion object {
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
