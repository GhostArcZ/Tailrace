package com.tailrace.app.ui.browser

import androidx.activity.compose.BackHandler
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.core.view.inputmethod.EditorInfoCompat
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.AppLoadingIndicator
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndSelectAll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.launch
import kotlin.math.sign
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.ImageBitmap
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.R
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.LocalBottomChromePadding
import com.tailrace.app.ui.components.LocalMainNavHidden
import com.tailrace.app.ui.components.LocalNavFab
import com.tailrace.app.ui.components.LocalNavScrim
import com.tailrace.app.ui.components.NavFabAction
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition
import java.time.Instant
import kotlin.math.roundToInt

/** What the Browser tab shows. [url] is the open page; null means the start screen. */
data class BrowserUiState(
    val url: String? = null,
    val loading: Boolean = false,
    /** 0..1 while [loading]. */
    val progress: Float = 0f,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val history: List<HistoryEntry> = emptyList(),
    /** The videos the open page offers. */
    val videos: List<PageVideo> = emptyList(),
    /** What the page's video is called (its title): the name of those of [videos] that have none of their own. */
    val videoTitle: String? = null,
    /** The list of [videos] is open. */
    val videosShown: Boolean = false,
    /** Several of [videos] are being selected in the list. */
    val selection: VideoSelection? = null,
    /** Those of [videos] that are among the downloads already. */
    val videosHave: Set<String> = emptySet(),
    /** A video is being read, and nothing can be offered yet. */
    val videoChecking: Boolean = false,
    /** The round button was asked to look for the page's videos again. */
    val looking: Boolean = false,
    /** The video in the page's player can't be saved: why. */
    val refused: StreamRefusal? = null,
    /** The sheet that says so is open. */
    val refusedShown: Boolean = false,
    /** What checking each address of [videos] said. */
    val videoDetails: Map<String, VideoDetails> = emptyMap(),
    /** Which of [videos] the page's player is on, and at which quality. */
    val playback: Playback = Playback(),
    /** The page's videos are being looked at again (the sheet is open and refreshing). */
    val videosRefreshing: Boolean = false,
    /** The bookmarks, newest first (the start screen lists them above the history). */
    val bookmarks: List<HistoryEntry> = emptyList(),
    /** The open page is one of [bookmarks]. */
    val bookmarked: Boolean = false,
    /** The shown tab asks for desktop pages. */
    val desktop: Boolean = false,
    /** The ad blocker is on, and what it stopped on this page. */
    val adBlock: Boolean = false,
    val adsBlocked: Int = 0,
    /** New windows from the open page's site are refused. */
    val popupsBlocked: Boolean = false,
    /** Ad blocking is paused for the open page's site. */
    val adsAllowed: Boolean = false,
    /** Find in page: the match shown (from 1) and how many there are; null before the first search. */
    val findMatch: Pair<Int, Int>? = null,
    /** Pulling the page down to reload: 0 (not pulling) to 1 (let go now to reload), a little more when stretched. */
    val pull: Float = 0f,
    /** A reload started by pulling is under way. */
    val pullRefreshing: Boolean = false,
    /** How many tabs are open (the number on the tabs button). */
    val tabCount: Int = 0,
    /** The shown tab, and the ones before and after it in the switcher's order (a sideways swipe on the bar goes to them). */
    val tabId: Long? = null,
    val previousTab: TabInfo? = null,
    val nextTab: TabInfo? = null,
    /** The shown tab is a private one. */
    val private: Boolean = false,
    /** The page is shown although its certificate is wrong: the user chose to go on. */
    val badCertificate: Boolean = false,
    /** A tab closed before can be brought back. */
    val canReopen: Boolean = false,
    /** Where a search from the address box goes. */
    val searchEngine: SearchEngine = SearchEngine.DUCKDUCKGO,
) {
    val pageOpen: Boolean get() = url != null
}

