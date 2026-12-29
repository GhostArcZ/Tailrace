package com.tailrace.app.ui.browser

import android.app.Activity
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What [tab]'s page asks of the browser around it: windows, files to send, the whole screen; and how far it has loaded. */
internal class PageChrome(
    private val activity: Activity?,
    private val tab: BrowserTab,
    private val page: PageState,
    private val viewModel: BrowserViewModel,
    private val links: PageLinks,
    private val uploads: PageUploads,
    private val wholeScreen: WholeScreen,
    /** Shows a window the page opened. */
    private val onWindow: (BrowserTab) -> Unit,
) : WebChromeClient() {
    override fun onProgressChanged(view: WebView, newProgress: Int) {
        page.loading = newProgress < 100
        page.progress = newProgress / 100f
    }

    override fun onReceivedTitle(view: WebView, title: String?) {
        if (page.failure == null) view.url?.let { viewModel.visited(tab, it, title) }
        tab.pageNavigated(view.url, title)
    }

    /**
     * A link with `target="_blank"` or `window.open` on a tap: a new tab, after this one, which the page
     * fills. It keeps this page as its opener, so a sign-in window can answer it, and Back or the window
     * closing itself comes back here. A page doesn't open windows by itself: without a tap, nothing opens.
     */
    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
        val host = activity ?: return false
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        // The user said no new windows from this site (Site settings).
        val site = view.url?.toHttpUrlOrNull()?.host
        val refused = site != null && site in viewModel.popupBlocked.value
        if (!isUserGesture && !tab.windowAllowed) {
            if (!refused) links.offerWindow(tab)
            return false
        }
        tab.windowAllowed = false
        if (refused) {
            links.refusedWindow(tab, site)
            return false
        }
        val window = viewModel.openWindow(host, tab)
        val windowView = window.view ?: return false
        windowView.webViewClient = NewWindowClient(window, tab, viewModel, links)
        windowView.setDownloadListener { url, _, disposition, mime, _ -> links.startDownload(window, windowView, url, mime, disposition) }
        transport.webView = windowView
        resultMsg.sendToTarget()
        onWindow(window)
        return true
    }

    /** A page closed its own window (`window.close()`): its tab goes, back to the page that opened it. */
    override fun onCloseWindow(window: WebView) = viewModel.closeTabOf(window)

    override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean = uploads.choose(callback, params)

    override fun onShowCustomView(view: View, callback: CustomViewCallback) = wholeScreen.show(view, callback)

    override fun onHideCustomView() = wholeScreen.gone()
}
