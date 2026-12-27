package com.tailrace.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import com.tailrace.app.R
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing

data class NavDestination<T>(
    val key: T,
    @param:DrawableRes val icon: Int,
    val label: String,
    /** A number on its icon while another one is shown (downloads running); 0 is none. */
    val count: Int = 0,
    /** What [count] is, for screen readers. */
    val countLabel: String? = null,
)

/**
 * Bottom-centered floating pill (Downloads / Files) plus the New download FAB. The selected
 * destination is a filled primary pill with icon and label; the others are icon-only.
 */
@Composable
fun <T> FloatingNavBar(
    destinations: List<NavDestination<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    onNewDownload: () -> Unit,
    modifier: Modifier = Modifier,
    /** The round button's action when the screen has its own; null is a new download. */
    fab: NavFabAction? = null,
) {
    val navLabel = stringResource(R.string.nav_main)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.NavFabGap),
    ) {
        HorizontalFloatingToolbar(
            expanded = true,
            // The round button keeps its size: on a narrow screen, or with a long word, the pill gives way.
            modifier = Modifier.weight(1f, fill = false).selectableGroup().semantics { contentDescription = navLabel },
            colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
                toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                toolbarContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(horizontal = Spacing.s),
        ) {
            destinations.forEach { destination ->
                NavPillItem(
                    destination = destination,
                    selected = destination.key == selected,
                    onClick = { onSelect(destination.key) },
                    // Only the one with its word can get smaller (it goes without the word), never an icon.
                    modifier = if (destination.key == selected) Modifier.weight(1f, fill = false) else Modifier,
                )
            }
        }
        // Round, like the pill's own selected tab.
        NavFab(fab, onNewDownload)
    }
}

@Composable
private fun <T> NavPillItem(destination: NavDestination<T>, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val container by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "navContainer",
    )
    val content by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "navContent",
    )
    Surface(
        selected = selected,
        onClick = onClick,
        modifier = modifier
            .heightIn(min = Dimens.NavItemHeight)
            .widthIn(min = Dimens.NavItemWidth)
            .semantics {
                role = Role.Tab
                // Its word may be left out.
                if (selected) contentDescription = destination.label
            },
        shape = ShapeTokens.Full,
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.m + Spacing.xs / 2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            NavIcon(destination, selected, contentDescription = if (selected) null else destination.label)
            AnimatedVisibility(
                visible = selected,
                enter = fadeIn() + expandHorizontally(),
                exit = fadeOut() + shrinkHorizontally(),
            ) {
                Text(
                    text = destination.label,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    maxLines = 1,
                    modifier = Modifier.wholeOrNothing().padding(start = Spacing.s, end = Spacing.xs),
                )
            }
        }
    }
}

/** Takes no room and isn't drawn where it doesn't fit: the icon alone says more than "D…". */
private fun Modifier.wholeOrNothing() = layout { measurable, constraints ->
    val fits = measurable.maxIntrinsicWidth(constraints.maxHeight) <= constraints.maxWidth
    val placed = measurable.measure(constraints)
    if (fits) layout(placed.width, placed.height) { placed.place(0, 0) } else layout(0, placed.height) {}
}

/** A destination's icon, with how many there are of what it lists while another one is shown. */
@Composable
internal fun <T> NavIcon(destination: NavDestination<T>, selected: Boolean, contentDescription: String?) {
    val count = destination.count.takeIf { !selected } ?: 0
    BadgedBox(
        badge = {
            if (count > 0) {
                val said = destination.countLabel
                Badge(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = if (said == null) Modifier else Modifier.clearAndSetSemantics { this.contentDescription = said },
                ) {
                    // As much larger as the room above the icon allows: with more, the pill cut its top off.
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(MAX_BADGE_SCALE))) { Text(numberText(count)) }
                }
            }
        },
    ) {
        Icon(painterResource(destination.icon), contentDescription = contentDescription)
    }
}

private const val MAX_BADGE_SCALE = 1.2f

/**
 * Hides the floating nav when the content scrolls down and brings it back on scroll up. It is
 * either shown or hidden, never left part-way: [hidden] flips once the content has actually
 * moved a little in one direction, and the caller animates between the two.
 */
@Stable
class HideOnScrollState(val hiddenOffsetPx: Float, private val slopPx: Float) {
    var hidden by mutableStateOf(false)
        private set

    /** Distance scrolled in the current direction (negative while moving down the list). */
    private var travelled = 0f

    val connection = object : NestedScrollConnection {
        // Follows what the content actually scrolled, so a list too short to scroll never
        // hides the nav (a swipe on an empty screen used to, with no way to scroll it back).
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            onContentScrolled(consumed.y)
            return Offset.Zero
        }
    }

    /**
     * The content moved by [dy]: negative when it moves up (the user scrolling down), positive when
     * it moves down. For content that can't report through [connection], like a WebView.
     */
    fun onContentScrolled(dy: Float) {
        if (dy == 0f) return
        if ((dy < 0f) != (travelled < 0f)) travelled = 0f
        travelled += dy
        if (travelled < -slopPx) hidden = true else if (travelled > slopPx) hidden = false
    }

    fun show() {
        hidden = false
        travelled = 0f
    }
}

@Composable
fun rememberHideOnScrollState(): HideOnScrollState {
    val density = LocalDensity.current
    val distance = with(density) { (Dimens.NavBarHeight + Dimens.NavBottomMargin * 2).toPx() }
    val slop = with(density) { Spacing.s.toPx() }
    return remember(distance, slop) { HideOnScrollState(distance, slop) }
}
