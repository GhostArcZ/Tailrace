package com.tailrace.app.ui.components

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.window.core.layout.WindowSizeClass
import com.tailrace.app.ui.theme.Dimens

/** How much room the window has. Drives the rail, the two panes and sheets-as-dialogs. */
@Immutable
data class WindowLayout(
    /** Medium width and up (600dp+): a navigation rail instead of the floating pill. */
    val useRail: Boolean,
    /** Expanded width and up (840dp+): bottom sheets become centered dialogs. */
    val expanded: Boolean,
)

@Composable
fun currentWindowLayout(): WindowLayout {
    val size = currentWindowAdaptiveInfoV2().windowSizeClass
    return WindowLayout(
        useRail = size.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND),
        expanded = size.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND),
    )
}

/**
 * Space the main lists leave below their last item for app chrome drawn over them, on top of
 * the system bar insets: the floating nav on phones, nothing extra beside a rail.
 */
val LocalBottomChromePadding = staticCompositionLocalOf<Dp> { Dimens.NavContentPadding }

/**
 * Whether scrolling has hidden the floating nav. A screen with bars of its own at the edge of the
 * screen (the Browser tab's address box) slides them away together with it.
 */
val LocalMainNavHidden = compositionLocalOf { false }

/**
 * For content that can't take part in nested scrolling (a WebView): told how far it moved, it
 * hides and shows the floating nav as scrolling a list would. Positive is the content moving down.
 */
val LocalMainNavScroll = staticCompositionLocalOf<(Float) -> Unit> { {} }

/**
 * A screen whose content shows behind the floating nav (a web page) turns off the soft fade the
 * nav normally sits on, so the content is seen as it is.
 */
@Stable
class NavScrimState {
    var off by mutableStateOf(false)
}

val LocalNavScrim = staticCompositionLocalOf { NavScrimState() }

/** Shows the floating nav again after scrolling hid it. */
val LocalShowMainNav = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * Brings the floating nav back whenever [listState] is at its top. Scrolling down hides the nav
 * and scrolling up shows it, but a list can also get shorter under the user (a filter, a removed
 * row) and end up at the top with nothing left to scroll: without this the nav would stay hidden.
 */
@Composable
fun ShowMainNavAtTop(listState: LazyListState) {
    val showNav = LocalShowMainNav.current
    LaunchedEffect(listState, showNav) {
        snapshotFlow { listState.canScrollBackward }.collect { canScrollUp -> if (!canScrollUp) showNav() }
    }
}
