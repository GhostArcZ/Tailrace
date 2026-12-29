package com.tailrace.app.ui.browser

import android.graphics.Bitmap
import android.webkit.HttpAuthHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * What every WebView of a [tab] runs with, on screen or not: its requests go through [requests] (the
 * proxy, the ad blocker, the tab's videos), and the proxy gets its sign-in. Each kind of view has its
 * own on top: [ShownPageClient] and [NewWindowClient] on screen, the view model's for a held one.
 */
internal abstract class TabClient(protected val tab: BrowserTab, protected val requests: PageRequests) : WebViewClient() {
    /** The page whose parts are asked for. Any thread. */
    protected open val requestsPage: String? get() = tab.url

    /** A site, not the proxy, wants a name and password. Refused, unless there is somebody to ask. */
    protected open fun signIn(view: WebView, handler: HttpAuthHandler, host: String, realm: String?) = handler.cancel()

    final override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String?) {
        if (!requests.signInToProxy(view, handler, host, realm)) signIn(view, handler, host, realm)
    }

    /** On a network thread. */
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        requests.answer(request, tab, requestsPage)

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        requests.forgetProxySignIn(view)
    }

    /** Whether a tab can show what [request] is for: only web pages load in one. */
    protected fun isWebPage(request: WebResourceRequest): Boolean = request.url.scheme?.lowercase().let { it == "http" || it == "https" } ||
        // In a frame a file the page made is shown.
        (!request.isForMainFrame && request.url.toString().let { PageFiles.isPageLink(it) || it.startsWith("about:", ignoreCase = true) })
}
