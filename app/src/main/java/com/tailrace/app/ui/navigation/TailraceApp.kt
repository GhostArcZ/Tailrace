package com.tailrace.app.ui.navigation

import com.tailrace.app.ui.components.LocalScreenColor
import com.tailrace.app.ui.components.ScreenColorState
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateColorAsState
import androidx.core.view.WindowCompat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.tailrace.app.R
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.ui.components.AppSnackbar
import com.tailrace.app.ui.components.CancelDownloadDialog
import com.tailrace.app.ui.components.FloatingNavBar
import com.tailrace.app.ui.components.LocalBottomChromePadding
import com.tailrace.app.ui.components.LocalMainNavHidden
import com.tailrace.app.ui.components.LocalMainNavScroll
import com.tailrace.app.ui.components.LocalNavFab
import com.tailrace.app.ui.components.LocalNavScrim
import com.tailrace.app.ui.components.LocalShowMainNav
import com.tailrace.app.ui.components.MainNavRail
import com.tailrace.app.ui.components.NavDestination
import com.tailrace.app.ui.components.NavFabState
import com.tailrace.app.ui.components.NavScrimState
import com.tailrace.app.ui.components.StartedSnackbar
import com.tailrace.app.ui.components.StartedVisuals
import com.tailrace.app.ui.components.currentWindowLayout
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.components.rememberHaptics
import com.tailrace.app.ui.components.rememberHideOnScrollState
import com.tailrace.app.ui.newdownload.BatchDownloadSheet
import com.tailrace.app.ui.newdownload.NewDownloadSheet
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.MotionTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.torrent.AddTorrentSheet
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * App root: navigation, the New download sheet, and the main nav. Phones get the floating pill
 * and FAB (hidden on scroll); medium and wider windows get a rail; expanded windows show
 * Downloads and Details side by side.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun TailraceApp(
    sharedLink: String?,
    onSharedLinkConsumed: () -> Unit,
    /** It was shared, not a link that something opened: Settings may let it start by itself. */
    sharedLinkMayStart: Boolean = false,
    openDownloadId: Long? = null,
    onOpenDownloadConsumed: () -> Unit = {},
    confirmCancelId: Long? = null,
    onConfirmCancelConsumed: () -> Unit = {},
    /** What a shortcut, the Quick Settings tile or the widget asked to open. */
    startAction: StartAction? = null,
    onStartActionConsumed: () -> Unit = {},
    appViewModel: AppViewModel = hiltViewModel(),
) {
    val navController = rememberNavController()
    val haptics = rememberHaptics()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val snackbarHostState = remember { SnackbarHostState() }
    val finishedFiles = rememberFileActions(snackbarHostState)
    LaunchedEffect(appViewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            appViewModel.completions.collect { id ->
                haptics.completed()
                // Settings → Open the file: only while the app is on screen (this collects only then).
                if (appViewModel.openWhenDone()) {
                    appViewModel.download(id).first()?.let { finishedFiles.open(it.fileLocation, it.fileName, it.mimeType, it.url) }
                }
            }
        }
    }
    val panes = rememberListDetailPaneScaffoldNavigator<Long>()
    val scope = rememberCoroutineScope()
    val layout = currentWindowLayout()
    val backStack by navController.currentBackStackEntryAsState()
    val destination = backStack?.destination
    val topLevel = destination?.topLevel()
    // The rail keeps showing where Details or Settings was opened from.
    var lastTopLevel by rememberSaveable { mutableStateOf(TopLevel.DOWNLOADS) }
    LaunchedEffect(topLevel) { if (topLevel != null) lastTopLevel = topLevel }
    val detailOnly = topLevel == TopLevel.DOWNLOADS && panes.showsDetailOnly
    val showFloatingNav = !layout.useRail && topLevel != null && !detailOnly

    val hide = rememberHideOnScrollState()
    val navOffset by animateFloatAsState(
        targetValue = if (hide.hidden) hide.hiddenOffsetPx else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "navOffset",
    )
    // Arriving at a main screen always shows the nav, whatever was scrolled elsewhere.
    LaunchedEffect(showFloatingNav, topLevel) { if (showFloatingNav) hide.show() }
    // A web page behind the nav shows as it is: no soft fade over it (only while on the Browser tab).
    val navScrim = remember { NavScrimState() }
    val screenColor = remember { ScreenColorState() }
    val ownColor = screenColor.color.takeIf { topLevel == TopLevel.BROWSER }
    // Nothing but a dark colour is any screen's own. Under a page the bottom of the screen is the page's.
    LightSystemIcons(top = ownColor != null, bottom = ownColor != null && !navScrim.off)
    // The round button beside the nav can be a screen's own action (the Browser's video download).
    val navFab = remember { NavFabState() }
    val fabAction = navFab.action.takeIf { topLevel == TopLevel.BROWSER }
    val scrimAlpha by animateFloatAsState(
        targetValue = if (topLevel == TopLevel.BROWSER && navScrim.off) 0f else 1f,
        animationSpec = tween(MotionTokens.FADE_IN_MS),
        label = "navScrim",
    )
    var newDownloadOpen by rememberSaveable { mutableStateOf(false) }
    var prefill by rememberSaveable { mutableStateOf<String?>(null) }
    var prefillSession by rememberSaveable { mutableStateOf<BrowserSession?>(null) }
    // Not saved: with the process gone, a link that was to start by itself may have, so it is asked about.
    // (A rotation keeps it in the sheet's ViewModel.)
    var prefillStarts by remember { mutableStateOf(false) }
    // Counts the times New download was asked for: the same link shared again is checked again.
    var asked by rememberSaveable { mutableStateOf(0) }
    // Several links at once (shared or pasted together): the sheet that downloads them all.
    // One link a line (a link has no line break): plain text survives the activity being rebuilt.
    var batchLinks by rememberSaveable { mutableStateOf<String?>(null) }
    var batchSession by rememberSaveable { mutableStateOf<BrowserSession?>(null) }
    // A torrent to add: a magnet link, or the content URI of a .torrent file.
    var torrentLink by rememberSaveable { mutableStateOf<String?>(null) }

    // A web page to show in a new Browser tab: a link that turned out to be one, from the New download sheet.
    var pageToOpen by rememberSaveable { mutableStateOf<String?>(null) }
    var pagePrivate by rememberSaveable { mutableStateOf(false) }

    fun closeIntakeSheets() {
        newDownloadOpen = false
        prefill = null
        prefillSession = null
        prefillStarts = false
        batchLinks = null
        batchSession = null
        torrentLink = null
    }

    /** [start]: it was asked to be downloaded already, so it starts by itself once it is checked. */
    fun openNewDownload(link: String? = null, session: BrowserSession? = null, start: Boolean = false) {
        closeIntakeSheets()
        prefillStarts = start
        prefill = link
        prefillSession = session
        // At once, not with the next picture: the tab it comes from may close before that.
        appViewModel.sheetAsksWith(session, link)
        asked++
        newDownloadOpen = true
    }

    fun openTorrent(link: String) {
        closeIntakeSheets()
        torrentLink = link
    }

    fun openBatch(links: String, session: BrowserSession? = null) {
        closeIntakeSheets()
        batchLinks = links
        batchSession = session
        appViewModel.sheetAsksWith(session)
    }

    /** A link, or text with links in it, from outside the app: each kind to its own sheet. */
    fun takeLink(text: String, start: Boolean) {
        val several = Links.allLinksIn(text)
        val magnet = MagnetLinks.find(text)
        when {
            several.size > 1 -> openBatch(several.joinToString("\n"))
            magnet != null || isTorrentFile(text) -> openTorrent(magnet ?: text)
            else -> openNewDownload(several.singleOrNull() ?: text, start = start)
        }
    }

    /** Shows main screen [target] itself, also from a screen opened from it (Settings, Details). */
    fun showTopLevel(target: TopLevel) {
        // Settings or Details is left first. Its tab would keep it otherwise, and bring it back at
        // once when that same tab is the one to go to.
        if (navController.currentDestination?.topLevel() == null) {
            navController.popBackStack(lastTopLevel.route, inclusive = false)
        }
        if (navController.currentDestination?.topLevel() == target) return
        navController.navigate(target.route) {
            popUpTo(DownloadsRoute) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun selectTopLevel(target: TopLevel) {
        if (target == topLevel) {
            // Tapping Downloads again while Details covers the list goes back to the list.
            if (target == TopLevel.DOWNLOADS && detailOnly) scope.launch { panes.navigateBack() }
            return
        }
        hide.show()
        showTopLevel(target)
    }

    // From a notification: Details opens in the Downloads panes, beside the list when there's room.
    LaunchedEffect(openDownloadId) {
        if (openDownloadId != null) {
            showTopLevel(TopLevel.DOWNLOADS)
            panes.navigateTo(ListDetailPaneScaffoldRole.Detail, openDownloadId)
            onOpenDownloadConsumed()
        }
    }

    // From a notification's Cancel button. Saved, so the question survives a rotation.
    var cancelToConfirm by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(confirmCancelId) {
        if (confirmCancelId != null) {
            cancelToConfirm = confirmCancelId
            onConfirmCancelConsumed()
        }
    }

    LaunchedEffect(startAction) {
        when (startAction) {
            StartAction.NEW_DOWNLOAD -> openNewDownload()
            StartAction.BROWSER -> selectTopLevel(TopLevel.BROWSER)
            StartAction.DOWNLOADS -> selectTopLevel(TopLevel.DOWNLOADS)
            null -> return@LaunchedEffect
        }
        onStartActionConsumed()
    }
    LaunchedEffect(sharedLink) {
        if (sharedLink != null) {
            takeLink(sharedLink, start = sharedLinkMayStart && appViewModel.startSharedLinks())
            onSharedLinkConsumed()
        }
    }

    SideEffect { navFab.newDownload = { openNewDownload() } }
    val sheetSession = prefillSession ?: batchSession
    SideEffect { appViewModel.sheetAsksWith(sheetSession) }

    val running by appViewModel.running.collectAsStateWithLifecycle(0)
    val destinations = listOf(
        NavDestination(
            TopLevel.DOWNLOADS,
            R.drawable.ic_download,
            stringResource(R.string.nav_downloads),
            count = running,
            countLabel = if (running > 0) pluralStringResource(R.plurals.nav_running, running, running) else null,
        ),
        NavDestination(TopLevel.BROWSER, R.drawable.ic_public, stringResource(R.string.nav_browser)),
        NavDestination(TopLevel.FILES, R.drawable.ic_folder, stringResource(R.string.nav_files)),
    )

    // A Surface (not just a background) so screens inherit onSurface as their content color;
    // without it, text with no explicit color falls back to black, unreadable in dark theme.
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Row(modifier = Modifier.fillMaxSize()) {
            if (layout.useRail) {
                MainNavRail(
                    destinations = destinations,
                    selected = topLevel ?: lastTopLevel,
                    onSelect = ::selectTopLevel,
                    onNewDownload = { openNewDownload() },
                    fab = fabAction,
                )
            }
            CompositionLocalProvider(
                LocalBottomChromePadding provides if (layout.useRail) Spacing.xxl else Dimens.NavContentPadding,
                LocalShowMainNav provides hide::show,
                LocalMainNavHidden provides hide.hidden,
                LocalMainNavScroll provides if (showFloatingNav || topLevel == TopLevel.BROWSER) hide::onContentScrolled else { _ -> },
                LocalNavScrim provides navScrim,
                LocalScreenColor provides screenColor,
                LocalNavFab provides navFab,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        // Landscape cutouts and side navigation bars; the rail covers its own side.
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                if (layout.useRail) WindowInsetsSides.End else WindowInsetsSides.Horizontal,
                            ),
                        )
                        // Only the main screens' scrolling hides the floating nav.
                        .then(if (showFloatingNav) Modifier.nestedScroll(hide.connection) else Modifier),
                ) {
                    AppNavHost(
                        navController = navController,
                        panes = panes,
                        onNewDownload = { openNewDownload() },
                        onCopiedLink = { takeLink(it, start = true) },
                        onBrowserDownload = { link, session -> openNewDownload(link, session) },
                        onShowDownloads = { selectTopLevel(TopLevel.DOWNLOADS) },
                        onBrowserTorrent = { openTorrent(it) },
                        pageToOpen = pageToOpen,
                        pagePrivate = pagePrivate,
                        onPageOpened = { pageToOpen = null },
                        snackbarHostState = snackbarHostState,
                    )
                    // Fades with the screens, timed like their fade through: gone before
                    // Settings or Details appears, back as the main screen settles in.
                    // (Named in full: inside the Row, the plain name means the Row's own variant.)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showFloatingNav,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        enter = fadeIn(tween(MotionTokens.FADE_IN_MS, delayMillis = MotionTokens.FADE_OUT_MS)),
                        exit = fadeOut(tween(MotionTokens.FADE_OUT_MS)),
                        label = "floatingNav",
                    ) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            val surface by animateColorAsState(ownColor ?: MaterialTheme.colorScheme.surface, label = "scrimColor")
                            // Soft fade behind the floating nav so it stays readable over content.
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(Dimens.NavScrimHeight)
                                    // Read in the draw phase: animating it doesn't recompose the app root.
                                    .graphicsLayer { alpha = (1f - (navOffset / hide.hiddenOffsetPx).coerceIn(0f, 1f)) * scrimAlpha }
                                    .background(Brush.verticalGradient(listOf(surface.copy(alpha = 0f), surface))),
                            )
                            FloatingNavBar(
                                destinations = destinations,
                                // Still marked while it fades out over Settings or Details.
                                selected = topLevel ?: lastTopLevel,
                                onSelect = ::selectTopLevel,
                                onNewDownload = { openNewDownload() },
                                fab = fabAction,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .windowInsetsPadding(WindowInsets.navigationBars)
                                    .padding(start = Spacing.s, end = Spacing.s, bottom = Dimens.NavBottomMargin)
                                    .offset { IntOffset(0, navOffset.roundToInt()) },
                            )
                        }
                    }
                    val snackbarBottom = if (showFloatingNav && !hide.hidden) LocalBottomChromePadding.current else Spacing.l
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .imePadding()
                            .padding(bottom = snackbarBottom),
                    ) { data ->
                        val started = data.visuals as? StartedVisuals
                        if (started == null) {
                            AppSnackbar(data)
                        } else {
                            val download by remember(started.id) { appViewModel.download(started.id) }.collectAsStateWithLifecycle(null)
                            StartedSnackbar(data, download)
                        }
                    }
                }
            }
        }
    }

    cancelToConfirm?.let { id ->
        ConfirmCancelFromNotification(
            id = id,
            appViewModel = appViewModel,
            onDone = { cancelToConfirm = null },
        )
    }

    if (newDownloadOpen) {
        val startedMessage = stringResource(R.string.browser_download_started)
        val viewLabel = stringResource(R.string.browser_download_view)
        NewDownloadSheet(
            initialLink = prefill,
            browserSession = prefillSession,
            startWhenReady = prefillStarts,
            asked = asked,
            onDismiss = {
                newDownloadOpen = false
                prefill = null
                prefillSession = null
            },
            onTorrent = { link ->
                newDownloadOpen = false
                prefill = null
                prefillSession = null
                torrentLink = link
            },
            onSeveralLinks = { links, session ->
                newDownloadOpen = false
                prefill = null
                prefillSession = null
                batchLinks = links.joinToString("\n")
                batchSession = session
            },
            onOtherVideos = {
                closeIntakeSheets()
                navFab.showVideos?.invoke()
            },
            onOpenInBrowser = { link, private ->
                closeIntakeSheets()
                pagePrivate = private
                pageToOpen = link
                selectTopLevel(TopLevel.BROWSER)
            },
            onShowExisting = { id ->
                closeIntakeSheets()
                // Where a notification takes you: Details, beside the list when there's room.
                scope.launch {
                    showTopLevel(TopLevel.DOWNLOADS)
                    panes.navigateTo(ListDetailPaneScaffoldRole.Detail, id)
                }
            },
            onStarted = { id ->
                newDownloadOpen = false
                prefill = null
                prefillSession = null
                when (topLevel) {
                    // Files only lists finished downloads: show the new one where it appears.
                    TopLevel.FILES -> selectTopLevel(TopLevel.DOWNLOADS)
                    // Browsing goes on; the download is one tap away.
                    TopLevel.BROWSER -> scope.launch {
                        // Another one still telling how far it is makes room for this one.
                        snackbarHostState.currentSnackbarData?.takeIf { it.visuals is StartedVisuals }?.dismiss()
                        val result = snackbarHostState.showSnackbar(StartedVisuals(id, startedMessage, viewLabel))
                        if (result == SnackbarResult.ActionPerformed) selectTopLevel(TopLevel.DOWNLOADS)
                    }
                    else -> Unit
                }
            },
        )
    }

    torrentLink?.let { link ->
        AddTorrentSheet(
            link = link,
            onDismiss = { torrentLink = null },
            onStarted = {
                torrentLink = null
                if (topLevel != TopLevel.DOWNLOADS) selectTopLevel(TopLevel.DOWNLOADS)
            },
        )
    }

    batchLinks?.let { text ->
        val resources = LocalResources.current
        val links = remember(text) { text.lines() }
        BatchDownloadSheet(
            links = links,
            browserSession = batchSession,
            onDismiss = {
                batchLinks = null
                batchSession = null
            },
            onStarted = { count ->
                batchLinks = null
                batchSession = null
                if (topLevel == TopLevel.FILES) selectTopLevel(TopLevel.DOWNLOADS)
                scope.launch {
                    snackbarHostState.showSnackbar(resources.getQuantityString(R.plurals.batch_started, count, count))
                }
            },
        )
    }
}

