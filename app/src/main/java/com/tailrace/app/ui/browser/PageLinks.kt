package com.tailrace.app.ui.browser

import android.content.Context
import android.content.res.Resources
import android.os.SystemClock
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tailrace.app.R
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.engine.torrent.TorrentFileFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A file [tab]'s page at [page] made and wants saved. */
internal class OfferedFile(val file: PageFile, val tab: BrowserTab, val page: String?)

/**
 * What becomes of the links that are no web page to show: files, torrents and magnet links, files the
 * page made, other apps' links, and the windows a page wants to open.
 */
@Stable
internal class PageLinks(
    private val viewModel: BrowserViewModel,
    private val context: Context,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
    private val resources: () -> Resources,
    private val onDownload: (String, BrowserSession) -> Unit,
    private val onTorrent: (String) -> Unit,
    /** What the screen shows of the tab on it. */
    private val page: () -> PageState,
    /** Goes on once the page on screen is pictured, as another tab takes its place. */
    private val leaveTab: (then: () -> Unit) -> Unit,
) {
    /** Files pages made and want saved: the user is asked for one after the other. */
    var files by mutableStateOf(emptyList<OfferedFile>())
        private set

    /** Doesn't ask for those of [files] any more that [which] picks. */
    fun forgetFiles(which: (OfferedFile) -> Boolean) {
        val (gone, left) = files.partition(which)
        if (gone.isEmpty()) return
        files = left
        gone.forEach { it.file.release() }
    }

    fun forgetFiles(from: BrowserTab) = forgetFiles { it.tab === from }

    /** The user saves [offered], which is asked for no more. */
    fun saving(offered: OfferedFile) {
        files = files - offered
    }

    /** The user doesn't want [offered]; a second no, and none of its page's others either. */
    fun declined(offered: OfferedFile) {
        offered.tab.files.declined(SystemClock.elapsedRealtime())
        forgetFiles { it === offered || (offered.tab.files.refused && it.tab === offered.tab) }
    }

    fun say(text: Int) {
        scope.launch { messages.showSnackbar(resources().getString(text)) }
    }

    /** A page's new window that never showed a page: it went straight to a file or to another app. Nothing is left to show in it. */
    private fun isEmptyWindow(from: BrowserTab, view: WebView) = from.openerId != null && view.copyBackForwardList().size == 0

    /** Closes [from], later: not from inside its own WebView's call. */
    private fun closeSoon(from: BrowserTab) {
        scope.launch { viewModel.closeTab(from) }
    }

    /**
     * What was to load in [from] was a file, or was stopped: the address box goes back to the page still
     * shown. A tab with no page yet closes, back to the start screen.
     */
    fun backToPage(from: BrowserTab, view: WebView) {
        val still = view.url?.takeIf { view.copyBackForwardList().size > 0 }
        val shown = page().takeIf { it.tab === from }
        shown?.next = null
        if (from.url == still) return
        from.stayedOn(still, view.title)
        shown?.current = still
        if (still == null) {
            closeSoon(from)
        } else {
            shown?.url = still
            shown?.loading = false
        }
    }

    /**
     * A file the page asked for that it can't show: to the New download sheet, whose probe finds the
     * name and size. The page it came from is the referrer; for a new window opened only for the
     * file (a download button with `target="_blank"`), that is the page that opened the window.
     */
    fun startDownload(from: BrowserTab, view: WebView, url: String, mimeType: String? = null, contentDisposition: String? = null) {
        val emptyWindow = isEmptyWindow(from, view)
        val opener = from.openerId?.let(viewModel::tab).takeIf { emptyWindow }
        when {
            Links.normalize(url) != null -> {
                // What a form was answered with has to be asked for with the form.
                val link = from.formLink(url) ?: opener?.formLink(url) ?: url
                // The opener's page, but as the tab the link was opened in: that can be a private one.
                val session = opener?.session(opener.url)?.copy(privateSession = from.privateSession) ?: from.session(view.url)
                if (TorrentFileFetcher.isTorrentLink(url, mimeType, contentDisposition)) openTorrentFile(link, session) else onDownload(link, session)
            }
            // These exist only inside the page, which is asked for the file.
            PageFiles.isPageLink(url) -> offerFile(opener ?: from, url, mimeType)
            else -> say(R.string.browser_download_unsupported)
        }
        if (emptyWindow) closeSoon(from) else backToPage(from, view)
    }

    /**
     * A torrent file is opened as a torrent: fetched as the page would, then Add torrent. Anything
     * else served in its place (a login page) goes on as a plain download.
     */
    private fun openTorrentFile(link: String, session: BrowserSession) {
        scope.launch {
            val fetching = launch { messages.showSnackbar(resources().getString(R.string.browser_torrent_fetching)) }
            val local = viewModel.fetchTorrent(link, session)
            fetching.cancel()
            if (local != null) onTorrent(local) else onDownload(link, session)
        }
    }

    /** A page can offer files without end, and nothing else can be reached while the user is asked: only so many wait. */
    private fun offerFile(maker: BrowserTab, url: String, mimeType: String?) {
        fun enough() = maker.files.refused || files.size >= MAX_OFFERED_FILES
        if (enough()) return
        scope.launch {
            val file = maker.files.find(url, mimeType)
            when {
                file == null -> messages.showSnackbar(resources().getString(R.string.browser_download_unsupported))
                enough() || viewModel.tab(maker.id) == null -> file.release()
                // From a frame of another site, that site made it, not the page around it.
                else -> files += OfferedFile(file, maker, file.site ?: maker.url)
            }
        }
    }

    // One question at a time, whatever a page asks for.
    private var asking = false

    /** Tells what the page wanted and couldn't do by itself; [then] is the user's yes. */
    private fun ask(from: BrowserTab, message: String, action: String, then: () -> Unit) {
        if (asking || viewModel.current.value !== from) return
        asking = true
        scope.launch {
            try {
                if (messages.showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) then()
            } finally {
                asking = false
            }
        }
    }

    /** A link of another app's ("tg://…"): opened there when the user says so. */
    private fun offerApp(from: BrowserTab, link: String) {
        val intent = BrowserWebView.appIntent(link, context.packageName) ?: return
        ask(from, resources().getString(R.string.browser_app_link, BrowserWebView.appName(context, intent)), resources().getString(R.string.action_open)) {
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                // No app for it, or one that doesn't let itself be opened from here.
                say(R.string.browser_app_none)
            }
        }
    }

    /**
     * The page opened a window without a tap, which is blocked, as in any browser. Told a few times a
     * page at most; "Allow" opens the one it wanted.
     */
    fun offerWindow(from: BrowserTab) {
        if (from.wishesTold >= MAX_WISHES_TOLD) return
        val site = from.url?.toHttpUrlOrNull()?.host ?: return
        scope.launch {
            // The address comes from the page's script, a moment later or earlier.
            delay(WINDOW_ADDRESS_MS)
            val link = from.windowAddress
            if (link != null && viewModel.adBlocker.knownBlocked(link)) return@launch
            from.wishesTold++
            ask(from, resources().getString(R.string.browser_popup_blocked, site), resources().getString(R.string.browser_popup_allow)) {
                if (link == null) from.windowAllowed = true else leaveTab { viewModel.openTab(link, select = true, opener = from) }
            }
        }
    }

    /** A window [from]'s page opened on a tap was refused, as the user wants of [site] (Site settings): they can change that here. */
    fun refusedWindow(from: BrowserTab, site: String) =
        ask(from, resources().getString(R.string.browser_popup_blocked, site), resources().getString(R.string.browser_popup_allow)) {
            viewModel.setPopupsBlocked(site, false)
        }

    /**
     * Whether the link of [request] is not one to load in [from], and was seen to. Only web pages load in
     * a tab. A mail, phone or `intent:` link goes to its app on a tap (see [BrowserWebView.openExternally]);
     * a new window opened for one was tapped for too, and closes.
     */
    fun leaveForApp(from: BrowserTab, view: WebView, request: WebResourceRequest): Boolean {
        val scheme = request.url.scheme?.lowercase()
        val link = request.url.toString()
        if (scheme == "http" || scheme == "https") {
            // Known to be a file: handed over unopened, as a link that works once is used up by opening it.
            if (!request.isForMainFrame || !request.hasGesture() || request.isRedirect) return false
            if (!from.isFile(link) && from.openerId?.let(viewModel::tab)?.isFile(link) != true) return false
            startDownload(from, view, link)
            return true
        }
        if (PageFiles.isPageLink(link)) {
            // A file the page made, opened instead of downloaded: it is offered for saving. In a frame it is shown.
            if (!request.isForMainFrame) return false
            startDownload(from, view, link)
            return true
        }
        val emptyWindow = isEmptyWindow(from, view)
        if (MagnetLinks.isMagnet(link)) {
            // A magnet link is a torrent: Add torrent, as for one opened from another app.
            if (request.hasGesture() || emptyWindow) onTorrent(link)
            if (emptyWindow) closeSoon(from)
            return true
        }
        if (request.hasGesture() || emptyWindow) {
            var loaded = false
            val instead = { address: String ->
                loaded = true
                view.loadUrl(address)
            }
            val done = BrowserWebView.openExternally(view.context, link, instead.takeIf { request.isForMainFrame })
            val opener = from.openerId?.let(viewModel::tab)
            if (emptyWindow && !loaded) closeSoon(from)
            if (!done) scope.launch { offerApp(if (emptyWindow && opener != null) opener else from, link) }
        } else if (request.isForMainFrame && from.wishesTold < MAX_WISHES_TOLD) {
            // A page that only leads on to an app.
            from.wishesTold++
            offerApp(from, link)
        }
        return true
    }

    private companion object {
        /** How many of the files pages made wait for an answer at most. */
        const val MAX_OFFERED_FILES = 10

        /** How many windows and other apps a page wants by itself the user hears of, and how long a window's address may take to be known. */
        const val MAX_WISHES_TOLD = 3
        const val WINDOW_ADDRESS_MS = 200L
    }
}
