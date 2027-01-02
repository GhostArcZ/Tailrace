package com.tailrace.app.data.network

import android.annotation.SuppressLint
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.tailrace.app.data.adblock.AdBlocker
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies Settings → Network → Proxy wherever the app connects: the app's OkHttp clients (downloads,
 * streams, link checks, the ad blocker) through [ProxyRouting], and the Browser tab's WebView
 * through [ProxyController] (by way of [BrowserRelay] whenever the Browser's proxy requires
 * authentication, HTTP or SOCKS5). Torrents read the setting themselves (TorrentSession).
 */
@Singleton
class ProxySync @Inject constructor(
    private val settings: SettingsRepository,
    private val routing: ProxyRouting,
    private val client: OkHttpClient,
    private val adBlocker: AdBlocker,
    private val relay: BrowserRelay,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    /** Whether the WebView is under an override now, so turning the proxy off clears it once. */
    private var browserOverridden = false

    /** Counts the changes given to the WebView: what it says of one that another has followed doesn't count. Main thread. */
    private var change = 0

    /** After [ProxyRouting.expectSettings]: until the setting is read here, what wants to connect waits. */
    fun start() {
        routing.install()
        scope.launch {
            // What couldn't be moved is still read from where it is, and moved the next time.
            try {
                settings.migrateProxySettings()
            } catch (e: IOException) {
                Log.w(TAG, "The proxy settings of an older version couldn't be moved", e)
            }
            var browserInitialized = false
            var lastBrowserKey: BrowserProxyKey? = null
            settings.settings.map { it.proxy }.distinctUntilChanged().collect { proxy ->
                routing.update(proxy)
                // Connections that went out the old way end now; the next request makes a new one.
                routing.closeOutdated()
                client.connectionPool.evictAll()
                adBlocker.evictConnections()
                val nextBrowserKey = browserProxyKey(proxy)
                if (!browserInitialized || nextBrowserKey != lastBrowserKey) {
                    browserInitialized = true
                    lastBrowserKey = nextBrowserKey
                    // Any authenticated Browser proxy (HTTP or SOCKS5) goes through the local relay so
                    // upstream credentials never touch onReceivedHttpAuthRequest and ServiceWorkers work.
                    val relayed = proxy.appliesToBrowser() && proxy.auth
                    val relayAt = if (relayed) {
                        runCatching { relay.open(proxy) }.onFailure { Log.w(TAG, "No relay for the Browser", it) }.getOrDefault(NOWHERE)
                    } else {
                        null
                    }
                    withContext(Dispatchers.Main) { applyToBrowser(proxy, relayAt) }
                    if (!relayed) relay.close()
                }
            }
        }
    }

    @SuppressLint("RequiresFeature") // PROXY_OVERRIDE is checked immediately before ProxyController.getInstance()
    private fun applyToBrowser(proxy: ProxySettings, relayAt: String?) {
        val proxied = proxy.appliesToBrowser()
        // Asking the WebView anything loads it (a good part of the app's start): not when there is nothing to tell it.
        if (!proxied && !browserOverridden) {
            routing.markBrowserProxyApplied(proxied = false)
            return
        }
        // Without the second one WebRTC can't be kept from going around the proxy (see WebRtcBlock).
        val able = WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        val controller = if (able) runCatching { ProxyController.getInstance() }.getOrNull() else null
        if (controller == null) {
            routing.markBrowserProxyApplied(proxied, unsupported = proxied)
            return
        }
        val rule = browserRule(proxy, relayAt)
        val mine = ++change
        fun applied(proxied: Boolean) {
            if (mine == change) routing.markBrowserProxyApplied(proxied)
        }
        routing.browserProxyChanging()
        try {
            if (rule != null) {
                val config = ProxyConfig.Builder().addProxyRule(rule).removeImplicitRules().build()
                controller.setProxyOverride(config, Direct) { applied(proxied = true) }
                browserOverridden = true
            } else if (browserOverridden) {
                controller.clearProxyOverride(Direct) { applied(proxied = false) }
                browserOverridden = false
            }
        } catch (e: Exception) {
            // An address the WebView turns down: fail closed rather than falling back to direct connections.
            Log.w(TAG, "Proxy override refused", e)
            if (rule != null) {
                val blocked = runCatching {
                    val dead = ProxyConfig.Builder().addProxyRule("http://$NOWHERE").removeImplicitRules().build()
                    controller.setProxyOverride(dead, Direct) { applied(proxied = true) }
                }.isSuccess
                if (blocked) browserOverridden = true
                if (!blocked) routing.markBrowserProxyApplied(proxied = true, unsupported = true)
            } else {
                routing.markBrowserProxyApplied(proxied = browserOverridden)
            }
        }
    }

    internal data class BrowserProxyKey(
        val type: ProxyType,
        val host: String,
        val port: Int,
        val auth: Boolean,
        val username: String,
        val password: String,
    )

    internal companion object {
        const val TAG = "ProxySync"

        /** An address on the phone nothing listens on. */
        const val NOWHERE = "127.0.0.1:1"
        val Direct = Executor { it.run() }

        /**
         * What the Browser's WebView override depends on, or null when the Browser connects directly.
         * Changes to download/torrent toggles alone keep the WebView override untouched.
         */
        fun browserProxyKey(proxy: ProxySettings): BrowserProxyKey? {
            if (!proxy.appliesToBrowser()) return null
            return BrowserProxyKey(
                type = proxy.type,
                host = proxy.host.trim().removePrefix("[").removeSuffix("]"),
                port = proxy.port,
                auth = proxy.auth,
                username = if (proxy.auth) proxy.username else "",
                password = if (proxy.auth) proxy.password else "",
            )
        }

        /**
         * The WebView's rule for [proxy], or null when the browser connects directly: the proxy is
         * off or not for the browser. [relayAt]: where the relay listens, for an authenticated proxy.
         */
        fun browserRule(proxy: ProxySettings, relayAt: String?): String? {
            if (!proxy.appliesToBrowser()) return null
            if (relayAt != null) return "http://$relayAt"
            return when (proxy.type) {
                ProxyType.OFF -> null
                ProxyType.HTTP -> "http://${proxy.address}"
                ProxyType.SOCKS5 -> "socks5://${proxy.address}"
            }
        }
    }
}
