package com.tailrace.app.ui.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.LocalMainNavHidden
import com.tailrace.app.ui.components.LocalNavFab
import com.tailrace.app.ui.components.LocalNavScrim
import com.tailrace.app.ui.components.NavFabAction
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.launch

/**
 * A page open: it fills the screen, behind the floating navigation. The address box is a bar over
 * its top; scrolling the page down slides the bar up and the floating navigation down together,
 * and scrolling up brings them back, as in Chrome. The page never changes size for this (that
 * would lay it out again on every frame): it is only moved, down by the bar while the bar shows,
 * so the part of it below the screen is the part the floating navigation would cover anyway.
 */
@Composable
internal fun OpenPage(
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
        state.looking -> NavFabAction(R.drawable.ic_refresh, stringResource(R.string.browser_sheet_refreshing), spin = true, onClick = null)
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
                if (state.failure != null) PageFailed(state.failure, state.url, onRetry = actions.onReload)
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


/** In place of a page that couldn't be opened (the WebView's own says it in the words of its engine): why, and another try. */
@Composable
private fun PageFailed(failure: PageFailure, url: String?, onRetry: () -> Unit) {
    val host = url?.let(BrowserAddress::display)?.let { it.take(BrowserAddress.hostLength(it)) }.orEmpty()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = Spacing.xxl)) {
            EmptyState(icon = R.drawable.ic_public, title = stringResource(R.string.browser_failed_title), body = stringResource(failure.body, host)) {
                Button(onClick = onRetry, modifier = Modifier.heightIn(min = Dimens.MainButton)) {
                    Icon(painterResource(R.drawable.ic_refresh), contentDescription = null)
                    Text(stringResource(R.string.action_retry), modifier = Modifier.padding(start = Spacing.s))
                }
            }
        }
    }
}
