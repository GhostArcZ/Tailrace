package com.tailrace.app.ui.browser

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tailrace.app.R
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What the screen shows of [tab]'s page, as its WebView reports it. Another tab has its own, so nothing
 * a page's client still says after a switch lands on the page shown since. Without a page it is the
 * start screen's: null, or a new tab nothing was loaded in yet.
 */
@Stable
internal class PageState(val tab: BrowserTab?) {
    /** Null on the start screen. A page's new window has no address until it starts loading: it is a page all the same. */
    var url by mutableStateOf(tab?.takeIf { !it.isBlank }?.let { it.url.orEmpty() })
    var loading by mutableStateOf(false)

    /** 0..1 while [loading]. Read where it is drawn only: it changes dozens of times as a page loads. */
    var progress by mutableFloatStateOf(0f)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)

    /** Find in page: the match shown (from 1) and how many there are; null before the first search. */
    var findMatch by mutableStateOf<Pair<Int, Int>?>(null)

    /** Pulling the page down to reload: 0 (not pulling) to 1 (let go now to reload), a little more when stretched. */
    var pull by mutableFloatStateOf(0f)
    var pullRefreshing by mutableStateOf(false)

    /** Why the page couldn't be loaded; null when it was, or still loads. */
    var failure by mutableStateOf<PageFailure?>(null)

    /** The page being shown, for the WebView's network threads (which can't ask the view). */
    @Volatile var current: String? = tab?.url

    /** What is being loaded: until its server answers, the view still gives the page before it. */
    @Volatile var next: String? = null

    /** Takes over from [view] where its page is. */
    fun settle(view: WebView) {
        url = view.url ?: url
        canGoBack = view.canGoBack()
        canGoForward = view.canGoForward()
        tab?.pageNavigated(view.url, view.title)
        current = view.url
    }

    /** Whether [host] is the site of the page [shown], or of the one being loaded: only those may ask the user something. */
    fun asks(host: String, shown: String?): Boolean {
        val site = shown?.toHttpUrlOrNull()?.host
        // Nothing shown yet: the tab's first page, which is the tab's address until it says otherwise.
        val coming = (next ?: tab?.url.takeIf { site == null })?.toHttpUrlOrNull()?.host
        return host.equals(site, ignoreCase = true) || host.equals(coming, ignoreCase = true)
    }

    /** Whether what is sent to [host], which asks for a sign-in, goes there unreadable to others on the way. */
    fun isSecure(host: String, shown: String?): Boolean {
        val asking = listOfNotNull(next, shown).mapNotNull { it.toHttpUrlOrNull() }.firstOrNull { it.host.equals(host, ignoreCase = true) }
        return asking?.isHttps == true
    }
}

/** Why a page couldn't be opened, as far as that helps. */
enum class PageFailure(@param:StringRes val body: Int) {
    NOT_FOUND(R.string.browser_failed_not_found),
    NO_ANSWER(R.string.browser_failed_no_answer),
    OTHER(R.string.browser_failed_other),
    ;

    companion object {
        /** For a [WebViewClient] error code; null for what isn't a failure to tell: a refused certificate was the user's choice. */
        fun of(code: Int): PageFailure? = when (code) {
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> null
            WebViewClient.ERROR_HOST_LOOKUP -> NOT_FOUND
            WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_TIMEOUT, WebViewClient.ERROR_IO -> NO_ANSWER
            else -> OTHER
        }
    }
}
