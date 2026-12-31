package com.tailrace.app.ui.browser

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.data.repository.historyKey
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.ui.components.LocalBottomChromePadding
import com.tailrace.app.ui.components.LocalMainNavScroll
import com.tailrace.app.ui.components.LocalShowMainNav
import com.tailrace.app.ui.components.rememberHaptics
import com.tailrace.app.ui.newdownload.rememberStartPermissionGate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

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
 *
 * This puts the parts together: [BrowserControls] is what the screen asks for, [PageState] what it shows
 * of a page, [PageVideoButton] the round button, [PageLinks] the links that are no page, [PagePrompts]
 * what a page has the user asked, [SwitcherState] the tab switcher.
 */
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
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val clipboard = LocalClipboard.current
    val currentResources = rememberUpdatedState(LocalResources.current)
    val resources = remember { { currentResources.value } }
    val currentOnDownload by rememberUpdatedState(onDownload)
    val currentOnTorrent by rememberUpdatedState(onTorrent)
    val currentOnShowDownloads by rememberUpdatedState(onShowDownloads)
    // Scrolling the page slides the address box and the floating navigation away, or back.
    val onPageScrolled = LocalMainNavScroll.current
    val showNav by rememberUpdatedState(LocalShowMainNav.current)
    // What a picture of the page leaves out: the floating navigation over its end.
    val bottomChromePx by rememberUpdatedState(
        with(LocalDensity.current) { (LocalBottomChromePadding.current + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()).roundToPx() },
    )

    // The tab on screen (null: the start screen). What the screen shows of a page belongs to its tab.
    val tab by viewModel.current.collectAsStateWithLifecycle()
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val tabKey = tab?.id
    // A new tab with nothing loaded yet is the start screen; once it has an address it is a page, and
    // what the screen shows of it starts again from there (it never goes back to being new).
    val page = remember(tabKey, tab?.isBlank == true) { PageState(tab) }

    val tabsShown = rememberSaveable { mutableStateOf(false) }
    val clearing = rememberSaveable { mutableStateOf(false) }
    val filing = rememberSaveable { mutableStateOf<String?>(null) }
    val switcher = remember(viewModel) { SwitcherState(viewModel, scope, tabsShown) }
    val prompts = remember { PagePrompts() }
    val wholeScreen = remember { WholeScreen() }
    val uploads = rememberPageUploads()
    val controls = remember(viewModel, activity, context, clipboard, snackbarHostState) {
        BrowserControls(
            viewModel, activity, context, clipboard, scope, snackbarHostState, resources, switcher, prompts,
            onTorrent = { currentOnTorrent(it) }, showNav = { showNav() }, bottomChromePx = { bottomChromePx }, clearing, filing,
        ).also { made ->
            made.links = PageLinks(
                viewModel, context, scope, snackbarHostState, resources,
                onDownload = { link, session -> currentOnDownload(link, session) }, onTorrent = { currentOnTorrent(it) },
                page = { made.page }, leaveTab = { then -> made.leaveTab { then() } },
            )
        }
    }
    val videosShown = rememberVideoListShown(tabKey)
    val refusedShown = rememberSaveable(tabKey) { mutableStateOf(false) }
    val ticked = rememberTickedVideos(tabKey)
    val videoButton = remember(controls, tabKey) {
        PageVideoButton(
            tab, viewModel, view = { controls.view }, scope, snackbarHostState, resources, haptics,
            onDownload = { link, session -> currentOnDownload(link, session) }, videosShown, refusedShown, ticked,
        )
    }
    controls.page = page
    controls.videos = videoButton
    val links = controls.links
    val webView = controls.view

    DisposableEffect(prompts, tabKey) {
        prompts.showing(tabKey)
        onDispose { prompts.showing(null) }
    }
    LaunchedEffect(tabs) { links.forgetFiles { viewModel.tab(it.tab.id) == null } }
    // What was pressed on a page is no concern of another one.
    var pressed by remember(tabKey) { mutableStateOf<PressedOnPage?>(null) }
    LaunchedEffect(webView, pageRunning) { webView?.let { viewModel.setRunning(it, pageRunning) } }

    // A reload started by pulling shows its indicator until the page has loaded (and a moment at least).
    LaunchedEffect(page, page.pullRefreshing) {
        if (!page.pullRefreshing) return@LaunchedEffect
        delay(PULL_MIN_SHOWN_MS)
        withTimeoutOrNull(PULL_MAX_SHOWN_MS) { snapshotFlow { page.loading }.first { !it } }
        page.pullRefreshing = false
    }

    LaunchedEffect(openPage) {
        if (openPage == null) return@LaunchedEffect
        switcher.shown = false
        controls.leaveTab { viewModel.openTab(openPage, select = true, private = openPrivate) }
        onPageOpened()
    }
    LaunchedEffect(switcher.zoom) { switcher.play() }

    // A private page is left out of the recent apps' picture of this one.
    val hidden = tab?.private == true || (switcher.shown && tabs.any { it.private })
    DisposableEffect(activity, hidden) {
        if (hidden) activity?.hideFromRecents(true)
        onDispose { if (hidden) activity?.hideFromRecents(false) }
    }

    BackHandler(enabled = page.url != null && !switcher.shown) { controls.back() }
    BackHandler(enabled = switcher.shown) { switcher.close(tab?.id) }
    WholeScreenVideo(wholeScreen, activity)

    // A hidden page stops its scripts and media; a paused app's page too.
    LifecycleResumeEffect(webView) {
        webView?.onResume()
        webView?.let { viewModel.runTimers(it, true) }
        onPauseOrDispose {
            webView?.onPause()
            webView?.let { viewModel.runTimers(it, false) }
        }
    }

    val startSettings by viewModel.startSettings.collectAsStateWithLifecycle()
    // Android 8 to 10 let the app write in Download only when the user allowed it.
    val withPermissions by rememberUpdatedState(
        rememberStartPermissionGate(
            folder = startSettings?.first.orEmpty(),
            notificationPromptShown = startSettings?.second ?: true,
            onNotificationPromptShown = viewModel::markNotificationPromptShown,
        ),
    )
    StartedVideosEffect(viewModel, button = { controls.videos }, haptics, snackbarHostState, resources, onShowDownloads = { currentOnShowDownloads() })

    // The WebView is attached once the tab has stopped sliding: attaching a page with a lot on it takes
    // many frames, and the slide would stutter. A picture of the page, taken as the tab was left, slides
    // in meanwhile (plain white when there is none), and fades away once the real page has drawn.
    var attachPage by remember { mutableStateOf(pageRunning) }
    LaunchedEffect(pageRunning) { if (pageRunning) attachPage = true }
    val entering = remember { !pageRunning }
    var snapshot by remember { mutableStateOf(if (entering) tab?.pageSnapshot else null) }
    var showSnapshot by remember { mutableStateOf(entering) }
    LaunchedEffect(attachPage) {
        if (attachPage && showSnapshot) {
            val arrived = tab
            delay(SNAPSHOT_HOLD_MS)
            showSnapshot = false
            // Seen for the last time: the size of the screen, it is the biggest thing the Browser keeps.
            delay(SNAPSHOT_FADE_MS + SNAPSHOT_FADE_SPARE_MS)
            if (arrived != null && arrived.pageSnapshot === snapshot) arrived.pageSnapshot = null
            snapshot = null
        }
    }
    // As the tab starts to leave, take the picture of the page for next time (the slide has hardly begun);
    // it is also the tab's picture in the switcher.
    LaunchedEffect(pageRunning) {
        val leaving = tab
        if (!pageRunning && leaving != null) controls.leaveTab { picture -> if (picture != null) leaving.pageSnapshot = picture }
    }
    // Names this screen when it takes the WebView from the view model (and gives it back).
    val screenToken = remember { Any() }
    // A new one is built after the page's renderer is gone.
    var pageGeneration by remember { mutableIntStateOf(0) }

    Box(Modifier.fillMaxSize().onGloballyPositioned { switcher.origin = it.positionInWindow() }) {
        val canReopen by viewModel.canReopen.collectAsStateWithLifecycle()
        if (switcher.shown) {
            TabSwitcher(
                tabs = tabs,
                currentId = tab?.id,
                onSelect = switcher::close,
                onClose = { controls.closeTab(it, select = false) },
                onNewTab = controls::newTab,
                onCloseAll = controls::closeAllTabs,
                onNewPrivateTab = controls::newPrivateTab,
                onClosePrivate = controls::closePrivateTabs,
                canReopen = canReopen,
                onReopen = { viewModel.reopen(select = false) },
                onBack = { switcher.close(tab?.id) },
                hiddenId = switcher.zoom?.takeIf { it.kind != ZoomKind.COVER }?.tabId,
                onPicturePlaced = { id, bounds -> switcher.cards[id] = bounds },
                onPictureDisposed = { id -> switcher.cards.remove(id) },
                modifier = Modifier.graphicsLayer { alpha = switcher.alpha },
            )
        } else {
            val adsBlocked = (tab?.adsBlocked ?: NoneBlocked).collectAsStateWithLifecycle()
            BrowserScreen(
                state = browserUiState(viewModel, tab, tabs, page, videoButton, webView.takeIf { pageRunning }, canReopen),
                actions = remember(controls) { controls.actions(allowed = { start -> withPermissions(start) }) },
                pullProgress = { page.pull },
                loadProgress = { page.progress },
                adsBlocked = { adsBlocked.value },
            ) { modifier ->
                Box(modifier) {
                    val shown = tab
                    if (attachPage && shown != null) {
                        key(shown.id, pageGeneration) {
                            PageView(
                                tab = shown,
                                page = page,
                                viewModel = viewModel,
                                screenToken = screenToken,
                                setUp = { view ->
                                    view.webViewClient = ShownPageClient(
                                        shown, page, viewModel, links, prompts,
                                        // A new page starts at its top, with the bars in view.
                                        onStarted = { showNav() },
                                        onGone = { reload ->
                                            wholeScreen.gone()
                                            pageGeneration++
                                            links.say(if (reload) R.string.browser_page_crashed else R.string.browser_page_crashed_closed)
                                        },
                                    )
                                    view.webChromeClient = PageChrome(activity, shown, page, viewModel, links, uploads, wholeScreen) { window ->
                                        controls.leaveTab { viewModel.select(window) }
                                    }
                                    view.setDownloadListener { url, _, disposition, mime, _ -> links.startDownload(shown, view, url, mime, disposition) }
                                },
                                onPressed = { pressed = it },
                                onScrolled = onPageScrolled,
                                onAttached = { controls.view = it },
                                onReleased = { view ->
                                    // A view given up after its renderer went away may leave after its replacement has come.
                                    if (controls.view === view) controls.view = null
                                    wholeScreen.leave()
                                    wholeScreen.gone()
                                },
                            )
                        }
                    }
                    AnimatedVisibility(visible = showSnapshot && snapshot != null, enter = EnterTransition.None, exit = fadeOut(tween(SNAPSHOT_FADE_MS))) {
                        PagePicture(snapshot)
                    }
                }
            }
        }
        switcher.zoom?.let { ZoomedPage(it, switcher.cards[it.tabId], switcher.origin) }
    }

    pressed?.let { on ->
        val shown = tab
        fun pick(action: (String) -> Unit): (String) -> Unit = { link ->
            pressed = null
            action(link)
        }
        LinkMenu(
            pressed = on,
            onOpenInNewTab = pick { controls.openInNewTab(it) },
            onOpenInPrivateTab = if (viewModel.privateTabs && shown?.private != true) pick { controls.openInNewTab(it, private = true) } else null,
            onDownload = pick { link ->
                // As if the page had started it: its page is the referrer, and a torrent file opens as one.
                val view = controls.view
                if (view != null && shown != null) links.startDownload(shown, view, link) else currentOnDownload(link, viewModel.session(null))
            },
            onAddTorrent = pick { currentOnTorrent(it) },
            onCopy = pick(controls::copy),
            onDismiss = { pressed = null },
        )
    }

    prompts.certificate?.let { ssl ->
        SslErrorDialog(host = ssl.host, reason = stringResource(ssl.reason), onGoBack = { prompts.answer(trust = false) }, onContinue = { prompts.answer(trust = true) })
    }
    prompts.signIn?.let { asked ->
        key(asked) { HttpAuthDialog(asked.host, asked.realm, secure = asked.secure, onSignIn = prompts::signIn, onCancel = prompts::refuseSignIn) }
    }
    // Asked over the page that made it only: over another tab, or the switcher, it would look like theirs.
    links.files.firstOrNull { it.tab === tab }?.takeIf { !switcher.shown }?.let { offered ->
        key(offered) {
            SavePageFileDialog(
                file = offered.file,
                site = offered.page?.toHttpUrlOrNull()?.host,
                onSave = { name ->
                    links.saving(offered)
                    // Which page a private tab showed isn't written down with the download.
                    withPermissions { viewModel.savePageFile(offered.file, name, offered.page.takeUnless { offered.tab.private }) }
                },
                onDismiss = { links.declined(offered) },
            )
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.savingFile.collectLatest { name ->
            if (name != null) snackbarHostState.showSnackbar(resources().getString(R.string.browser_file_saving, name), duration = SnackbarDuration.Indefinite)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.savedFiles.collect { (name, saved) ->
            snackbarHostState.showSnackbar(resources().getString(if (saved) R.string.browser_file_saved else R.string.browser_file_failed, name))
        }
    }
    controls.filing?.let { url ->
        val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
        MoveBookmarkDialog(
            current = bookmarks.firstOrNull { it.url == url }?.folder,
            folders = remember(bookmarks) { foldersOf(bookmarks) },
            onMove = {
                controls.filing = null
                viewModel.moveBookmark(url, it)
            },
            onDismiss = { controls.filing = null },
        )
    }
    if (controls.clearing) ClearDataDialog(onClear = controls::clear, onDismiss = { controls.clearing = false })
}

/** All the screen shows but what changes many times a second, which it reads by itself. */
@Composable
private fun browserUiState(
    viewModel: BrowserViewModel,
    tab: BrowserTab?,
    tabs: List<TabInfo>,
    page: PageState,
    button: PageVideoButton,
    /** The page shown, while it runs. */
    running: WebView?,
    canReopen: Boolean,
): BrowserUiState {
    val history by viewModel.historyEntries.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val popupBlocked by viewModel.popupBlocked.collectAsStateWithLifecycle()
    val adsAllowed by viewModel.adsAllowed.collectAsStateWithLifecycle()
    val searchEngine by viewModel.searchEngine.collectAsStateWithLifecycle()
    val adBlock by viewModel.adBlock.collectAsStateWithLifecycle()
    val certificateExceptions by viewModel.certificateExceptions.collectAsStateWithLifecycle()

    val videos by (tab?.pageVideos ?: NoVideos).collectAsStateWithLifecycle()
    val videoTitle by (tab?.videoTitle ?: NoTitle).collectAsStateWithLifecycle()
    val videoDetails by (tab?.videoDetails ?: NoDetails).collectAsStateWithLifecycle()
    val playback by (tab?.playback ?: NoPlayback).collectAsStateWithLifecycle()
    val refreshing by (tab?.refreshing ?: NotRefreshing).collectAsStateWithLifecycle()
    val refused by (tab?.refused ?: NotRefused).collectAsStateWithLifecycle()
    val starting by viewModel.startingVideos.collectAsStateWithLifecycle()
    val have by remember(tab, button.listShown) { tab?.takeIf { button.listShown }?.let(viewModel::alreadyHere) ?: flowOf(emptySet()) }
        .collectAsStateWithLifecycle(emptySet())
    PageVideoButtonEffects(button, videos, refused != null, refreshing, running)

    val url = page.url
    val site = remember(url) { url?.toHttpUrlOrNull() }
    // The neighbours a sideways swipe on the bar goes to.
    val index = tabs.indexOfFirst { it.id == tab?.id }
    val info = tabs.getOrNull(index)
    val private = tab?.private == true
    return BrowserUiState(
        url = url,
        title = info?.title,
        loading = page.loading,
        canGoBack = page.canGoBack,
        canGoForward = page.canGoForward,
        failure = page.failure,
        history = history,
        videos = videos,
        videoTitle = videoTitle ?: info?.title?.let(VideoSources::cleanTitle),
        videosShown = button.listShown,
        selection = button.ticked?.let { it.copy(ids = it.ids.filterTo(HashSet()) { id -> videos.any { v -> v.id == id } }, starting = starting != null) },
        videosHave = have,
        videoChecking = button.checking,
        looking = button.looking,
        refused = refused,
        refusedShown = button.refusedShown,
        videoDetails = videoDetails,
        playback = playback,
        videosRefreshing = refreshing,
        bookmarks = bookmarks,
        bookmarked = remember(url, bookmarks) { url?.let(::historyKey)?.let { key -> bookmarks.any { it.url == key } } == true },
        desktop = tab?.desktop == true,
        adBlock = adBlock,
        popupsBlocked = site != null && site.host in popupBlocked,
        adsAllowed = site != null && site.host in adsAllowed,
        findMatch = page.findMatch,
        pullRefreshing = page.pullRefreshing,
        tabCount = tabs.size,
        tabId = tab?.id,
        previousTab = tabs.getOrNull(index - 1),
        nextTab = if (index >= 0) tabs.getOrNull(index + 1) else null,
        private = private,
        privateCount = tabs.count { it.private },
        badCertificate = site != null && site.isHttps && (site.host to private) in certificateExceptions,
        canReopen = canReopen,
        searchEngine = searchEngine,
    )
}

/** The page as it was left, in its place until the real one has drawn. */
@Composable
private fun PagePicture(snapshot: PageSnapshot?) {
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

/** What the start screen (no tab) shows of a page's videos and ads: none. */
private val NoneBlocked = MutableStateFlow(0)
private val NoVideos = MutableStateFlow(emptyList<PageVideo>())
private val NoTitle = MutableStateFlow<String?>(null)
private val NoDetails = MutableStateFlow(emptyMap<String, VideoDetails>())
private val NoPlayback = MutableStateFlow(Playback())
private val NotRefused = MutableStateFlow<StreamRefusal?>(null)
private val NotRefreshing = MutableStateFlow(false)

/** How long the picture of the page stays over the real one after it is attached, for the page to have drawn. */
internal const val SNAPSHOT_HOLD_MS = 350L
internal const val SNAPSHOT_FADE_MS = 150

/** The fade ends with a frame, not with the clock: the picture stays until it surely has. */
private const val SNAPSHOT_FADE_SPARE_MS = 100L

/** The indicator stays at least this long, so a page that reloads from cache doesn't make it flash. */
private const val PULL_MIN_SHOWN_MS = 700L

/** And gives up waiting for the page after this long. */
private const val PULL_MAX_SHOWN_MS = 20_000L