/** What the screen can ask for. */
data class BrowserActions(
    val onSubmit: (String) -> Unit = {},
    /** Close the site: back to the start screen. */
    val onClose: () -> Unit = {},
    val onForward: () -> Unit = {},
    val onReload: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onCopyLink: () -> Unit = {},
    val onSharePage: () -> Unit = {},
    val onOpenHistory: (String) -> Unit = {},
    /** Open the link that was copied. */
    val onCopiedLink: () -> Unit = {},
    val onRemoveHistory: (String) -> Unit = {},
    val onClearData: () -> Unit = {},
    /** The round button, with videos on the page: the download of the one that is meant, or the list of them. */
    val onVideoButton: () -> Unit = {},
    /** Open or close the sheet on why the video can't be saved. */
    val onShowRefused: (Boolean) -> Unit = {},
    /** The page is read again: the video that couldn't be saved may be another by now. */
    val onLookAgain: () -> Unit = {},
    /** Open or close the list of the page's videos. */
    val onShowVideos: (Boolean) -> Unit = {},
    /** A video was picked from the list. */
    val onDownloadVideo: (PageVideo) -> Unit = {},
    /** The list's refresh button: look at the page again (what its player is on, videos found only now) and check every video again. */
    val onRefreshVideos: () -> Unit = {},
    /** Select several videos in the list, or (null) no more. */
    val onSelectVideos: (VideoSelection?) -> Unit = {},
    /** Start the selected ones, at a time or (null) now. */
    val onStartVideos: (Instant?) -> Unit = {},
    /** One of the pictures the page has of its videos. */
    val loadPicture: suspend (String) -> ImageBitmap? = { null },
    /** Show the open tabs. */
    val onShowTabs: () -> Unit = {},
    val onToggleBookmark: () -> Unit = {},
    val onRemoveBookmark: (String) -> Unit = {},
    /** Puts the bookmark [url] in a folder (null: in none). */
    val onMoveBookmark: (url: String, folder: String?) -> Unit = { _, _ -> },
    val onRenameFolder: (folder: String, name: String) -> Unit = { _, _ -> },
    /** Takes a folder away, its bookmarks kept. */
    val onRemoveFolder: (String) -> Unit = {},
    /** Find in page: look for [String] (empty clears), go to the next or previous match, stop. */
    val onFind: (String) -> Unit = {},
    val onFindNext: (forward: Boolean) -> Unit = {},
    val onFindClose: () -> Unit = {},
    val onToggleDesktop: () -> Unit = {},
    val onToggleAdBlock: () -> Unit = {},
    val onPopupsBlocked: (Boolean) -> Unit = {},
    val onAdsAllowed: (Boolean) -> Unit = {},
    /** Clears the open page's site: its cookies and storage. */
    val onClearSiteData: () -> Unit = {},
    /** The start screen, to open something in a new tab (the page stays open in its own). */
    val onNewTab: () -> Unit = {},
    val onNewPrivateTab: () -> Unit = {},
    /** Brings back the tab closed last, and shows it. */
    val onReopenTab: () -> Unit = {},
    /** A sideways swipe on the bar has begun: the page is about to slide (a picture of it is taken first). */
    val onSwipeStart: () -> Unit = {},
    /** The swipe ended on another tab: show it. */
    val onSwipeToTab: (Long) -> Unit = {},
    /** Where the page is in the window (the tab switcher's zoom goes to and from there). */
    val onPageArea: (Rect) -> Unit = {},
)

/**
 * The Browser tab. Without a page it is the start screen (also the new-tab page): the address box,
 * the tabs button when tabs are open, and the sites visited. With one, the page fills the screen
 * under the bar (closing the tab, the address, the tabs button, a menu). [page] draws the WebView,
 * which only exists while a page is open.
 */