/** A `.torrent` file handed to the app (open with, a picked file): its content or file URI. */
private fun isTorrentFile(text: String): Boolean = text.startsWith("content://") || text.startsWith("file://")

/**
 * Asks before cancelling, for as long as the download can still be cancelled. The notification
 * may be stale: if the download is gone, or finishes while the question is up, the dialog
 * goes away rather than offering to cancel (which would delete the finished file).
 */
@Composable
private fun ConfirmCancelFromNotification(id: Long, appViewModel: AppViewModel, onDone: () -> Unit) {
    // Loading isn't "gone": wait for the first value before deciding. Remembered, or every
    // recomposition would build a new flow and start collecting again.
    val flow = remember(id) { appViewModel.download(id).map { Loaded(it) } }
    val loaded by flow.collectAsStateWithLifecycle(initialValue = null)
    val download = loaded?.download
    when {
        loaded == null -> Unit
        download == null || !download.status.canCancel -> LaunchedEffect(id) { onDone() }
        else -> CancelDownloadDialog(
            download = download,
            onConfirm = {
                appViewModel.cancel(id)
                onDone()
            },
            onDismiss = onDone,
        )
    }
}

private class Loaded(val download: Download?)

/**
 * The clock and the other signs at the [top] of the screen, and the system's buttons at the [bottom],
 * are light while what is behind them is dark in a light theme.
 */
@Composable
private fun LightSystemIcons(top: Boolean, bottom: Boolean) {
    val window = LocalActivity.current?.window
    // The activity sets them for the theme: again after it, when that changes.
    DisposableEffect(window, top, bottom, MaterialTheme.colorScheme.surface) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val topBefore = bars?.isAppearanceLightStatusBars
        val bottomBefore = bars?.isAppearanceLightNavigationBars
        if (top) bars?.isAppearanceLightStatusBars = false
        if (bottom) bars?.isAppearanceLightNavigationBars = false
        onDispose {
            if (top && topBefore != null) bars.isAppearanceLightStatusBars = topBefore
            if (bottom && bottomBefore != null) bars.isAppearanceLightNavigationBars = bottomBefore
        }
    }
}
