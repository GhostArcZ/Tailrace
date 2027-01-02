package com.tailrace.app.ui.browser

import android.webkit.HttpAuthHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.tailrace.app.R
import com.tailrace.app.data.adblock.AdBlocker
import com.tailrace.app.data.network.BrowserRelay
import com.tailrace.app.data.network.ProxyRouting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * What becomes of the requests the Browser's pages make: none goes out while the proxy can't be used,
 * the ad blocker's hosts get nothing, and the rest is told to the page's tab, which finds its videos
 * among them. Any thread, except where said.
 */
internal class PageRequests(
    private val routing: ProxyRouting,
    private val relay: BrowserRelay,
    private val adBlocker: AdBlocker,
    private val scope: CoroutineScope,
    /** The sites where ad blocking is paused. */
    private val adsAllowed: () -> Set<String>,
    /** So many more were blocked, for Statistics. */
    private val countBlocked: suspend (Long) -> Unit,
    private val text: (Int) -> String,
) {
    /**
     * What [request] gets instead of an answer from its server, or null to let it go out. [tab]: whose
     * page made it; [page]: that page's address (unused for a new page's own request).
     */
    fun answer(request: WebResourceRequest, tab: BrowserTab?, page: String?): WebResourceResponse? {
        refused(request)?.let { return it }
        // A new page's own request comes first, before the WebView says the page started.
        if (request.isForMainFrame) tab?.detector?.mainFrameRequested()
        // Taken apart once: every request of the page comes by here.
        val url = request.url.toString().toHttpUrlOrNull() ?: return null
        // Ads and trackers first: nothing of theirs is loaded, or offered as a video.
        if (blocksAd(url, page = if (request.isForMainFrame) null else page)) {
            tab?.adBlocked()
            if (!request.isForMainFrame) return AdBlockPage.blockedPart()
            return AdBlockPage.blockedPage(text(R.string.adblock_page_title), text(R.string.adblock_page_body).format(request.url.host.orEmpty()))
        }
        // A video file asked for is one to offer.
        if (tab != null && request.method == "GET") {
            tab.requested(url, request.requestHeaders["Referer"] ?: page, mediaLoad = VideoSources.isMediaLoad(request.requestHeaders))
        }
        return null
    }

    /**
     * What [request] gets when the Browser is to use a proxy and this phone's WebView can't: a page that
     * says so, and nothing is sent. While the WebView is only being given the proxy (as the app starts, or
     * the setting changes), the request waits for it: it would go out past the proxy.
     */
    private fun refused(request: WebResourceRequest): WebResourceResponse? {
        val applied = routing.browserProxyApplied
        var state = applied.value
        if (!state.ready && routing.browserProxied()) {
            state = runBlocking { withTimeoutOrNull(PROXY_WAIT_MS) { applied.first { it.ready } } } ?: state
            if (!state.ready) return refusal(request, R.string.browser_failed_title, R.string.browser_failed_no_answer)
        }
        if (!state.unsupported) return null
        return refusal(request, R.string.browser_proxy_unsupported_title, R.string.browser_proxy_unsupported_body)
    }

    private fun refusal(request: WebResourceRequest, title: Int, body: Int): WebResourceResponse =
        if (request.isForMainFrame) AdBlockPage.blockedPage(text(title), text(body).format(request.url.host.orEmpty())) else AdBlockPage.blockedPart()

    // ---- Ads ----

    private val blockedNow = AtomicLong(0L)
    private val countPlanned = AtomicBoolean(false)

    /** Whether [url] is an ad's, for the page at [page] (null: it is the page itself), unless its site may show them. */
    private fun blocksAd(url: HttpUrl, page: String?): Boolean {
        val allowed = adsAllowed()
        if (allowed.isNotEmpty() && (if (page == null) url else page.toHttpUrlOrNull())?.host in allowed) return false
        if (!adBlocker.blocks(url)) return false
        blockedNow.incrementAndGet()
        // A page blocks dozens at once: written down together.
        if (countPlanned.compareAndSet(false, true)) {
            scope.launch {
                delay(COUNT_AFTER_MS)
                countPlanned.set(false)
                val more = blockedNow.getAndSet(0L)
                if (more > 0L) runCatching { countBlocked(more) }
            }
        }
        return true
    }

    // ---- The proxy's sign-in ----

    /** The proxies each view has signed in to since its page began to load, so a wrong password isn't sent for ever. */
    private val signedIn = WeakHashMap<WebView, MutableSet<String>>()

    /** [view] loads another page, or waits: the proxy may ask it again. */
    fun forgetProxySignIn(view: WebView) {
        synchronized(signedIn) { signedIn.remove(view) }
    }

    /**
     * Answers [host]'s wish for a sign-in when it is the Browser's own relay (every proxy that needs
     * one goes through [BrowserRelay], so its password never comes by here). False for a site's.
     */
    fun signInToProxy(view: WebView, handler: HttpAuthHandler, host: String, realm: String?): Boolean {
        val login = relay.loginFor(host, realm) ?: return false
        val first = synchronized(signedIn) { signedIn.getOrPut(view) { HashSet() }.add("${host.lowercase()}|${realm.orEmpty()}") }
        if (first || handler.useHttpAuthUsernamePassword()) handler.proceed(login.first, login.second) else handler.cancel()
        return true
    }

    private companion object {
        const val COUNT_AFTER_MS = 2_000L
        const val PROXY_WAIT_MS = 10_000L
    }
}