@Composable
fun BrowserScreen(
    state: BrowserUiState,
    actions: BrowserActions,
    modifier: Modifier = Modifier,
    /** Isolated pull-to-refresh progress reader so dragging doesn't recompose the whole screen. */
    pullProgress: () -> Float = { state.pull },
    page: @Composable (Modifier) -> Unit,
) {
    // Names the page from the first frame (the screen is built again on coming back from the tab switcher).
    val text = rememberTextFieldState(state.url?.let(BrowserAddress::display).orEmpty())
    var focused by remember { mutableStateOf(false) }
    var finding by rememberSaveable(state.tabId) { mutableStateOf(false) }
    BackHandler(enabled = finding) {
        finding = false
        actions.onFindClose()
    }

    // Where focus goes when an address is submitted: clearing it alone hands it back to the box.
    val pageFocus = remember { FocusRequester() }
    LaunchedEffect(state.url) {
        if (state.pageOpen) runCatching { pageFocus.requestFocus() }
    }

    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // Out of the address box, as after Go.
    val leaveBox = {
        keyboard?.hide()
        focusManager.clearFocus()
    }
    BackHandler(enabled = focused && state.pageOpen) { leaveBox() }
    val copiedLink = rememberCopiedLink(focused)

    val bar: @Composable (Modifier) -> Unit = { barModifier ->
        BrowserBar(
            state = state,
            text = text,
            focused = focused,
            onFocusChange = { focused = it },
            finding = finding,
            onFindingChange = { finding = it },
            actions = actions,
            modifier = barModifier,
        )
    }

    // The address box is at the top, with the floating navigation left in place at the bottom, as on
    // the other main screens. Neither moves with the keyboard, so the keyboard slides up over the
    // page instead of resizing it (a WebView resized on every frame of the animation stutters).
    if (state.pageOpen) {
        val suggestions: (@Composable (Modifier) -> Unit)? = if (!focused) {
            null
        } else {
            { listModifier ->
                val typed = text.text.toString()
                // Only a page's address in the box until something else is typed. A private tab has no history to offer.
                val found = remember(typed, state.url, state.bookmarks, state.history, state.private) {
                    AddressSuggestions.of(typed, state.url, state.bookmarks, if (state.private) emptyList() else state.history)
                }
                SuggestionList(
                    suggestions = found,
                    engine = state.searchEngine,
                    copiedLink = copiedLink,
                    onGo = { leaveBox(); actions.onSubmit(it) },
                    onOpen = { leaveBox(); actions.onOpenHistory(it) },
                    onCopiedLink = { leaveBox(); actions.onCopiedLink() },
                    onLeave = { leaveBox() },
                    modifier = listModifier,
                )
            }
        }
        OpenPage(state, actions, focused || finding, pageFocus, bar, pullProgress, page, modifier, suggestions)
    } else {
        Column(
            modifier = modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.browser_title),
                style = MaterialTheme.typography.headlineLargeEmphasized,
                modifier = Modifier
                    .widthIn(max = Dimens.MaxContentWidth)
                    .fillMaxWidth()
                    .padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.xxl, bottom = Spacing.s)
                    .semantics { heading() },
            )
            // Pulling the bar down opens the tabs, as on a page.
            bar(Modifier.widthIn(max = Dimens.MaxContentWidth).barGestures(enabled = !focused, sideways = false, onPullDown = actions.onShowTabs))
            StartScreen(
                history = state.history,
                bookmarks = state.bookmarks,
                filter = if (focused) text.text.toString() else "",
                actions = actions,
                go = if (focused) AddressSuggestions.of(text.text.toString(), null, emptyList(), emptyList()).go else null,
                engine = state.searchEngine,
                copiedLink = copiedLink && text.text.isBlank(),
                onGo = { leaveBox(); actions.onSubmit(it) },
                onCopiedLink = { leaveBox(); actions.onCopiedLink() },
                private = state.private,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * A page open: it fills the screen, behind the floating navigation. The address box is a bar over
 * its top; scrolling the page down slides the bar up and the floating navigation down together,
 * and scrolling up brings them back, as in Chrome. The page never changes size for this (that
 * would lay it out again on every frame): it is only moved, down by the bar while the bar shows,
 * so the part of it below the screen is the part the floating navigation would cover anyway.
 */
@Composable
private fun OpenPage(
    state: BrowserUiState,
    actions: BrowserActions,
    editing: Boolean,
    pageFocus: FocusRequester,
    bar: @Composable (Modifier) -> Unit,
    pullProgress: () -> Float,
    page: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    /** Where what is typed in the box can lead, over the page; null while it isn't typed in. */
    suggestions: (@Composable (Modifier) -> Unit)? = null,
) {
    // Typing in the box keeps the bar where it is.
    val hidden = LocalMainNavHidden.current && !editing
    val slide by animateFloatAsState(
        targetValue = if (hidden) 1f else 0f,
        // Without the bounce other things move with: a whole page that overshoots looks like a jolt in its
        // scrolling, most of all at its end, where a gap would open below it.
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "browserBar",
    )
    var barHeight by remember { mutableIntStateOf(0) }
    val scrim = LocalNavScrim.current
    DisposableEffect(scrim) {
        scrim.off = true
        onDispose { scrim.off = false }
    }

    // With a page open the floating navigation's round + button looks for videos on it again, and a
    // video found turns it into its download, rather than a second button over the page.
    val videos = state.videos
    val navFab = LocalNavFab.current
    val onVideoButton by rememberUpdatedState(actions.onVideoButton)
    val onShowVideos by rememberUpdatedState(actions.onShowVideos)
    // It says what is known: a video being read, one that can't be saved, how many there are.
    val press = remember { { onVideoButton() } }
    val onLookAgain by rememberUpdatedState(actions.onLookAgain)
    val lookAgain = remember { { onLookAgain() } }
    val action = when {
        state.refused != null -> NavFabAction(R.drawable.ic_videocam, stringResource(R.string.video_refused), alert = true, onClick = press)
        videos.isNotEmpty() -> {
            val label = if (videos.size == 1) stringResource(R.string.browser_video_one) else stringResource(R.string.browser_video_many, videos.size)
            NavFabAction(R.drawable.ic_download, label, count = videos.size, onClick = press)
        }
        state.videoChecking -> NavFabAction(R.drawable.ic_videocam, stringResource(R.string.checking_video), busy = true, onClick = press)
        state.looking -> NavFabAction(R.drawable.ic_refresh, stringResource(R.string.browser_sheet_refreshing), spin = true, onClick = {})
        else -> NavFabAction(R.drawable.ic_refresh, stringResource(R.string.browser_look_for_videos), onClick = lookAgain)
    }
    DisposableEffect(navFab, action) {
        navFab.action = action
        onDispose { navFab.action = null }
    }
    if (state.refusedShown && state.refused != null) {
        RefusedSheet(
            reason = state.refused,
            others = videos.size,
            onOthers = { actions.onShowRefused(false); actions.onShowVideos(true) },
            onPasteLink = { actions.onShowRefused(false); navFab.newDownload() },
            onLookAgain = { actions.onShowRefused(false); actions.onLookAgain() },
            onDismiss = { actions.onShowRefused(false) },
        )
    }
    // The New download sheet, over this screen, leads to the list too.
    DisposableEffect(navFab) {
        navFab.showVideos = { onShowVideos(true) }
        onDispose { navFab.showVideos = null }
    }
    if (state.videosShown && videos.isNotEmpty()) {
        VideoSheet(
            videos = videos,
            title = state.videoTitle,
            details = state.videoDetails,
            playback = state.playback,
            refreshing = state.videosRefreshing,
            loadPicture = actions.loadPicture,
            onChoose = actions.onDownloadVideo,
            onRefresh = actions.onRefreshVideos,
            onDismiss = { actions.onShowVideos(false) },
            selection = state.selection,
            have = state.videosHave,
            onSelect = actions.onSelectVideos,
            onStart = actions.onStartVideos,
        )
    }

    // A sideways swipe on the bar slides the page, with the tab beside it coming in, as in Chrome.
    // The tab before is on the left (on the right in a right-to-left language).
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val fromLeft = if (rtl) state.nextTab else state.previousTab
    val fromRight = if (rtl) state.previousTab else state.nextTab
    val swipe = remember { Animatable(0f) }
    var pageWidth by remember { mutableIntStateOf(1) }
    val swipeScope = rememberCoroutineScope()
    val flingPx = with(LocalDensity.current) { SWITCH_FLING_VELOCITY.toPx() }
    // Another tab is shown (the swipe's or any other way): its page starts in place.
    LaunchedEffect(state.tabId) { swipe.snapTo(0f) }
    val barSwipe = Modifier.barGestures(
        enabled = !editing,
        sideways = true,
        onPullDown = actions.onShowTabs,
        onSidewaysStart = actions.onSwipeStart,
        onSideways = { dx ->
            swipeScope.launch {
                val next = swipe.value + dx
                // Nothing on that side: the page gives a little and comes back.
                val resist = if ((next > 0 && fromLeft == null) || (next < 0 && fromRight == null)) SWIPE_RESISTANCE else 1f
                swipe.snapTo(swipe.value + dx * resist)
            }
        },
        onSidewaysEnd = { velocity ->
            swipeScope.launch {
                val target = when (BarGestureRules.swipeOutcome(swipe.value, velocity, pageWidth.toFloat(), flingPx, fromLeft != null, fromRight != null)) {
                    1 -> fromLeft
                    -1 -> fromRight
                    else -> null
                }
                if (target == null) {
                    swipe.animateTo(0f, spring())
                } else {
                    swipe.animateTo(sign(swipe.value) * pageWidth, tween(SWITCH_SLIDE_MS))
                    actions.onSwipeToTab(target.id)
                }
            }
        },
    )

    // Clipped to the area under the status bar, so the bar leaves through its top edge.
    Box(modifier = modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).clipToBounds()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Placed, not drawn, lower: the view system must know where the page really is, or the
                // autofill dropdown, selection handles and pop-ups anchor a bar's height off.
                .offset { IntOffset(0, (barHeight * (1f - slide)).roundToInt()) }
                .onSizeChanged { pageWidth = it.width.coerceAtLeast(1) }
                .onGloballyPositioned { actions.onPageArea(it.boundsInWindow()) }
                .focusRequester(pageFocus)
                .focusTarget(),
        ) {
            Box(Modifier.fillMaxSize().graphicsLayer { translationX = swipe.value }) {
                page(Modifier.fillMaxSize())
            }
            val swipeDir by remember(swipe) {
                derivedStateOf {
                    val v = swipe.value
                    when {
                        v > 0f -> 1
                        v < 0f -> -1
                        else -> 0
                    }
                }
            }
            if (swipeDir > 0 && fromLeft != null) {
                TabPicture(fromLeft, Modifier.fillMaxSize().graphicsLayer { translationX = swipe.value - pageWidth })
            } else if (swipeDir < 0 && fromRight != null) {
                TabPicture(fromRight, Modifier.fillMaxSize().graphicsLayer { translationX = swipe.value + pageWidth })
            }
        }
        // Over the page, under the bar: it comes down from the page's top edge.
        PullIndicator(
            pullProgress = pullProgress,
            refreshing = state.pullRefreshing,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(0, (barHeight * (1f - slide)).roundToInt()) },
        )
        suggestions?.invoke(Modifier.padding(top = with(LocalDensity.current) { barHeight.toDp() }))
        bar(
            Modifier
                .align(Alignment.TopCenter)
                .then(barSwipe)
                .graphicsLayer { translationY = -barHeight * slide }
                .background(MaterialTheme.colorScheme.surface)
                .onSizeChanged { barHeight = it.height },
        )
    }
}

