package com.tailrace.app.ui.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.webkit.WebView
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.Clipboard
import com.tailrace.app.R
import com.tailrace.app.data.repository.historyKey
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.ui.components.copyText
import com.tailrace.app.util.ClipboardLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What the bar, the menus and the switcher do with the tabs and the page on screen. Made once for the
 * screen: it looks up what is shown as it is asked, so the actions it hands out never change and
 * nothing is drawn again for them.
 */
@Stable
internal class BrowserControls(
    private val viewModel: BrowserViewModel,
    private val activity: Activity?,
    private val context: Context,
    private val clipboard: Clipboard,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
    private val resources: () -> Resources,
    val switcher: SwitcherState,
    private val prompts: PagePrompts,
    private val onTorrent: (String) -> Unit,
    /** The floating navigation comes back into view. */
    private val showNav: () -> Unit,
    /** The floating navigation's height, which a picture of the page leaves out. */
    private val bottomChromePx: () -> Int,
    clearing: MutableState<Boolean>,
    filing: MutableState<String?>,
) {
    /** The WebView on screen. */
    var view by mutableStateOf<WebView?>(null)

    /** What is shown of the tab on screen, and its round button. */
    lateinit var page: PageState
    lateinit var videos: PageVideoButton
    lateinit var links: PageLinks

    /** Clearing browsing data is to be confirmed. */
    var clearing by clearing

    /** The bookmark just made, while its folder is being chosen. */
    var filing by filing

    private val tab: BrowserTab? get() = viewModel.current.value
    private val host: String? get() = page.url?.toHttpUrlOrNull()?.host

    private fun say(text: Int) {
        scope.launch { messages.showSnackbar(resources().getString(text)) }
    }

    /**
     * Loads [target] in the shown tab, or in a new one from the start screen with no tab. A new tab's
     * page loads as its WebView is attached, which showing the page does.
     */
    fun open(target: String) {
        val shown = tab ?: return run { viewModel.openTab(target, select = true) }
        val loadsNow = !shown.isBlank
        shown.load(target)
        if (loadsNow) {
            page.url = target
            view?.let { viewModel.load(shown, it) }
        }
    }

    /**
     * Takes a picture of the shown page (its small copy is the tab's picture in the switcher), then
     * runs [then] with it (another tab, the switcher, the start screen); null when there is none.
     */
    fun leaveTab(then: (PageSnapshot?) -> Unit) {
        val view = view
        val window = activity?.window
        val leaving = tab
        if (view == null || window == null || leaving == null || leaving.view !== view) return then(null)
        // Being pictured already (a second tap): once is enough for both.
        picturing?.let { (of, waiting) -> if (of === leaving) return run { waiting += then } }
        val waiting = arrayListOf(then)
        picturing = leaving to waiting
        PageSnapshot.capture(window, view, bottomChromePx()) { picture ->
            if (picturing?.second === waiting) picturing = null
            picture?.let(leaving::pictured)
            waiting.toList().forEach { it(picture) }
        }
    }

    /** The tab whose page is being pictured, and what waits for the picture. */
    private var picturing: Pair<BrowserTab, MutableList<(PageSnapshot?) -> Unit>>? = null

    fun showTabs() {
        if (switcher.shown || switcher.zoom != null) return
        val leaving = tab
        leaveTab { picture ->
            if (switcher.shown || switcher.zoom != null) return@leaveTab
            showNav()
            switcher.open(leaving, picture)
        }
    }

    // The offer to bring back what was closed last: the next one takes its place at once.
    private var undoOffer: Job? = null

    /** Says that [closed] tabs were closed and offers them back; [select] shows the one brought back. */
    fun offerBack(closed: List<ClosedTab>, select: Boolean) {
        if (closed.isEmpty()) return
        val message = if (closed.size == 1) {
            resources().getString(R.string.browser_tab_closed)
        } else {
            resources().getQuantityString(R.plurals.browser_tabs_closed, closed.size, closed.size)
        }
        sayClosed(message) { viewModel.reopen(closed, select) }
    }

    private fun sayClosed(message: String, undo: (() -> Unit)?) {
        undoOffer?.cancel()
        undoOffer = scope.launch {
            val result = messages.showSnackbar(message, actionLabel = undo?.let { resources().getString(R.string.action_undo) }, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) undo?.invoke()
        }
    }

    /** Closes the tab [id]; what a private one showed doesn't come back, which is said instead of offering it. */
    fun closeTab(id: Long, select: Boolean) {
        val tab = viewModel.tab(id) ?: return
        val closed = viewModel.closeTab(tab)
        when {
            closed != null -> offerBack(listOf(closed), select)
            tab.private && tab.url != null -> sayClosedPrivate(1)
            else -> undoOffer?.cancel()
        }
    }

    fun closeAllTabs() {
        switcher.shown = false
        val private = viewModel.tabs.value.count { it.private && !it.blank }
        val closed = viewModel.closeAllTabs()
        if (closed.isEmpty() && private > 0) sayClosedPrivate(private) else offerBack(closed, select = false)
    }

    fun closePrivateTabs() {
        val count = viewModel.tabs.value.count { it.private }
        viewModel.closeAllTabs(onlyPrivate = true)
        if (count > 0) sayClosedPrivate(count)
    }

    private fun sayClosedPrivate(count: Int) = sayClosed(resources().getQuantityString(R.plurals.browser_private_closed, count, count), undo = null)

    fun newTab() {
        switcher.shown = false
        viewModel.newTab()
    }

    /** A new private tab, or why there can't be one. */
    fun newPrivateTab() {
        if (!viewModel.privateTabs) return say(R.string.browser_private_unsupported)
        switcher.shown = false
        viewModel.newTab(private = true)
    }

    /** Opens [link] in a new tab after this one, which waits there until shown; the snackbar can switch to it. */
    fun openInNewTab(link: String, private: Boolean = tab?.private == true) {
        val opened = viewModel.openTab(link, select = false, opener = tab, private = private)
        scope.launch {
            val result = messages.showSnackbar(
                resources().getString(R.string.browser_opened_in_new_tab),
                actionLabel = resources().getString(R.string.browser_switch_to_tab),
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) leaveTab { viewModel.select(opened) }
        }
    }

    /**
     * Back: through the pages, then out of the tab: to the tab it was opened from, closing it (a link
     * opened in a new tab), as in Chrome; otherwise to the start screen, the tab kept.
     */
    fun back() {
        val shown = tab
        when {
            page.canGoBack -> view?.goBack()
            shown == null -> Unit
            shown.openerId?.let(viewModel::tab) != null -> viewModel.closeTab(shown)
            else -> leaveTab { viewModel.showStartScreen() }
        }
    }

    fun copy(link: String) {
        scope.launch { clipboard.copyText(link, messages, resources().getString(R.string.link_copied)) }
    }

    private fun share() {
        val url = page.url?.takeIf { it.toHttpUrlOrNull() != null } ?: return
        // A name and password in the address are the user's own.
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, BrowserAddress.withoutLogin(url))
        view?.title?.takeIf { it.isNotBlank() }?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
        runCatching { context.startActivity(Intent.createChooser(send, null)) }
    }

    private fun stop() {
        val view = view ?: return
        view.stopLoading()
        page.next = null
        // The box goes back to the page still shown; without one it keeps what was asked for, to try again.
        val tab = tab?.takeIf { it.view === view && view.copyBackForwardList().size > 0 } ?: return
        view.post { if (tab.view === view && !page.loading) links.backToPage(tab, view) }
        page.loading = false
    }

    private fun reload() {
        tab?.let { prompts.reloaded(it.id) }
        val view = view ?: return
        // Stopped before it had anything: there is nothing to load again but its address.
        if (view.url == null) tab?.let { viewModel.load(it, view) } else view.reload()
    }

    private fun openCopied() {
        // Read on the tap, not before; a copied magnet link is a torrent.
        scope.launch {
            val link = linkIn(ClipboardLinks.readText(context))
            when {
                link == null -> say(R.string.suggest_copied_none)
                MagnetLinks.isMagnet(link) -> onTorrent(link)
                else -> open(link)
            }
        }
    }

    private fun toggleBookmark() {
        val url = page.url ?: return
        val key = historyKey(url) ?: return
        val adding = viewModel.bookmarks.value.none { it.url == key }
        viewModel.toggleBookmark(url, view?.title)
        if (!adding) return
        scope.launch {
            val result = messages.showSnackbar(
                resources().getString(R.string.browser_bookmarked),
                actionLabel = resources().getString(R.string.browser_folder_choose),
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) filing = key
        }
    }

    private fun clearSite() {
        val url = page.url ?: return
        viewModel.clearSiteData(url)
        view?.reload()
        say(R.string.browser_site_cleared)
    }

    /** Clears what was ticked, and says what that was. */
    fun clear(history: Boolean, site: Boolean) {
        clearing = false
        scope.launch {
            if (history) viewModel.clearHistory()
            if (site) viewModel.clearAllSiteData()
            say(
                when {
                    history && site -> R.string.browser_cleared
                    history -> R.string.browser_cleared_history
                    else -> R.string.browser_cleared_site
                },
            )
        }
    }

    /** What the screen can ask for. [allowed] runs a start of downloads once the app may save them. */
    fun actions(allowed: (() -> Unit) -> Unit) = BrowserActions(
        onSubmit = { input ->
            val magnet = MagnetLinks.find(input)
            if (magnet != null) onTorrent(magnet) else BrowserAddress.resolve(input, viewModel.searchEngine.value)?.let(::open)
        },
        onClose = { tab?.let { closeTab(it.id, select = true) } },
        onBack = ::back,
        onForward = { view?.goForward() },
        onReload = ::reload,
        onStop = ::stop,
        onCopyLink = { page.url?.takeIf { it.isNotEmpty() }?.let(::copy) },
        onSharePage = ::share,
        onOpenHistory = ::open,
        onCopiedLink = ::openCopied,
        onRemoveHistory = viewModel::removeFromHistory,
        onClearData = { clearing = true },
        onVideoButton = { videos.pressed() },
        onShowVideos = { videos.listShown = it },
        onSelectVideos = { videos.tick(it) },
        onStartVideos = { at, then -> videos.startTicked(at, then, allowed) },
        onShowRefused = { videos.refusedShown = it },
        onLookAgain = { videos.lookAgain() },
        onDownloadVideo = {
            videos.listShown = false
            videos.download(it)
        },
        loadPicture = viewModel::picture,
        onRefreshVideos = { videos.refresh() },
        onShowTabs = ::showTabs,
        onToggleBookmark = ::toggleBookmark,
        onRemoveBookmark = viewModel::removeBookmark,
        onMoveBookmark = viewModel::moveBookmark,
        onRenameFolder = viewModel::renameFolder,
        onRemoveFolder = viewModel::removeFolder,
        onFind = { query -> if (query.isEmpty()) stopFinding() else view?.findAllAsync(query) },
        onFindNext = { forward -> view?.findNext(forward) },
        onFindClose = ::stopFinding,
        onToggleDesktop = { viewModel.setDesktop(tab?.desktop != true) },
        onToggleAdBlock = { viewModel.setAdBlock(!viewModel.adBlock.value) },
        onPopupsBlocked = { blocked -> host?.let { viewModel.setPopupsBlocked(it, blocked) } },
        onAdsAllowed = { allowedHere -> host?.let { viewModel.setAdsAllowed(it, allowedHere) } },
        onClearSiteData = ::clearSite,
        onNewTab = { leaveTab { newTab() } },
        onNewPrivateTab = { leaveTab { newPrivateTab() } },
        onClosePrivateTabs = ::closePrivateTabs,
        onReopenTab = { leaveTab { viewModel.reopen(select = true) } },
        // The page is pictured before it slides, for its card and for coming back to it.
        onSwipeStart = { leaveTab {} },
        onSwipeToTab = switcher::swipedTo,
        onPageArea = { switcher.pageArea = it },
    )

    private fun stopFinding() {
        view?.clearMatches()
        page.findMatch = null
    }
}
