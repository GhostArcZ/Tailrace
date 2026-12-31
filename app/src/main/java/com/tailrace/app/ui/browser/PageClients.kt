package com.tailrace.app.ui.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.annotation.StringRes
import com.tailrace.app.R
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The client of the tab on screen: tells [page] what the WebView does, and asks the user through [prompts]. */
internal class ShownPageClient(
    tab: BrowserTab,
    private val page: PageState,
    private val viewModel: BrowserViewModel,
    private val links: PageLinks,
    private val prompts: PagePrompts,
    private val onStarted: () -> Unit,
    /** The page's renderer is gone; whether the page is loaded again (its tab was closed otherwise). */
    private val onGone: (reload: Boolean) -> Unit,
) : TabClient(tab, viewModel.requests) {
    override val requestsPage: String? get() = page.current ?: tab.url

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        // Redirects come through here only.
        if (request.isForMainFrame) page.next = request.url.toString()
        return links.leaveForApp(tab, view, request)
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (request.isForMainFrame) page.next = request.url.toString()
        return super.shouldInterceptRequest(view, request)
    }

    /** Only the page itself may ask: an embedded picture's sign-in window looks like the page's. */
    override fun signIn(view: WebView, handler: HttpAuthHandler, host: String, realm: String?) {
        if (!page.asks(host, view.url)) return handler.cancel()
        prompts.ask(PagePrompts.SignIn(tab.id, host, realm, page.isSecure(host, view.url), handler::proceed, handler::cancel))
    }

    /** A wrong certificate of a part of the page is refused silently; the page's own is the user's to judge. */
    @SuppressLint("WebViewClientOnReceivedSslError") // goes on only when the user says so
    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        val host = error.url?.toHttpUrlOrNull()?.host
        if (host == null || !page.asks(host, view.url)) return handler.cancel()
        prompts.ask(
            PagePrompts.Certificate(
                tab.id, tab.private, host, reasonOf(error.primaryError),
                proceed = {
                    viewModel.acceptCertificate(host, tab.private)
                    handler.proceed()
                },
                cancel = handler::cancel,
            ),
        )
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        page.findMatch = null
        page.failure = null
        tab.newPage(url)
        links.forgetFiles(tab)
        prompts.pageStarted(tab.id, url?.toHttpUrlOrNull()?.host)
        page.loading = true
        page.progress = 0f
        onStarted()
        page.settle(view)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        page.loading = false
        page.next = null
        tab.pageLoaded()
        page.settle(view)
        // What couldn't be opened wasn't visited.
        if (page.failure == null) view.url?.let { viewModel.visited(tab, it, view.title) }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (!request.isForMainFrame) return
        page.next = null
        page.failure = PageFailure.of(error.errorCode)
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        // While it loads, a page only settles on its own address.
        tab.addressIs(url, loaded = page.loading)
        page.settle(view)
    }

    /**
     * The page's renderer crashed or the system ended it for memory. Unhandled, the WebView takes the
     * whole app down with it, downloads included. The dead view is dropped and a new one loads the page
     * again; the second time in a short while the tab is closed instead.
     */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        // A view its tab already let go of: nothing to tell.
        val shown = tab.view === view
        val reload = viewModel.renderGone(view)
        if (shown) {
            page.loading = false
            page.pullRefreshing = false
            onGone(reload)
        }
        return true
    }

    companion object {
        @StringRes
        fun reasonOf(error: Int): Int = when (error) {
            SslError.SSL_EXPIRED -> R.string.ssl_expired
            SslError.SSL_IDMISMATCH -> R.string.ssl_other_site
            SslError.SSL_UNTRUSTED -> R.string.ssl_untrusted
            SslError.SSL_NOTYETVALID -> R.string.ssl_not_yet_valid
            SslError.SSL_DATE_INVALID -> R.string.ssl_invalid_date
            else -> R.string.ssl_invalid
        }
    }
}

/**
 * The client of a window a page has just opened, until the screen shows it. Its link may be a file or
 * another app's (a download button, a mailto: link) and can get there before that, so it is ready at once.
 */
internal class NewWindowClient(window: BrowserTab, private val opener: BrowserTab, private val viewModel: BrowserViewModel, private val links: PageLinks) :
    TabClient(window, viewModel.requests) {
    override val requestsPage: String? get() = tab.url ?: opener.url

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = links.leaveForApp(tab, view, request)

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        viewModel.renderGone(view)
        return true
    }
}