/**
 * The round indicator of pulling the page down to reload: it comes down from the page's top edge as
 * the finger pulls, turning from a shape that fills in to a spinner once the reload starts, and goes
 * back up when the page has loaded.
 */
@Composable
private fun PullIndicator(pullProgress: () -> Float, refreshing: Boolean, modifier: Modifier = Modifier) {
    val pull = pullProgress()
    // Follows the finger exactly while pulling; settles with a spring when let go or finished.
    val target = if (refreshing) 1f else pull
    val shown by animateFloatAsState(
        targetValue = target,
        animationSpec = if (!refreshing && pull > 0f) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "pullIndicator",
    )
    if (shown <= 0.001f && !refreshing) return
    Surface(
        modifier = modifier
            .size(PULL_INDICATOR_SIZE)
            .graphicsLayer {
                // Hidden above the page's edge at rest, lowered to a little way in at a full pull.
                translationY = -PULL_INDICATOR_SIZE.toPx() + shown.coerceAtMost(1.3f) * (PULL_INDICATOR_SIZE.toPx() + PULL_INDICATOR_REST.toPx())
                alpha = (shown * 2f).coerceIn(0f, 1f)
                val scale = 0.6f + 0.4f * shown.coerceIn(0f, 1f)
                scaleX = scale
                scaleY = scale
            },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (refreshing) {
                AppLoadingIndicator(modifier = Modifier.size(PULL_INDICATOR_SIZE - 12.dp))
            } else {
                AppLoadingIndicator(progress = { pull.coerceIn(0f, 1f) }, modifier = Modifier.size(PULL_INDICATOR_SIZE - 12.dp))
            }
        }
    }
}

