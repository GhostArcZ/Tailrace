package com.tailrace.app.ui.browser

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.tailrace.app.data.repository.historyKey
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import android.view.HapticFeedbackConstants
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.Alignment
import com.tailrace.app.ui.components.LocalBottomChromePadding
import com.tailrace.app.R
import com.tailrace.app.util.ClipboardLinks
import com.tailrace.app.ui.components.rememberHaptics
import androidx.compose.runtime.saveable.Saver
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import com.tailrace.app.ui.components.LocalNavFab
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.engine.torrent.TorrentFileFetcher
import com.tailrace.app.ui.components.copyText
import com.tailrace.app.ui.newdownload.rememberStartPermissionGate
import com.tailrace.app.ui.components.LocalMainNavScroll
import com.tailrace.app.ui.components.LocalShowMainNav
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import androidx.compose.ui.draw.clip
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow

/**
 * The Browser tab. A page that starts a download (a file the WebView can't show), a link or
 * image long-pressed, or a video the page offers is handed to [onDownload] as a link, which opens
 * the New download sheet: the app's own engine does the download, with its segments, resume and
 * checks, not the WebView. The link goes with the [BrowserSession] it was found in (user agent,
 * the page it came from), and the engine reads the WebView's cookies for it, so a download that
 * needs a login works.
 *
 * Only web pages are opened. The web view can't read the app's files, and camera, microphone and
 * location stay off.
 */