private val PULL_INDICATOR_SIZE = 44.dp

/** How much a page follows the finger toward a side with no tab. */
private const val SWIPE_RESISTANCE = 0.25f
private val SWITCH_FLING_VELOCITY = 700.dp
private const val SWITCH_SLIDE_MS = 200

/** How far below the page's top edge the indicator rests while pulled. */
private val PULL_INDICATOR_REST = 16.dp

@Composable
private fun StartScreen(
    history: List<HistoryEntry>,
    filter: String,
    actions: BrowserActions,
    modifier: Modifier = Modifier,
    bookmarks: List<HistoryEntry> = emptyList(),
    /** A new private tab: it says what it is instead of listing the history. */
    private: Boolean = false,
    go: AddressSuggestions.Go? = null,
    engine: SearchEngine = SearchEngine.DUCKDUCKGO,
    copiedLink: Boolean = false,
    onGo: (String) -> Unit = {},
    onCopiedLink: () -> Unit = {},
) {
    fun List<HistoryEntry>.matching(): List<HistoryEntry> {
        val needle = filter.trim()
        return if (needle.isEmpty()) this else filter { it.title.contains(needle, ignoreCase = true) || it.url.contains(needle, ignoreCase = true) }
    }
    val shown = remember(history, filter) { history.matching() }
    var openFolders by rememberSaveable { mutableStateOf(listOf<String>()) }
    val marks = remember(bookmarks, filter, openFolders) { bookmarkRows(bookmarks.matching(), openFolders, searching = filter.isNotBlank()) }
    val folders = remember(bookmarks) { foldersOf(bookmarks) }
    var moving by remember { mutableStateOf<HistoryEntry?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    moving?.let { entry ->
        MoveBookmarkDialog(
            current = entry.folder,
            folders = folders,
            onMove = {
                moving = null
                actions.onMoveBookmark(entry.url, it)
            },
            onDismiss = { moving = null },
        )
    }
    renaming?.let { folder ->
        RenameFolderDialog(
            folder = folder,
            folders = folders,
            onRename = { name ->
                renaming = null
                // An open folder stays open under its new name.
                openFolders = openFolders.map { if (it == folder) name else it }.distinct()
                actions.onRenameFolder(folder, name)
            },
            onDismiss = { renaming = null },
        )
    }
    LazyColumn(
        modifier = modifier.widthIn(max = Dimens.MaxContentWidth).fillMaxWidth(),
        // Room for the floating navigation. The keyboard isn't added: it covers the end of the list.
        contentPadding = PaddingValues(
            // A heading has room of its own above it; a row right under the box doesn't.
            top = if (go != null || copiedLink) Spacing.s else 0.dp,
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalBottomChromePadding.current,
        ),
    ) {
        goItems(go, engine, copiedLink, onGo, onCopiedLink)
        if (private) {
            item(key = "private") {
                EmptyState(
                    icon = R.drawable.ic_private,
                    title = stringResource(R.string.browser_private_title),
                    body = stringResource(R.string.browser_private_body),
                )
            }
        }
        if (marks.isNotEmpty()) {
            item(key = "bookmarksHeader") {
                Text(
                    stringResource(R.string.browser_bookmarks),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(start = Spacing.xxl, end = Spacing.s, top = Spacing.l, bottom = Spacing.s)
                        .semantics { heading() },
                )
            }
            bookmarkItems(
                rows = marks,
                actions = actions,
                onToggleFolder = { name -> openFolders = if (name in openFolders) openFolders - name else openFolders + name },
                onMove = { moving = it },
                onRenameFolder = { renaming = it },
            )
        }
        if (private) return@LazyColumn
        if (history.isEmpty()) {
            // Nothing to list yet: what this tab is for instead. While typing it would only be in the way.
            if (filter.isBlank()) {
                item(key = "hint") { DownloadHint(Modifier.padding(horizontal = Dimens.ScreenGutter)) }
                // Cookies and sign-ins can outlive the history.
                item(key = "clear") {
                    Box(Modifier.fillMaxWidth().padding(top = Spacing.s, end = Spacing.s), contentAlignment = Alignment.CenterEnd) { ClearDataButton(actions.onClearData) }
                }
            }
            return@LazyColumn
        }
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.xxl, end = Spacing.s, top = Spacing.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.browser_history),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                ClearDataButton(actions.onClearData)
            }
        }
        when {
            shown.isEmpty() -> item(key = "nomatch") {
                Text(
                    stringResource(R.string.browser_history_no_match),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.xxl),
                )
            }
            else -> itemsIndexed(shown, key = { _, entry -> entry.url }) { index, entry ->
                HistoryRow(
                    entry = entry,
                    position = groupPosition(index, shown.size),
                    onOpen = { actions.onOpenHistory(entry.url) },
                    modifier = Modifier.padding(horizontal = Dimens.ScreenGutter).padding(bottom = Dimens.GroupGap),
                ) {
                    IconButton(onClick = { actions.onRemoveHistory(entry.url) }) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.browser_history_remove, entry.title),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ClearDataButton(onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(Dimens.IconSmall))
        Text(stringResource(R.string.browser_clear_data), modifier = Modifier.padding(start = Spacing.s))
    }
}

/** How a file or a video gets from a page into Tailrace, in three steps. */
@Composable
private fun DownloadHint(modifier: Modifier = Modifier) {
    val steps = listOf(
        Triple(R.drawable.ic_search, R.string.browser_hint_open, R.string.browser_hint_open_body),
        Triple(R.drawable.ic_download, R.string.browser_hint_file, R.string.browser_hint_file_body),
        Triple(R.drawable.ic_videocam, R.string.browser_hint_video, R.string.browser_hint_video_body),
    )
    Column(modifier) {
        SectionHeader(stringResource(R.string.browser_hint_title))
        GroupedColumn {
            steps.forEachIndexed { index, (icon, title, body) ->
                GroupedItem(groupPosition(index, steps.size)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(Spacing.l),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
                    ) {
                        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** A page of the history or a bookmark; [trailing] is the button at its end. */
@Composable
internal fun HistoryRow(
    entry: HistoryEntry,
    position: com.tailrace.app.ui.theme.GroupPosition,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    GroupedItem(position = position, modifier = modifier.fillMaxWidth(), onClick = onOpen) {
        Row(
            modifier = Modifier.padding(start = Spacing.l, top = Spacing.s, bottom = Spacing.s, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Box(
                modifier = Modifier.size(Dimens.CategoryTile).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                val initial = entry.host.removePrefix("www.").firstOrNull()?.takeIf { it.isLetter() }
                if (initial != null) {
                    Text(
                        initial.uppercase(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                } else {
                    // An address made of numbers has no letter to show.
                    Icon(
                        painterResource(R.drawable.ic_public),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(Dimens.IconMedium),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    BrowserAddress.display(entry.url),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            trailing()
        }
    }
}

/** Puts [address] in the box with the cursor before it, which keeps its beginning in view. */
private fun TextFieldState.showFromStart(address: String) = edit {
    replace(0, length, address)
    placeCursorBeforeCharAt(0)
}

/**
 * The bottom bar: the address box, in the middle where a thumb reaches it. With a page open it
 * also has the close button on its left and a menu on its right.
 */
@Composable
private fun BrowserBar(
    state: BrowserUiState,
    text: TextFieldState,
    focused: Boolean,
    onFocusChange: (Boolean) -> Unit,
    finding: Boolean,
    onFindingChange: (Boolean) -> Unit,
    actions: BrowserActions,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // The typing session keeps the Go action it started with: it must call the screen's latest
    // (a new tab shown since would otherwise get its address put in the tab shown before).
    val onSubmit by rememberUpdatedState(actions.onSubmit)
    val addressLabel = stringResource(R.string.browser_address)
    var menuOpen by remember { mutableStateOf(false) }
    var siteSettings by remember { mutableStateOf(false) }
    val validHost = state.url?.toHttpUrlOrNull()?.host
    if (siteSettings && validHost != null) {
        SiteSettingsDialog(
            site = validHost,
            popupsBlocked = state.popupsBlocked,
            onPopupsBlocked = actions.onPopupsBlocked,
            adsAllowed = state.adsAllowed,
            onAdsAllowed = actions.onAdsAllowed,
            adBlockEnabled = state.adBlock,
            onClearData = {
                siteSettings = false
                actions.onClearSiteData()
            },
            onDismiss = { siteSettings = false },
        )
    }
    val insecure = state.badCertificate || state.url?.startsWith("http://", ignoreCase = true) == true
    val shownAddress = state.url?.let(BrowserAddress::inBar).orEmpty()

    val addressScroll = rememberScrollState()

    // The box names the page until it is edited; then it holds the whole link, selected.
    LaunchedEffect(focused) {
        if (focused) text.setTextAndSelectAll(state.url.orEmpty()) else text.showFromStart(shownAddress)
    }
    // A page that moves on by itself (a redirect, a link), or was closed, renames the box.
    LaunchedEffect(state.url) {
        if (!focused) text.showFromStart(shownAddress)
    }
    // Whose page it is stands at the beginning, so that is what shows: the box otherwise stays where
    // typing had scrolled it to, whatever address it is given next. An address runs left to right in
    // every language, while in a right-to-left one the box counts from its right edge.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    LaunchedEffect(focused, rtl) {
        if (focused) return@LaunchedEffect
        snapshotFlow { addressScroll.value to if (rtl) addressScroll.maxValue else 0 }.collect { (at, beginning) ->
            // Not measured yet: it has no end to go to.
            if (at != beginning && beginning != Int.MAX_VALUE) addressScroll.scrollTo(beginning)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // The start screen's bar starts where the cards under it do; over a page the close button has its own room.
                .padding(start = if (state.pageOpen) Spacing.s else Dimens.ScreenGutter, end = Spacing.s, top = Spacing.s, bottom = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            if (state.pageOpen) {
                IconButton(onClick = actions.onClose) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.browser_close_tab),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val fieldColor = MaterialTheme.extendedColors.field
            Surface(
                modifier = Modifier.weight(1f).widthIn(max = Dimens.MaxContentWidth),
                shape = ShapeTokens.Full,
                color = fieldColor,
                shadowElevation = if (state.pageOpen) 0.dp else 3.dp,
            ) {
                Box(contentAlignment = Alignment.CenterEnd) {
                    WithoutLearning(state.private) { TextField(
                        state = text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = Dimens.ActionButton)
                            .onFocusChanged { onFocusChange(it.isFocused) }
                            .semantics { contentDescription = addressLabel },
                        textStyle = MaterialTheme.typography.bodyLarge,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        scrollState = addressScroll,
                        placeholder = {
                            Text(stringResource(R.string.browser_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        leadingIcon = {
                            when {
                                // In place of the lock; a page that isn't secure still warns.
                                !focused && state.private && !insecure ->
                                    Icon(
                                        painterResource(R.drawable.ic_private),
                                        contentDescription = stringResource(R.string.browser_private_title),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                !focused && state.pageOpen && !insecure && state.url?.startsWith("https://", ignoreCase = true) == true ->
                                    Icon(
                                        painterResource(R.drawable.ic_shield_lock),
                                        contentDescription = stringResource(R.string.browser_connection_secure),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                !focused && state.pageOpen && insecure ->
                                    Icon(
                                        painterResource(R.drawable.ic_warning),
                                        contentDescription = stringResource(R.string.browser_connection_insecure),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                else -> Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                            }
                        },
                        trailingIcon = {
                            when {
                                focused && text.text.isNotEmpty() -> IconButton(onClick = { text.clearText() }) {
                                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.browser_clear_address))
                                }
                                !focused && state.pageOpen && state.loading -> IconButton(onClick = actions.onStop) {
                                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.browser_stop))
                                }
                                !focused && state.pageOpen -> IconButton(onClick = actions.onReload) {
                                    Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.browser_reload))
                                }
                            }
                        },
                        shape = ShapeTokens.Full,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                        onKeyboardAction = {
                            onSubmit(text.text.toString())
                            keyboard?.hide()
                            focusManager.clearFocus()
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    ) }
                    // Soft fade over the text viewport's right edge, where an address runs on in every
                    // language, so long unfocused URLs don't slice mid-glyph.
                    if (!focused && state.pageOpen && addressScroll.maxValue in 1 until Int.MAX_VALUE) {
                        Box(
                            modifier = Modifier
                                .align(if (rtl) Alignment.CenterStart else Alignment.CenterEnd)
                                .padding(horizontal = Dimens.MinTouchTarget)
                                .width(Spacing.xl)
                                .heightIn(min = Dimens.ActionButton)
                                .background(Brush.horizontalGradient(listOf(Color.Transparent, fieldColor))),
                        )
                    }
                }
            }
            // Always there, on the start screen too: the tabs can be reached without opening a site first.
            TabsButton(state.tabCount, actions.onShowTabs)
            if (state.pageOpen) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            painterResource(R.drawable.ic_more_vert),
                            contentDescription = stringResource(R.string.action_more),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        // Material's menus stop at 280 dp, whatever the size of the text.
                        modifier = if (LocalDensity.current.fontScale > 1.2f) Modifier.width(LargeTextMenuWidth) else Modifier,
                    ) {
                        BrowserMenuContent(state, actions, onDismiss = { menuOpen = false }, onFind = { onFindingChange(true) }, onSiteSettings = { siteSettings = true })
                    }
                }
            }
        }
        if (state.pageOpen && finding) {
            FindBar(
                match = state.findMatch,
                onFind = actions.onFind,
                onNext = actions.onFindNext,
                onClose = {
                    onFindingChange(false)
                    actions.onFindClose()
                },
            )
        }
        if (state.pageOpen) {
            val progressLabel = stringResource(R.string.browser_page_progress)
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l).heightIn(min = Dimens.ThinProgress)) {
                if (state.loading) {
                    DownloadProgressBar(progress = state.progress, modifier = Modifier.semantics { contentDescription = progressLabel })
                }
            }
        }
    }
}

private val LargeTextMenuWidth = 340.dp

/** While [on] (a private tab) the keyboard is asked not to learn what is typed in [field]. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun WithoutLearning(on: Boolean, field: @Composable () -> Unit) {
    val private by rememberUpdatedState(on)
    val interceptor = remember {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod { attributes ->
                request.createInputConnection(attributes).also {
                    if (private) attributes.imeOptions = attributes.imeOptions or EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
            }
        }
    }
    InterceptPlatformTextInput(interceptor, field)
}

/**
 * The tabs button: the number of open tabs in a square, as in Chrome. The square is an icon, so it
 * keeps its size when the system's font is made larger (the number in it too).
 */
@Composable
private fun TabsButton(count: Int, onClick: () -> Unit) {
    val label = pluralStringResource(R.plurals.browser_tabs_button, count, count)
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val density = LocalDensity.current
    IconButton(onClick = onClick) {
        Box(
            modifier = Modifier
                .size(TABS_SQUARE)
                .border(TABS_SQUARE_BORDER, color, RoundedCornerShape(TABS_SQUARE_CORNER))
                .clearAndSetSemantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                TabPolicy.countLabel(count, currentLocale()),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = with(density) { TABS_NUMBER.toSp() },
                    lineHeight = with(density) { TABS_NUMBER.toSp() },
                ),
                color = color,
                maxLines = 1,
            )
        }
    }
}

private val TABS_SQUARE = 20.dp
private val TABS_SQUARE_BORDER = 2.dp
private val TABS_SQUARE_CORNER = 5.dp
private val TABS_NUMBER = 11.dp

private val sampleHistory = listOf(
    HistoryEntry("https://www.example.com/files", "Example files", "www.example.com", Instant.now()),
    HistoryEntry("https://mirror.example.org/iso", "Mirror downloads", "mirror.example.org", Instant.now()),
    HistoryEntry("https://videos.example.net/watch", "Videos", "videos.example.net", Instant.now()),
)

@ScreenPreviews
@Composable
private fun BrowserStartPreview() {
    PreviewTheme { BrowserScreen(BrowserUiState(history = sampleHistory), BrowserActions()) { Box(it) } }
}

@Preview(name = "Empty", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun BrowserEmptyPreview() {
    PreviewTheme { BrowserScreen(BrowserUiState(), BrowserActions()) { Box(it) } }
}

@Preview(name = "Page", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun BrowserPagePreview() {
    PreviewTheme {
        BrowserScreen(
            BrowserUiState(
                url = "https://www.example.com/downloads",
                loading = true,
                progress = 0.4f,
                videos = listOf(PageVideo(listOf(VideoSource("https://cdn.example.com/clip.mp4", null)))),
                tabCount = 3,
            ),
            BrowserActions(),
        ) { Box(it) }
    }
}