// The touch listener on the page only watches (it never takes a touch), so it has no click to report.
@SuppressLint("ClickableViewAccessibility")
@Composable
fun BrowserRoute(
    onDownload: (String, BrowserSession) -> Unit,
    snackbarHostState: SnackbarHostState,
    viewModel: BrowserViewModel = hiltViewModel(),
    /** A magnet link tapped, or a `.torrent` file the page served (its local `file://` link): to Add torrent. */
    onTorrent: (String) -> Unit = {},
    /** To the list of downloads, from the message that some have started. */
    onShowDownloads: () -> Unit = {},
    /** False while the tab slides in or out: the page is held until it is on screen and still. */
    pageRunning: Boolean = true,
    /** A page to open in a new tab, asked for elsewhere in the app; [onPageOpened] once it is. */
    openPage: String? = null,
    openPrivate: Boolean = false,
    onPageOpened: () -> Unit = {},
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val resources = LocalResources.current
    val density = LocalDensity.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val currentOnDownload by rememberUpdatedState(onDownload)
    val currentOnTorrent by rememberUpdatedState(onTorrent)
    val currentOnShowDownloads by rememberUpdatedState(onShowDownloads)
    val haptics = rememberHaptics()
    val history by viewModel.historyEntries.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val popupBlocked by viewModel.popupBlocked.collectAsStateWithLifecycle()
    val adsAllowed by viewModel.adsAllowed.collectAsStateWithLifecycle()
    val searchEngine by viewModel.searchEngine.collectAsStateWithLifecycle()
    val adBlock by viewModel.adBlock.collectAsStateWithLifecycle()
    val blockedTitle = stringResource(R.string.adblock_page_title)
    val blockedBody = stringResource(R.string.adblock_page_body)
    // Names this screen when it takes the WebView from the ViewModel (and gives it back).
    val screenToken = remember { Any() }
    // Scrolling the page slides the address box and the floating navigation away, or back.
    val onPageScrolled by rememberUpdatedState(LocalMainNavScroll.current)
    val showNav by rememberUpdatedState(LocalShowMainNav.current)
    // The tab on screen (null: the start screen). What the screen shows of a page belongs to its tab:
    // another tab starts from what its own page is.
    val tab by viewModel.current.collectAsStateWithLifecycle()
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val canReopen by viewModel.canReopen.collectAsStateWithLifecycle()
    val tabKey = tab?.id
    // Find in page: keyed per tab so match counts never bleed across tabs.
    var findMatch by remember(tabKey) { mutableStateOf<Pair<Int, Int>?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    // A page's new window has no address until it starts loading: it is a page all the same.
    // A new tab with nothing loaded yet is the start screen; once it has an address it is a page, and
    // what the screen shows of it starts again from there (it never goes back to being new).
    val tabBlank = tab?.isBlank == true
    var state by remember(tabKey, tabBlank) { mutableStateOf(BrowserUiState(url = tab?.takeIf { !it.isBlank }?.let { it.url.orEmpty() })) }
    val pullProgress = remember(tabKey, tabBlank) { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val certificateExceptions by viewModel.certificateExceptions.collectAsStateWithLifecycle()
    val videos by (tab?.pageVideos ?: NoVideos).collectAsStateWithLifecycle()
    val videoTitle by (tab?.videoTitle ?: NoTitle).collectAsStateWithLifecycle()
    val videoDetails by (tab?.videoDetails ?: NoDetails).collectAsStateWithLifecycle()
    val playback by (tab?.playback ?: NoPlayback).collectAsStateWithLifecycle()
    val videosRefreshing by (tab?.refreshing ?: NotRefreshing).collectAsStateWithLifecycle()
    val adsBlocked by (tab?.adsBlocked ?: NoneBlocked).collectAsStateWithLifecycle()
    val refused by (tab?.refused ?: NotRefused).collectAsStateWithLifecycle()
    var refusedShown by rememberSaveable(tabKey) { mutableStateOf(false) }
    // Another video now: the sheet doesn't come back by itself with the next one.
    LaunchedEffect(refused == null) { if (refused == null) refusedShown = false }
    // The round button shows that a video is being read, once that takes a moment; pages name small
    // files all the time, and a ring flashing for each says nothing.
    var videoChecking by remember(tabKey) { mutableStateOf(false) }
    // It was pressed meanwhile, or the page is looked at again: it goes on once the reading is done.
    var awaited by remember(tabKey) { mutableStateOf(false) }
    // The page is being looked at again because the round button asked for it.
    var looking by remember(tabKey) { mutableStateOf(false) }
    var lookingSince by remember(tabKey) { mutableLongStateOf(0L) }
    LaunchedEffect(tabKey, videosRefreshing, videos.isEmpty()) {
        if (videosRefreshing && videos.isEmpty()) {
            delay(CHECKING_SHOWN_AFTER_MS)
            videoChecking = true
        } else {
            videoChecking = false
        }
    }
    // The list of the page's videos.
    var videosShown by rememberSaveable(tabKey) { mutableStateOf(false) }
    var tabsShown by rememberSaveable { mutableStateOf(false) }
    var linkMenu by remember { mutableStateOf<PressedOnPage?>(null) }
    // Files pages made and want saved: the user is asked for one after the other.
    var pageFiles by remember { mutableStateOf(emptyList<OfferedFile>()) }
    // The bookmark just made, while its folder is being chosen.
    var filing by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf<FullscreenVideo?>(null) }
    // A new one is built after the page's renderer is gone (see onRenderProcessGone).
    var pageGeneration by remember { mutableIntStateOf(0) }

    LaunchedEffect(webView, pageRunning) { webView?.let { viewModel.setRunning(it, pageRunning) } }

    // A reload started by pulling shows its indicator until the page has loaded (and a moment at least).
    LaunchedEffect(state.pullRefreshing) {
        if (!state.pullRefreshing) return@LaunchedEffect
        delay(PULL_MIN_SHOWN_MS)
        withTimeoutOrNull(PULL_MAX_SHOWN_MS) { snapshotFlow { state.loading }.first { !it } }
        state = state.copy(pullRefreshing = false)
    }

    // The page being shown, readable from the WebView's network threads (which can't ask the view).
    val currentPage = remember(tabKey) { AtomicReference(tab?.url) }
    // The site a page is being loaded from: until it answers, the view still gives the page before it.
    val loadingHost = remember(tabKey) { AtomicReference<String?>(null) }

    fun refresh(view: WebView, pageTab: BrowserTab) {
        state = state.copy(
            url = view.url ?: state.url,
            canGoBack = view.canGoBack(),
            canGoForward = view.canGoForward(),
        )
        pageTab.pageNavigated(view.url, view.title)
        currentPage.set(view.url)
    }

    fun sessionFor(referer: String?): BrowserSession = viewModel.session(referer)

    /**
     * Loads [target] in the shown tab, or in a new one from the start screen with no tab. A new tab's
     * page loads as its WebView is attached, which showing the page does.
     */
    fun open(target: String) {
        val shownTab = tab
        if (shownTab == null) {
            viewModel.openTab(target, select = true)
        } else if (shownTab.isBlank) {
            shownTab.load(target)
            state = state.copy(url = target)
        } else {
            shownTab.load(target)
            state = state.copy(url = target)
            webView?.loadUrl(target)
        }
    }

    // The floating navigation's height, which a picture of the page leaves out.
    val bottomChromePx = with(density) { (LocalBottomChromePadding.current + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()).roundToPx() }

    /**
     * Takes a picture of the shown page (its small copy is the tab's picture in the switcher), then
     * runs [then] with it (another tab, the switcher, the start screen); null when there is none.
     */
    fun leaveTab(then: (PageSnapshot?) -> Unit) {
        val view = webView
        val window = activity?.window
        val leaving = tab
        if (view == null || window == null || leaving == null || leaving.view !== view) return then(null)
        PageSnapshot.capture(window, view, bottomChromePx) { picture ->
            picture?.let(leaving::pictured)
            then(picture)
        }
    }

    LaunchedEffect(openPage) {
        if (openPage == null) return@LaunchedEffect
        tabsShown = false
        leaveTab { viewModel.openTab(openPage, select = true, private = openPrivate) }
        onPageOpened()
    }

    // Where each card's picture is in the switcher, and the page's area, for the zoom between them.
    val cardPictures = remember { mutableStateMapOf<Long, Rect>() }
    var pageArea by remember { mutableStateOf<Rect?>(null) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var zoom by remember { mutableStateOf<TabZoom?>(null) }
    // The switcher fades in when there is no page to zoom out of (from the start screen).
    val switcherFade = remember { Animatable(1f) }

    /** The tab switcher, the page shrinking into its card, as in Chrome. */
    fun showTabs() {
        if (tabsShown || zoom != null) return
        cardPictures.clear()
        val leaving = tab
        leaveTab { picture ->
            showNav()
            if (picture != null && leaving != null) {
                // Also the picture the card grows back from, at full size.
                leaving.pageSnapshot = picture
                zoom = TabZoom(leaving.id, picture.image, picture.fill, picture.bounds, ZoomKind.OPENING)
            } else {
                scope.launch {
                    switcherFade.snapTo(0f)
                    switcherFade.animateTo(1f, tween(SWITCHER_FADE_MS))
                }
            }
            tabsShown = true
        }
    }

    /** Leaves the switcher for [target]'s page, its card growing into it (null: the start screen). */
    fun hideTabs(target: Long?) {
        if (zoom != null) return
        val card = target?.let { cardPictures[it] }
        val area = pageArea
        val shown = target?.let(viewModel::tab)
        // A new tab is the start screen, not a page to grow into.
        if (shown == null || card == null || area == null || shown.isBlank) {
            tabsShown = false
            if (target == null) viewModel.showStartScreen() else viewModel.select(target)
            return
        }
        val full = shown.pageSnapshot
        zoom = TabZoom(shown.id, full?.image ?: shown.thumbnail, full?.fill ?: shown.thumbnailFill ?: Color.White, area, ZoomKind.CLOSING)
    }

    // The zoom's steps. Opening waits (a moment at most) for the card to be laid out; closing shows the
    // tab once the card has grown to the page, and its picture stays a moment for the page to draw.
    LaunchedEffect(zoom) {
        val z = zoom ?: return@LaunchedEffect
        when (z.kind) {
            ZoomKind.OPENING -> {
                val placed = withTimeoutOrNull(CARD_WAIT_MS) { snapshotFlow { cardPictures[z.tabId] }.first { it != null } }
                if (placed != null) z.progress.animateTo(1f, tween(ZOOM_OUT_MS, easing = ZoomEasing))
            }
            ZoomKind.CLOSING, ZoomKind.COVER -> {
                if (z.kind == ZoomKind.CLOSING) z.progress.animateTo(1f, tween(ZOOM_IN_MS, easing = ZoomEasing)) else z.progress.snapTo(1f)
                tabsShown = false
                viewModel.select(z.tabId)
                delay(SNAPSHOT_HOLD_MS)
                z.fade.animateTo(0f, tween(SNAPSHOT_FADE_MS))
            }
        }
        zoom = null
    }

    // The offer to bring back what was closed last: the next one takes its place at once.
    val undoOffer = remember { AtomicReference<Job?>(null) }

    /** Says that [closed] tabs were closed and offers them back; [select] shows the one brought back. */
    fun offerBack(closed: List<ClosedTab>, select: Boolean) {
        undoOffer.getAndSet(null)?.cancel()
        if (closed.isEmpty()) return
        undoOffer.set(
            scope.launch {
                val message = if (closed.size == 1) {
                    resources.getString(R.string.browser_tab_closed)
                } else {
                    resources.getQuantityString(R.plurals.browser_tabs_closed, closed.size, closed.size)
                }
                val result = snackbarHostState.showSnackbar(
                    message,
                    actionLabel = resources.getString(R.string.action_undo),
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) viewModel.reopen(closed, select)
            },
        )
    }

    /** Doesn't ask for those of [pageFiles] any more that [which] picks. */
    fun forgetFiles(which: (OfferedFile) -> Boolean) {
        val (gone, left) = pageFiles.partition(which)
        if (gone.isEmpty()) return
        pageFiles = left
        gone.forEach { it.file.release() }
    }
    LaunchedEffect(tabs) { forgetFiles { viewModel.tab(it.tab.id) == null } }

    /** A new private tab, or why there can't be one. */
    fun newPrivateTab() {
        if (viewModel.privateTabs) {
            tabsShown = false
            viewModel.newTab(private = true)
        } else {
            scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.browser_private_unsupported)) }
        }
    }

    // A private page is left out of the recent apps' picture of this one.
    val hidden = tab?.private == true || (tabsShown && tabs.any { it.private })
    DisposableEffect(activity, hidden) {
        if (hidden) activity?.hideFromRecents(true)
        onDispose { if (hidden) activity?.hideFromRecents(false) }
    }

    /** Opens [link] in a new tab after this one, which waits there until shown; the snackbar can switch to it. */
    fun openInNewTab(link: String, private: Boolean = tab?.private == true) {
        val opened = viewModel.openTab(link, select = false, opener = tab, private = private)
        scope.launch {
            val result = snackbarHostState.showSnackbar(
                resources.getString(R.string.browser_opened_in_new_tab),
                actionLabel = resources.getString(R.string.browser_switch_to_tab),
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) leaveTab { viewModel.select(opened) }
        }
    }

    /**
     * A page's new window that never showed a page: it went straight to a file or to another app.
     * Nothing is left to show in it, so it closes, back to the page that opened it (later, not from
     * inside its own WebView's call).
     */
    fun isEmptyWindow(from: BrowserTab, view: WebView) = from.openerId != null && view.copyBackForwardList().size == 0

    fun closeEmptyWindow(from: BrowserTab) {
        scope.launch { viewModel.closeTab(from) }
    }

    /**
     * What was to load in [from] was a file: the address box goes back to the page still shown. A tab
     * with no page yet closes, back to the start screen (later, not from inside its own WebView's call).
     */
    fun backToPage(from: BrowserTab, view: WebView) {
        val page = view.url?.takeIf { view.copyBackForwardList().size > 0 }
        if (from.url == page) return
        from.stayedOn(page, view.title)
        currentPage.set(page)
        if (page == null) {
            scope.launch { viewModel.closeTab(from) }
        } else if (viewModel.current.value === from) {
            state = state.copy(url = page, loading = false)
        }
    }

    /**
     * A file the page asked for that it can't show: to the New download sheet, whose probe finds the
     * name and size. The page it came from is the referrer; for a new window opened only for the
     * file (a download button with `target="_blank"`), that is the page that opened the window.
     */
    fun startDownload(from: BrowserTab, view: WebView, url: String, mimeType: String? = null, contentDisposition: String? = null) {
        val emptyWindow = isEmptyWindow(from, view)
        if (Links.normalize(url) != null) {
            val opener = from.openerId?.let(viewModel::tab)
            // What a form was answered with has to be asked for with the form.
            val link = from.formLink(url) ?: opener?.formLink(url)?.takeIf { emptyWindow } ?: url
            val session = if (emptyWindow && opener != null) {
                // The page's, but as the tab the link was opened in: that can be a private one.
                opener.session(opener.url).copy(privateSession = from.privateSession)
            } else {
                from.session(view.url)
            }
            if (TorrentFileFetcher.isTorrentLink(url, mimeType, contentDisposition)) {
                // A torrent file is opened as a torrent: fetched as the page would, then Add torrent.
                // Anything else served in its place (a login page) goes on as a plain download.
                scope.launch {
                    val fetching = launch { snackbarHostState.showSnackbar(resources.getString(R.string.browser_torrent_fetching)) }
                    val local = viewModel.fetchTorrent(link, session)
                    fetching.cancel()
                    if (local != null) currentOnTorrent(local) else currentOnDownload(link, session)
                }
            } else {
                currentOnDownload(link, session)
            }
        } else if (PageFiles.isPageLink(url)) {
            // These exist only inside the page, which is asked for the file: the one that opened the
            // window, when that was opened for the file alone.
            val maker = if (emptyWindow) from.openerId?.let(viewModel::tab) ?: from else from
            // A page can offer them without end, and nothing else can be reached while the user is asked.
            if (!maker.files.refused && pageFiles.size < MAX_OFFERED_FILES) {
                scope.launch {
                    val file = maker.files.find(url, mimeType)
                    when {
                        file == null -> snackbarHostState.showSnackbar(resources.getString(R.string.browser_download_unsupported))
                        maker.files.refused || pageFiles.size >= MAX_OFFERED_FILES || viewModel.tab(maker.id) == null -> file.release()
                        else -> pageFiles += OfferedFile(file, maker, maker.url)
                    }
                }
            }
        } else {
            scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.browser_download_unsupported)) }
        }
        if (emptyWindow) {
            closeEmptyWindow(from)
        } else {
            backToPage(from, view)
        }
    }

    // One question at a time, whatever a page asks for.
    var asking by remember { mutableStateOf(false) }

    /** Tells what the page wanted and couldn't do by itself; [then] is the user's yes. */
    fun ask(from: BrowserTab, message: String, action: String, then: () -> Unit) {
        if (asking || viewModel.current.value !== from) return
        asking = true
        scope.launch {
            try {
                if (snackbarHostState.showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) then()
            } finally {
                asking = false
            }
        }
    }

    /** A link of another app's ("tg://…"): opened there when the user says so. */
    fun offerApp(from: BrowserTab, link: String) {
        val intent = BrowserWebView.appIntent(link) ?: return
        ask(from, resources.getString(R.string.browser_app_link), resources.getString(R.string.action_open)) {
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                // No app for it, or one that doesn't let itself be opened from here.
                scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.browser_app_none)) }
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
            ask(from, resources.getString(R.string.browser_popup_blocked, site), resources.getString(R.string.browser_popup_allow)) {
                if (link == null) from.windowAllowed = true else leaveTab { viewModel.openTab(link, select = true, opener = from) }
            }
        }
    }

    /**
     * Only web pages load in a tab. A mail, phone or `intent:` link goes to its app on a tap (see
     * [BrowserWebView.openExternally]); a new window opened for one was tapped for too, and closes.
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
        val magnet = request.url.toString().takeIf(MagnetLinks::isMagnet)
        if (magnet != null) {
            // A magnet link is a torrent: Add torrent, as for one opened from another app.
            if (request.hasGesture() || emptyWindow) currentOnTorrent(magnet)
            if (emptyWindow) closeEmptyWindow(from)
            return true
        }
        if (request.hasGesture() || emptyWindow) {
            var loaded = false
            val done = BrowserWebView.openExternally(view.context, link) {
                loaded = true
                view.loadUrl(it)
            }
            val opener = from.openerId?.let(viewModel::tab)
            if (emptyWindow && !loaded) closeEmptyWindow(from)
            if (!done) scope.launch { offerApp(if (emptyWindow && opener != null) opener else from, link) }
        } else if (request.isForMainFrame && from.wishesTold < MAX_WISHES_TOLD) {
            // A page that only leads on to an app.
            from.wishesTold++
            offerApp(from, link)
        }
        return true
    }


    // Back: out of the tab switcher or a full-screen video, then back through the pages, then out of
    // the tab: to the tab it was opened from, closing it (a link opened in a new tab), as in Chrome;
    // otherwise to the start screen, the tab kept.
    BackHandler(enabled = fullscreen != null) { fullscreen?.callback?.onCustomViewHidden() }
    BackHandler(enabled = state.pageOpen && fullscreen == null && !tabsShown) {
        val shownTab = tab
        when {
            state.canGoBack -> webView?.goBack()
            shownTab == null -> Unit
            shownTab.openerId?.let(viewModel::tab) != null -> viewModel.closeTab(shownTab)
            else -> leaveTab { viewModel.showStartScreen() }
        }
    }
    BackHandler(enabled = tabsShown) { hideTabs(tab?.id) }

    // A hidden page stops its scripts and media; a paused app's page too.
    LifecycleResumeEffect(webView) {
        val view = webView
        if (view != null) {
            view.onResume()
            viewModel.runTimers(view, true)
        }
        onPauseOrDispose {
            if (view != null) {
                view.onPause()
                viewModel.runTimers(view, false)
            }
        }
    }

    /** Reads the page's videos, title and what its player shows; [then] runs once that is known (or at once with no page). */
    fun scanPage(answerWithinMs: Long = SCAN_ANSWER_MS, then: () -> Unit = {}) {
        val view = webView ?: return then()
        // Only the tab whose page this is hears what it said.
        val pageTab = tab?.takeIf { it.view === view } ?: return then()
        val detector = pageTab.detector
        // A page too busy to answer (or one that never does) still lets the button work, a moment later.
        var done = false
        val once = { if (!done) { done = true; then() } }
        view.postDelayed(once, answerWithinMs)
        view.evaluateJavascript(VideoSources.SCAN_SCRIPT) { raw ->
            val scan = VideoSources.readScan(raw)
            pageTab.videoTitleFound(scan.title)
            detector.fromScan(scan, currentPage.get())
            pageTab.videoShown(scan)
            once()
        }
    }

    // The page's own videos, found in its scripts now and then (players add them late). Requests
    // find the rest, as they are made. Idle when no WebView is active or running.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(webView, pageRunning, lifecycle) {
        if (webView == null || !pageRunning) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                scanPage()
                delay(VIDEO_SCAN_MS)
            }
        }
    }

    // A file the page asks for (an upload): the system's picker, then back to the page.
    var fileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    // Pending SSL certificate warning or website HTTP Basic/Digest sign-in challenge (cancelled on dispose).
    var pendingSsl by remember { mutableStateOf<PendingSslError?>(null) }
    var pendingAuth by remember { mutableStateOf<PendingHttpAuth?>(null) }
    // How often a site's sign-in was cancelled since the tab was last reloaded by hand.
    val signInsRefused = remember(tabKey) { HashMap<String, Int>() }
    DisposableEffect(Unit) {
        onDispose {
            pendingSsl?.handler?.cancel()
            pendingSsl = null
            pendingAuth?.handler?.cancel()
            pendingAuth = null
            fileCallback?.onReceiveValue(null)
            fileCallback = null
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val callback = fileCallback
        fileCallback = null
        if (callback == null) return@rememberLauncherForActivityResult
        val parsed = if (result.resultCode == android.app.Activity.RESULT_OK) {
            val clip = result.data?.clipData
            if (clip != null && clip.itemCount > 0) {
                Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
            } else {
                WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            }
        } else {
            null
        }
        callback.onReceiveValue(parsed)
    }

    // A video taking the whole screen: above the app's own views, with the system bars away.
    DisposableEffect(fullscreen) {
        val window = activity?.window
        val decor = window?.decorView as? ViewGroup
        val current = fullscreen
        if (current != null && window != null && decor != null) {
            decor.addView(current.view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            WindowCompat.getInsetsController(window, decor).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (current != null && window != null && decor != null) {
                decor.removeView(current.view)
                WindowCompat.getInsetsController(window, decor).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    /** The New download sheet for [video], with what was found out about it. */
    fun downloadVideo(pageTab: BrowserTab, video: PageVideo) {
        val pick = viewModel.pick(pageTab, video)
        currentOnDownload(pick.link, pick.session)
    }
    // A second press while the page is still being asked is the same press.
    val finding = remember(tabKey) { AtomicBoolean() }


    val startSettings by viewModel.startSettings.collectAsStateWithLifecycle()
    // Android 8 to 10 let the app write in Download only when the user allowed it.
    val withPermissions = rememberStartPermissionGate(
        folder = startSettings?.first.orEmpty(),
        notificationPromptShown = startSettings?.second ?: true,
        onNotificationPromptShown = viewModel::markNotificationPromptShown,
    )
    val startVideos by rememberUpdatedState(withPermissions)
    // Several of the list's videos, ticked to start together.
    var ticked by rememberSaveable(tabKey, stateSaver = TickedSaver) { mutableStateOf<VideoSelection?>(null) }
    val startingVideos by viewModel.startingVideos.collectAsStateWithLifecycle()
    val selection = ticked?.let { it.copy(ids = it.ids.filterTo(HashSet()) { id -> videos.any { v -> v.id == id } }, starting = startingVideos != null) }
    val videosHave by remember(tab, videosShown) { tab?.takeIf { videosShown }?.let(viewModel::alreadyHere) ?: flowOf(emptySet()) }
        .collectAsStateWithLifecycle(emptySet())
    // The page went to another one, without these videos: the list doesn't come back by itself with the next ones.
    LaunchedEffect(videosShown, videos.isEmpty(), videosRefreshing) { if (videos.isEmpty() && !videosRefreshing) videosShown = false }
    // The list closed: next time it opens as a list.
    LaunchedEffect(videosShown) { if (!videosShown) ticked = null }

    // What the round button is for: why the video can't be saved, the one that is meant, or the list. False with none.
    fun showFound(pageTab: BrowserTab): Boolean {
        val meant = PageVideos.meant(pageTab.pageVideos.value, pageTab.playback.value)
        when {
            pageTab.refused.value != null -> refusedShown = true
            meant != null -> downloadVideo(pageTab, meant)
            pageTab.pageVideos.value.isNotEmpty() || videosShown -> videosShown = true
            else -> return false
        }
        return true
    }
    LaunchedEffect(viewModel) {
        viewModel.startedVideos.collect { (of, started, later, left) ->
            if (viewModel.current.value === of) {
                // The ones that couldn't start stay ticked, saying so.
                if (left.isEmpty()) videosShown = false else ticked = ticked?.copy(ids = left, failed = left)
            }
            if (started > 0) {
                haptics.started()
                scope.launch {
                    val text = if (later) R.plurals.videos_later else R.plurals.batch_started
                    val result = snackbarHostState.showSnackbar(
                        message = resources.getQuantityString(text, started, started),
                        actionLabel = resources.getString(R.string.browser_download_view),
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) currentOnShowDownloads()
                }
            }
        }
    }
    val navFab = LocalNavFab.current
    LaunchedEffect(tab, awaited) {
        if (!awaited) return@LaunchedEffect
        val pageTab = tab
        if (pageTab != null) {
            withTimeoutOrNull(AWAITED_MS) {
                combine(pageTab.refreshing, pageTab.pageVideos, pageTab.refused) { reading, found, no -> !reading || found.isNotEmpty() || no != null }.first { it }
            }
            // Long enough to be seen doing it.
            if (looking) delay(lookingSince + LOOKING_SHOWN_MS - SystemClock.uptimeMillis())
            looking = false
            // Nothing to save after all: said, and what may help, as players often load their video only once played.
            if (!showFound(pageTab)) scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.browser_no_video_found)) }
        }
        looking = false
        awaited = false
    }

    /** Looks for the page's videos from the start: what was refused or failed is asked about again, and its scripts read again. */
    fun lookAgain() {
        val pageTab = tab ?: return
        if (looking) return
        looking = true
        lookingSince = SystemClock.uptimeMillis()
        haptics.tick()
        pageTab.lookAgain()
        webView?.evaluateJavascript(VideoSources.FORGET_SCAN_SCRIPT, null)
        scanPage { awaited = true }
    }
    val actions = BrowserActions(
        onSubmit = { input ->
            val magnet = MagnetLinks.find(input)
            if (magnet != null) currentOnTorrent(magnet) else BrowserAddress.resolve(input, searchEngine)?.let(::open)
        },
        onClose = { tab?.let(viewModel::closeTab)?.let { offerBack(listOf(it), select = true) } },
        onForward = { webView?.goForward() },
        onReload = {
            signInsRefused.clear()
            webView?.reload()
        },
        onStop = { webView?.stopLoading() },
        onCopyLink = {
            state.url?.takeIf { it.isNotEmpty() }?.let { url ->
                scope.launch { clipboard.copyText(url, snackbarHostState, resources.getString(R.string.link_copied)) }
            }
        },
        onSharePage = {
            state.url?.takeIf { it.toHttpUrlOrNull() != null }?.let { url ->
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, url)
                    .apply { webView?.title?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) } }
                runCatching { context.startActivity(Intent.createChooser(send, null)) }
            }
        },
        onOpenHistory = ::open,
        onCopiedLink = {
            // Read on the tap, not before; a copied magnet link is a torrent.
            val text = ClipboardLinks.readText(context)
            val link = linkIn(text)
            when {
                link == null -> scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.suggest_copied_none)) }
                MagnetLinks.isMagnet(link) -> currentOnTorrent(link)
                else -> open(link)
            }
        },
        onRemoveHistory = viewModel::removeFromHistory,
        onClearData = { confirmClear = true },
        // The page is asked what its player is on, briefly: the button shouldn't seem to hang on a busy page.
        onVideoButton = {
            if (videos.isEmpty() && refused == null) {
                // Still being read: the page is asked meanwhile, and the answer goes on by itself.
                awaited = true
                scanPage()
            } else {
                tab?.takeIf { !finding.getAndSet(true) }?.let { pageTab ->
                    // A playlist that couldn't be read before is read again (a one-time token, a bad moment).
                    pageTab.detector.retryFailed()
                    scanPage(BUTTON_ANSWER_MS) {
                        finding.set(false)
                        if (viewModel.current.value === pageTab) showFound(pageTab)
                    }
                }
            }
        },
        onShowVideos = { videosShown = it },
        onSelectVideos = { now ->
            // Starting to select: with the quality the settings ask for.
            ticked = if (now != null && ticked == null) now.copy(maxHeight = viewModel.startingHeight.value) else now
        },
        onStartVideos = { at ->
            val chosen = selection
            val pageTab = tab
            if (pageTab != null && chosen != null) startVideos { viewModel.startVideos(pageTab, videos.filter { it.id in chosen.ids }, chosen.maxHeight, at) }
        },
        onShowRefused = { refusedShown = it },
        onLookAgain = ::lookAgain,
        onDownloadVideo = { video ->
            videosShown = false
            tab?.let { downloadVideo(it, video) }
        },
        loadPicture = viewModel::picture,
        // The page is looked at again (what the player is on, videos found only now), then every
        // video is checked again: nothing found before is kept.
        onRefreshVideos = {
            tab?.let { pageTab ->
                pageTab.markRefreshing()
                pageTab.detector.retryFailed()
                scanPage { pageTab.refreshVideos(pageTab.videos.value) }
            }
        },
        onShowTabs = ::showTabs,
        onToggleBookmark = {
            state.url?.let { url ->
                val key = historyKey(url) ?: return@let
                val adding = bookmarks.none { it.url == key }
                viewModel.toggleBookmark(url, webView?.title)
                if (adding) {
                    scope.launch {
                        val result = snackbarHostState.showSnackbar(
                            resources.getString(R.string.browser_bookmarked),
                            actionLabel = resources.getString(R.string.browser_folder_choose),
                            duration = SnackbarDuration.Short,
                        )
                        if (result == SnackbarResult.ActionPerformed) filing = key
                    }
                }
            }
        },
        onRemoveBookmark = viewModel::removeBookmark,
        onMoveBookmark = viewModel::moveBookmark,
        onRenameFolder = viewModel::renameFolder,
        onRemoveFolder = viewModel::removeFolder,
        onFind = { query ->
            if (query.isEmpty()) {
                webView?.clearMatches()
                findMatch = null
            } else {
                webView?.findAllAsync(query)
            }
        },
        onFindNext = { forward -> webView?.findNext(forward) },
        onFindClose = {
            webView?.clearMatches()
            findMatch = null
        },
        onToggleDesktop = { viewModel.setDesktop(!(tab?.desktop ?: false)) },
        onToggleAdBlock = { viewModel.setAdBlock(!adBlock) },
        onPopupsBlocked = { blocked -> state.url?.toHttpUrlOrNull()?.host?.let { viewModel.setPopupsBlocked(it, blocked) } },
        onAdsAllowed = { allowed -> state.url?.toHttpUrlOrNull()?.host?.let { viewModel.setAdsAllowed(it, allowed) } },
        onClearSiteData = {
            state.url?.let { url ->
                scope.launch {
                    viewModel.clearSiteData(url)
                    webView?.reload()
                    snackbarHostState.showSnackbar(resources.getString(R.string.browser_site_cleared))
                }
            }
        },
        onNewTab = { leaveTab { viewModel.newTab() } },
        onNewPrivateTab = { leaveTab { newPrivateTab() } },
        onReopenTab = { leaveTab { viewModel.reopen(select = true) } },
        // The page is pictured before it slides, for its card and for coming back to it.
        onSwipeStart = { leaveTab {} },
        // The page beside it has slid in as a picture: it stays over the real page until that has drawn.
        onSwipeToTab = { id ->
            val area = pageArea
            val target = viewModel.tab(id)
            if (area == null || target == null || zoom != null || target.isBlank || target.thumbnail == null) {
                viewModel.select(id)
            } else {
                zoom = TabZoom(id, target.thumbnail, target.thumbnailFill ?: Color.Transparent, area, ZoomKind.COVER)
            }
        },
        onPageArea = { pageArea = it },
    )

    // The WebView is attached once the tab has stopped sliding: attaching a page with a lot on it takes
    // many frames, and the slide would stutter. A picture of the page, taken as the tab was left, slides
    // in meanwhile (plain white when there is none), and fades away once the real page has drawn.
    var attachPage by remember { mutableStateOf(pageRunning) }
    LaunchedEffect(pageRunning) { if (pageRunning) attachPage = true }
    val entering = remember { !pageRunning }
    val snapshot = remember { if (entering) tab?.pageSnapshot else null }
    var showSnapshot by remember { mutableStateOf(entering) }
    LaunchedEffect(attachPage) {
        if (attachPage && showSnapshot) {
            delay(SNAPSHOT_HOLD_MS)
            showSnapshot = false
        }
    }
    // As the tab starts to leave, take the picture of the page for next time (the slide has hardly begun);
    // it is also the tab's picture in the switcher.
    LaunchedEffect(pageRunning) {
        val view = webView
        val window = activity?.window
        val leaving = tab
        if (!pageRunning && view != null && window != null && leaving != null && leaving.view === view) {
            PageSnapshot.capture(window, view, bottomChromePx) { picture ->
                leaving.pageSnapshot = picture
                picture?.let(leaving::pictured)
            }
        }
    }

    // The neighbours a sideways swipe on the bar goes to.
    val shownIndex = tabs.indexOfFirst { it.id == tab?.id }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
    if (tabsShown) {
        TabSwitcher(
            tabs = tabs,
            currentId = tab?.id,
            onSelect = ::hideTabs,
            onClose = { id -> viewModel.closeTab(id)?.let { offerBack(listOf(it), select = false) } },
            onNewTab = {
                tabsShown = false
                viewModel.newTab()
            },
            onCloseAll = {
                tabsShown = false
                offerBack(viewModel.closeAllTabs(), select = false)
            },
            onNewPrivateTab = ::newPrivateTab,
            onClosePrivate = { viewModel.closeAllTabs(onlyPrivate = true) },
            canReopen = canReopen,
            onReopen = { viewModel.reopen(select = false) },
            onBack = { hideTabs(tab?.id) },
            hiddenId = zoom?.takeIf { it.kind != ZoomKind.COVER }?.tabId,
            onPicturePlaced = { id, bounds -> cardPictures[id] = bounds },
            onPictureDisposed = { id -> cardPictures.remove(id) },
            modifier = Modifier.graphicsLayer {
                val z = zoom
                val shown = when (z?.kind) {
                    ZoomKind.OPENING -> z.progress.value
                    ZoomKind.CLOSING -> 1f - z.progress.value
                    else -> 1f
                }
                alpha = shown * switcherFade.value
            },
        )
    } else BrowserScreen(
        state = state.copy(
            history = history,
            bookmarks = bookmarks,
            bookmarked = state.url?.let(::historyKey)?.let { key -> bookmarks.any { it.url == key } } == true,
            desktop = tab?.desktop == true,
            adBlock = adBlock,
            adsBlocked = adsBlocked,
            popupsBlocked = state.url?.toHttpUrlOrNull()?.host?.lowercase()?.let { it in popupBlocked } == true,
            adsAllowed = state.url?.toHttpUrlOrNull()?.host?.lowercase()?.let { it in adsAllowed } == true,
            findMatch = findMatch,
            videos = videos,
            videoTitle = videoTitle ?: webView?.title?.let(VideoSources::cleanTitle),
            videosShown = videosShown,
            videoChecking = videoChecking,
            looking = looking,
            selection = selection,
            videosHave = videosHave,
            refused = refused,
            refusedShown = refusedShown,
            videoDetails = videoDetails,
            playback = playback,
            videosRefreshing = videosRefreshing,
            tabCount = tabs.size,
            tabId = tab?.id,
            private = tab?.private == true,
            badCertificate = state.url?.takeIf { it.startsWith("https://", ignoreCase = true) }?.toHttpUrlOrNull()?.host
                ?.let { (it to (tab?.private == true)) in certificateExceptions } == true,
            searchEngine = searchEngine,
            canReopen = canReopen,
            previousTab = if (shownIndex > 0) tabs[shownIndex - 1] else null,
            nextTab = if (shownIndex >= 0) tabs.getOrNull(shownIndex + 1) else null,
        ),
        actions = actions,
        pullProgress = { pullProgress.floatValue },
    ) { modifier ->
      Box(modifier) {
        val pageTab = tab
        if (attachPage && pageTab != null) key(pageTab.id, pageGeneration) { AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                val attached = viewModel.attachWebView(viewContext, screenToken, pageTab)
                // The page's requests go to its own tab's detector, from the network threads.
                val detector = pageTab.detector
                attached.view.apply {
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            // Redirects come through here only.
                            if (request.isForMainFrame) loadingHost.set(request.url.host)
                            return leaveForApp(pageTab, view, request)
                        }

                        // The proxy from Settings → Network (or the relay to it) asking for its sign-in gets it;
                        // website HTTP Basic/Digest auth prompts the user instead of failing silently.
                        override fun onReceivedHttpAuthRequest(view: WebView, handler: android.webkit.HttpAuthHandler, host: String, realm: String?) {
                            if (viewModel.handleProxyAuth(view, handler, host, realm)) return
                            // Only the page itself may ask: an embedded picture's sign-in window looks like the page's.
                            // Nor one that keeps asking after "Cancel".
                            if (!ofThePage(view, host) || (signInsRefused[host] ?: 0) >= MAX_SIGN_IN_ASKS) {
                                handler.cancel()
                                return
                            }
                            pendingAuth?.handler?.cancel()
                            pendingAuth = PendingHttpAuth(host, realm, handler)
                        }

                        /** Whether [host] is the site of the page shown, or of the one being loaded. */
                        private fun ofThePage(view: WebView, host: String): Boolean {
                            val mainHost = view.url?.toHttpUrlOrNull()?.host ?: return true
                            return host.equals(mainHost, ignoreCase = true) || host.equals(loadingHost.get(), ignoreCase = true)
                        }

                        @android.annotation.SuppressLint("WebViewClientOnReceivedSslError")
                        override fun onReceivedSslError(
                            view: WebView,
                            handler: android.webkit.SslErrorHandler,
                            error: android.net.http.SslError,
                        ) {
                            val failingHost = error.url?.toHttpUrlOrNull()?.host
                                ?: view.url?.toHttpUrlOrNull()?.host
                                ?: error.url.orEmpty()
                            // Subresource cert failures are rejected silently; main-frame errors prompt the user.
                            if (failingHost.isNotEmpty() && !ofThePage(view, failingHost)) {
                                handler.cancel()
                                return
                            }
                            pendingSsl?.handler?.cancel()
                            pendingSsl = PendingSslError(failingHost.ifEmpty { "site" }, sslErrorReason(error.primaryError), handler)
                        }

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            viewModel.refused(request)?.let { return it }
                            // The page's own requests, on a network thread: a video file asked for is one to offer.
                            // A new page's own request comes first, before the WebView says the page started.
                            if (request.isForMainFrame) {
                                detector.mainFrameRequested()
                                loadingHost.set(request.url.host)
                            }
                            // Ads and trackers first: nothing of theirs is loaded, or offered as a video.
                            val pageUrl = if (request.isForMainFrame) request.url.toString() else currentPage.get() ?: pageTab.url
                            if (viewModel.shouldBlockAd(request.url.toString(), pageUrl)) {
                                pageTab.adBlocked()
                                return if (request.isForMainFrame) {
                                    AdBlockPage.blockedPage(blockedTitle, blockedBody.format(request.url.host.orEmpty()))
                                } else {
                                    AdBlockPage.blockedPart()
                                }
                            }
                            if (request.method == "GET") {
                                pageTab.requested(
                                    request.url.toString(),
                                    request.requestHeaders["Referer"] ?: currentPage.get(),
                                    mediaLoad = VideoSources.isMediaLoad(request.requestHeaders),
                                )
                            }
                            return null
                        }

                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                            viewModel.clearProxyAuthAttempt(view)
                            findMatch = null
                            pageTab.newPage(url)
                            forgetFiles { it.tab === pageTab }
                            // A new page starts at its top, with the bars in view.
                            showNav()
                            state = state.copy(loading = true, progress = 0f)
                            refresh(view, pageTab)
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            state = state.copy(loading = false)
                            loadingHost.set(null)
                            refresh(view, pageTab)
                            view.url?.let { viewModel.visited(pageTab, it, view.title) }
                        }

                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            // While it loads, a page only settles on its own address.
                            pageTab.addressIs(url, loaded = state.loading)
                            refresh(view, pageTab)
                        }

                        /**
                         * The page's renderer crashed or the system ended it for memory. Unhandled, the
                         * WebView takes the whole app down with it, downloads included. The dead view is
                         * dropped and a new one loads the page again; the second time in a short while
                         * the tab is closed instead.
                         */
                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            // A view its tab already let go of: nothing to tell.
                            if (pageTab.view !== view) {
                                viewModel.renderGone(view)
                                return true
                            }
                            val reload = viewModel.renderGone(view)
                            fullscreen = null
                            if (reload) state = state.copy(loading = false, pullRefreshing = false)
                            pageGeneration++
                            val message = if (reload) R.string.browser_page_crashed else R.string.browser_page_crashed_closed
                            scope.launch { snackbarHostState.showSnackbar(resources.getString(message)) }
                            return true
                        }
                    }

                    setFindListener { active, count, done ->
                        if (done) findMatch = (if (count == 0) 0 else active + 1) to count
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) {
                            state = state.copy(loading = newProgress < 100, progress = newProgress / 100f)
                        }

                        override fun onReceivedTitle(view: WebView, title: String?) {
                            view.url?.let { viewModel.visited(pageTab, it, title) }
                            pageTab.pageNavigated(view.url, title)
                        }

                        /**
                         * A link with `target="_blank"` or `window.open` on a tap: a new tab, after this
                         * one, which the page fills. It keeps this page as its opener, so a sign-in window
                         * can answer it, and Back or the window closing itself comes back here. A page
                         * doesn't open windows by itself: without a tap, nothing opens.
                         */
                        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                            val host = activity ?: return false
                            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                            // The user said no new windows from this site (Site settings).
                            val site = view.url?.toHttpUrlOrNull()?.host
                            if (!isUserGesture && !pageTab.windowAllowed) {
                                if (site == null || site !in popupBlocked) offerWindow(pageTab)
                                return false
                            }
                            pageTab.windowAllowed = false
                            if (site != null && site in popupBlocked) {
                                scope.launch {
                                    val result = snackbarHostState.showSnackbar(
                                        resources.getString(R.string.browser_popup_blocked, site),
                                        actionLabel = resources.getString(R.string.browser_popup_allow),
                                        duration = SnackbarDuration.Short,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) viewModel.setPopupsBlocked(site, false)
                                }
                                return false
                            }
                            val window = viewModel.openWindow(host, pageTab)
                            val windowView = window.view ?: return false
                            // The window's link may be a file or another app's (a download button, a mailto:
                            // link): it can get there before the screen shows the window, so it is ready now.
                            windowView.webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                    leaveForApp(window, view, request)

                                override fun onReceivedHttpAuthRequest(view: WebView, handler: android.webkit.HttpAuthHandler, host: String, realm: String?) {
                                    if (!viewModel.handleProxyAuth(view, handler, host, realm)) {
                                        super.onReceivedHttpAuthRequest(view, handler, host, realm)
                                    }
                                }

                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                    viewModel.refused(request)?.let { return it }
                                    if (request.isForMainFrame) window.detector.mainFrameRequested()
                                    val pageUrl = if (request.isForMainFrame) request.url.toString() else window.url ?: pageTab.url
                                    if (viewModel.shouldBlockAd(request.url.toString(), pageUrl)) {
                                        window.adBlocked()
                                        return if (request.isForMainFrame) {
                                            AdBlockPage.blockedPage(blockedTitle, blockedBody.format(request.url.host.orEmpty()))
                                        } else {
                                            AdBlockPage.blockedPart()
                                        }
                                    }
                                    if (request.method == "GET") {
                                        window.requested(
                                            request.url.toString(),
                                            request.requestHeaders["Referer"] ?: window.url ?: pageTab.url,
                                            mediaLoad = VideoSources.isMediaLoad(request.requestHeaders),
                                        )
                                    }
                                    return null
                                }

                                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                    viewModel.renderGone(view)
                                    return true
                                }
                            }
                            windowView.setDownloadListener { url, _, disposition, mime, _ -> startDownload(window, windowView, url, mime, disposition) }
                            transport.webView = windowView
                            resultMsg.sendToTarget()
                            leaveTab { viewModel.select(window) }
                            return true
                        }

                        /** A page closed its own window (`window.close()`): its tab goes, back to the page that opened it. */
                        override fun onCloseWindow(window: WebView) {
                            viewModel.closeTabOf(window)
                        }

                        override fun onShowFileChooser(
                            view: WebView,
                            callback: ValueCallback<Array<Uri>>,
                            params: FileChooserParams,
                        ): Boolean {
                            fileCallback?.onReceiveValue(null)
                            fileCallback = callback
                            return try {
                                picker.launch(params.createIntent())
                                true
                            } catch (e: Exception) {
                                fileCallback = null
                                // Returning false lets WebView handle cancellation itself (avoiding double onReceiveValue).
                                false
                            }
                        }

                        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                            fullscreen?.callback?.onCustomViewHidden()
                            fullscreen = FullscreenVideo(view, callback)
                        }

                        override fun onHideCustomView() {
                            fullscreen = null
                        }
                    }

                    // Pulling the page down at its top reloads it (see PullToRefresh). The page itself says
                    // when a drag went past its top unused: that, and only that, starts a pull.
                    val pullThreshold = with(density) { PULL_THRESHOLD.toPx() }
                    var pullReady = false
                    val pullToRefresh = PullToRefresh(
                        thresholdPx = pullThreshold,
                        onPull = { distance ->
                            val ready = distance >= pullThreshold
                            if (ready && !pullReady) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            pullReady = ready
                            pullProgress.floatValue = distance / pullThreshold
                        },
                        onRefresh = {
                            state = state.copy(pullRefreshing = true)
                            reload()
                        },
                    )
                    (this as? PageWebView)?.onTopOverscroll = { pullToRefresh.onTopOverscroll() }

                    // The bars follow the finger, also on a page with nothing to scroll (see PageDrag).
                    var lastTouch = 0L
                    val drag = PageDrag { dy -> onPageScrolled(dy) }
                    // Only watches the touches (returns false): the page still gets every one, clicks included.
                    setOnTouchListener { v, event ->
                        lastTouch = event.eventTime
                        drag.onTouch(
                            moving = event.actionMasked == MotionEvent.ACTION_MOVE,
                            pointerCount = event.pointerCount,
                            x = event.rawX,
                            y = event.rawY,
                            over = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL,
                        )
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> pullToRefresh.onDown(event.rawY, event.rawX, pageAtTop = v.scrollY <= 0)
                            MotionEvent.ACTION_MOVE -> pullToRefresh.onMove(event.pointerCount, event.rawY, event.rawX)
                            MotionEvent.ACTION_UP -> pullToRefresh.onUp()
                            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> pullToRefresh.cancel()
                        }
                        false
                    }
                    // The page's own scrolling counts too, but only soon after a touch (its fling): a page put
                    // back in its place, or one that scrolls itself, leaves the bars be.
                    setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                        if (SystemClock.uptimeMillis() - lastTouch < FLING_MS) drag.onPageScrolled((oldScrollY - scrollY).toFloat())
                    }

                    setDownloadListener { url, _, disposition, mime, _ -> startDownload(pageTab, this, url, mime, disposition) }

                    setOnLongClickListener {
                        val hit = hitTestResult
                        when (hit.type) {
                            WebView.HitTestResult.SRC_ANCHOR_TYPE ->
                                pressedLink(hit.extra)?.let { linkMenu = PressedOnPage(link = it, image = null) } != null
                            WebView.HitTestResult.IMAGE_TYPE ->
                                pressedImage(hit.extra)?.let { linkMenu = PressedOnPage(link = null, image = it) } != null
                            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                                // The extra is the image; the link around it comes asynchronously.
                                val image = pressedImage(hit.extra)
                                val message = Handler(Looper.getMainLooper()) { reply ->
                                    val link = pressedLink(reply.data.getString("url"))
                                    if (link != null || image != null) linkMenu = PressedOnPage(link, image)
                                    true
                                }.obtainMessage()
                                requestFocusNodeHref(message)
                                true
                            }
                            else -> false
                        }
                    }

                    // A page already in the WebView is just shown again; a new one loads once proxy override is ready.
                    if (attached.fresh) {
                        pageTab.url?.let { targetUrl ->
                            if (viewModel.browserProxyApplied.value.ready) {
                                loadUrl(targetUrl)
                            } else {
                                scope.launch {
                                    viewModel.browserProxyApplied.first { it.ready }
                                    if (pageTab.view === this@apply && this@apply.url == null) {
                                        loadUrl(targetUrl)
                                    }
                                }
                            }
                        }
                    }
                    webView = this
                    refresh(this, pageTab)
                    // Another tab's page may be loading, or done.
                    pullProgress.floatValue = 0f
                    state = state.copy(loading = progress < 100 && url != null, progress = progress / 100f, pull = 0f, pullRefreshing = false)
                }
            },
            onRelease = { view ->
                // Kept, page and all, for when the tab comes back, unless the site was closed. A view
                // given up after its renderer went away may leave after its replacement has come.
                if (webView === view) webView = null
                fullscreen?.callback?.onCustomViewHidden()
                fullscreen = null
                viewModel.releaseWebView(view, screenToken)
            },
        ) }
        AnimatedVisibility(visible = showSnapshot && snapshot != null, enter = EnterTransition.None, exit = fadeOut(tween(SNAPSHOT_FADE_MS))) {
            Box(Modifier.fillMaxSize().background(snapshot?.fill ?: MaterialTheme.colorScheme.surface).clearAndSetSemantics {}) {
                snapshot?.let {
                    Image(
                        bitmap = it.image,
                        contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        alignment = Alignment.TopStart,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
      }
    }
    zoom?.let { ZoomedPage(it, cardPictures[it.tabId], origin) }
    }

    linkMenu?.let { pressed ->
        LinkMenu(
            pressed = pressed,
            onOpenInNewTab = { link ->
                linkMenu = null
                openInNewTab(link)
            },
            onOpenInPrivateTab = if (viewModel.privateTabs && tab?.private != true) {
                { link ->
                    linkMenu = null
                    openInNewTab(link, private = true)
                }
            } else {
                null
            },
            onDownload = { link ->
                linkMenu = null
                // As if the page had started it: its page is the referrer, and a torrent file opens as one.
                val view = webView
                val pageTab = tab
                if (view != null && pageTab != null) startDownload(pageTab, view, link) else currentOnDownload(link, sessionFor(null))
            },
            onAddTorrent = { link ->
                linkMenu = null
                currentOnTorrent(link)
            },
            onCopy = { link ->
                linkMenu = null
                scope.launch { clipboard.copyText(link, snackbarHostState, resources.getString(R.string.link_copied)) }
            },
            onDismiss = { linkMenu = null },
        )
    }

    pendingSsl?.let { ssl ->
        SslErrorDialog(
            host = ssl.host,
            reason = stringResource(ssl.reason),
            onGoBack = {
                pendingSsl = null
                ssl.handler.cancel()
            },
            onContinue = {
                pendingSsl = null
                viewModel.acceptCertificate(ssl.host, tab?.private == true)
                ssl.handler.proceed()
            },
        )
    }

    pendingAuth?.let { auth ->
        HttpAuthDialog(
            host = auth.host,
            realm = auth.realm,
            onSignIn = { user, pass ->
                pendingAuth = null
                auth.handler.proceed(user, pass)
            },
            onCancel = {
                pendingAuth = null
                signInsRefused.merge(auth.host, 1, Int::plus)
                auth.handler.cancel()
            },
        )
    }

    pageFiles.firstOrNull()?.let { offered ->
        key(offered) {
            SavePageFileDialog(
                file = offered.file,
                site = offered.page?.toHttpUrlOrNull()?.host,
                onSave = { name ->
                    pageFiles = pageFiles - offered
                    withPermissions { viewModel.savePageFile(offered.file, name, offered.page) }
                },
                onDismiss = {
                    offered.tab.files.declined(SystemClock.elapsedRealtime())
                    // A second no: none of this page's others either.
                    forgetFiles { it === offered || (offered.tab.files.refused && it.tab === offered.tab) }
                },
            )
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.savingFile.collectLatest { name ->
            if (name != null) snackbarHostState.showSnackbar(resources.getString(R.string.browser_file_saving, name), duration = SnackbarDuration.Indefinite)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.savedFiles.collect { (name, saved) ->
            snackbarHostState.showSnackbar(resources.getString(if (saved) R.string.browser_file_saved else R.string.browser_file_failed, name))
        }
    }

    filing?.let { url ->
        MoveBookmarkDialog(
            current = bookmarks.firstOrNull { it.url == url }?.folder,
            folders = remember(bookmarks) { foldersOf(bookmarks) },
            onMove = {
                filing = null
                viewModel.moveBookmark(url, it)
            },
            onDismiss = { filing = null },
        )
    }

    if (confirmClear) {
        ClearDataDialog(
            onClear = { history, site ->
                confirmClear = false
                scope.launch {
                    if (history) viewModel.clearHistory()
                    if (site) viewModel.clearAllSiteData()
                    val done = when {
                        history && site -> R.string.browser_cleared
                        history -> R.string.browser_cleared_history
                        else -> R.string.browser_cleared_site
                    }
                    snackbarHostState.showSnackbar(resources.getString(done))
                }
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/** Leaves the app's screen out of the recent apps' pictures ([hide]); before Android 13 that also stops screenshots. */
private fun Activity.hideFromRecents(hide: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        setRecentsScreenshotEnabled(!hide)
    } else if (hide) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

/** A file [tab]'s page at [page] made and wants saved. */
private class OfferedFile(val file: PageFile, val tab: BrowserTab, val page: String?)

/** How many of them wait for an answer at most. */
private const val MAX_OFFERED_FILES = 10

/** A site whose sign-in was cancelled this often isn't asked for again until the page is reloaded. */
private const val MAX_SIGN_IN_ASKS = 2

private class PendingSslError(val host: String, @param:androidx.annotation.StringRes val reason: Int, val handler: android.webkit.SslErrorHandler)
private class PendingHttpAuth(val host: String, val realm: String?, val handler: android.webkit.HttpAuthHandler)

@androidx.annotation.StringRes
private fun sslErrorReason(primaryError: Int): Int = when (primaryError) {
    android.net.http.SslError.SSL_EXPIRED -> R.string.ssl_expired
    android.net.http.SslError.SSL_IDMISMATCH -> R.string.ssl_other_site
    android.net.http.SslError.SSL_UNTRUSTED -> R.string.ssl_untrusted
    android.net.http.SslError.SSL_NOTYETVALID -> R.string.ssl_not_yet_valid
    android.net.http.SslError.SSL_DATE_INVALID -> R.string.ssl_invalid_date
    else -> R.string.ssl_invalid
}

/** The start screen (no tab) has blocked nothing. */
private val NoneBlocked = kotlinx.coroutines.flow.MutableStateFlow(0)

/** What the screen shows of the start screen's (no tab's) videos: none. */
private val NoVideos = MutableStateFlow(emptyList<PageVideo>())
private val NoTitle = MutableStateFlow<String?>(null)
private val NoDetails = MutableStateFlow(emptyMap<String, VideoDetails>())
private val NoPlayback = MutableStateFlow(Playback())
/** The ticks survive a turned phone; what is starting is the view model's. */
private val TickedSaver = Saver<VideoSelection?, List<String>>(
    save = { it?.let { now -> listOf(now.maxHeight?.toString().orEmpty()) + now.ids } ?: emptyList() },
    restore = { all -> all.firstOrNull()?.let { VideoSelection(ids = all.drop(1).toSet(), maxHeight = it.toIntOrNull()) } },
)
private val NotRefused = MutableStateFlow<StreamRefusal?>(null)
private val NotRefreshing = MutableStateFlow(false)

/** A video the page is showing full screen: its view, and how to tell the page when it's over. */
private class FullscreenVideo(val view: View, val callback: WebChromeClient.CustomViewCallback)

private const val VIDEO_SCAN_MS = 2_000L

/** How long a video is read before the round button shows it. */
private const val CHECKING_SHOWN_AFTER_MS = 400L

/** How long a press waits for a video that is still being read. */
private const val AWAITED_MS = 10_000L

/** How long the round button turns, at least, when it looks for videos again. */
private const val LOOKING_SHOWN_MS = 1_000L

/** How many windows and other apps a page wants by itself the user hears of, and how long a window's address may take to be known. */
private const val MAX_WISHES_TOLD = 3
private const val WINDOW_ADDRESS_MS = 200L

/** How long a refresh of the list waits for the page to say what its player shows. */
private const val SCAN_ANSWER_MS = 600L

/** ...and when only the round button was pressed, which needs nothing but which video is playing. */
private const val BUTTON_ANSWER_MS = 250L

/** How long the picture of the page stays over the real one after it is attached, for the page to have drawn. */
private const val SNAPSHOT_HOLD_MS = 350L
private const val SNAPSHOT_FADE_MS = 150

/** How far the indicator has to be pulled (the finger travels twice as far) to reload on letting go. */
private val PULL_THRESHOLD = 72.dp

/** The indicator stays at least this long, so a page that reloads from cache doesn't make it flash. */
private const val PULL_MIN_SHOWN_MS = 700L

/** And gives up waiting for the page after this long. */
private const val PULL_MAX_SHOWN_MS = 20_000L

/** How long after the last touch a scroll still counts as the user's (a fling carries on). */
private const val FLING_MS = 1_500L

/** A long-pressed link the menu can offer: a web page's or a magnet link. */
private fun pressedLink(link: String?): String? =
    link?.takeIf { Links.normalize(it) != null || MagnetLinks.isMagnet(it) }

/** A long-pressed image the menu can offer: one with a web address (not one inside the page). */
private fun pressedImage(image: String?): String? = image?.takeIf { Links.normalize(it) != null }
