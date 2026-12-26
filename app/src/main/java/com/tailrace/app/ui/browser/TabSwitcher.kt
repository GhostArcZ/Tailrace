package com.tailrace.app.ui.browser

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animate
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs
import kotlin.math.sign
import com.tailrace.app.R
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.LocalBottomChromePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing

/**
 * The open tabs, as cards with a picture of each page (taken when it was last left), the shown
 * one outlined. A tap shows a tab; its cross, or swiping the card sideways, closes it; the bar opens
 * a new tab or closes them all. The floating navigation stays below, as on the other main screens.
 *
 * [onPicturePlaced] says where each card's picture is in the window, for the page to zoom into it
 * and out of it ([hiddenId]'s picture is left out meanwhile: the zooming one stands in for it).
 */
@Composable
fun TabSwitcher(
    tabs: List<TabInfo>,
    currentId: Long?,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
    onNewTab: () -> Unit,
    onCloseAll: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    hiddenId: Long? = null,
    onPicturePlaced: (Long, Rect) -> Unit = { _, _ -> },
    onPictureDisposed: (Long) -> Unit = {},
    onNewPrivateTab: () -> Unit = {},
    onClosePrivate: () -> Unit = {},
    /** A closed tab can be brought back with [onReopen]. */
    canReopen: Boolean = false,
    onReopen: () -> Unit = {},
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs, vertical = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.action_back))
            }
            Text(
                pluralStringResource(R.plurals.browser_tabs_title, tabs.size, tabs.size),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = Spacing.xs).semantics { heading() },
            )
            IconButton(onClick = onNewTab) {
                Icon(painterResource(R.drawable.ic_add), contentDescription = stringResource(R.string.browser_new_tab))
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(painterResource(R.drawable.ic_more_vert), contentDescription = stringResource(R.string.action_more))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_new_private_tab)) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_private), contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onNewPrivateTab()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_reopen_tab)) },
                        enabled = canReopen,
                        leadingIcon = { Icon(painterResource(R.drawable.ic_refresh), contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onReopen()
                        },
                    )
                    if (tabs.any { it.private }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_tabs_close_private)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_close), contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onClosePrivate()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_tabs_close_all)) },
                        enabled = tabs.isNotEmpty(),
                        leadingIcon = { Icon(painterResource(R.drawable.ic_close), contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onCloseAll()
                        },
                    )
                }
            }
        }
        // Opens on the shown tab, wherever it is in the list (laid out there at once: the page zooms into it).
        val grid = rememberLazyGridState(initialFirstVisibleItemIndex = tabs.indexOfFirst { it.id == currentId }.coerceAtLeast(0))
        if (tabs.isEmpty()) {
            // Opened from the start screen with no tab, or the last one just closed.
            EmptyState(
                icon = R.drawable.ic_public,
                title = stringResource(R.string.browser_tabs_empty_title),
                body = stringResource(R.string.browser_tabs_empty_body),
            ) {
                Button(onClick = onNewTab, modifier = Modifier.heightIn(min = Dimens.MainButton)) {
                    Icon(painterResource(R.drawable.ic_add), contentDescription = null)
                    Text(
                        stringResource(R.string.browser_new_tab),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.padding(start = Spacing.s),
                    )
                }
            }
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = CARD_MIN_WIDTH),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Dimens.ScreenGutter,
                end = Dimens.ScreenGutter,
                top = Spacing.s,
                // Room for the floating navigation.
                bottom = Spacing.l + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalBottomChromePadding.current,
            ),
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            items(tabs, key = { it.id }) { tab ->
                DisposableEffect(tab.id) {
                    onDispose { onPictureDisposed(tab.id) }
                }
                TabCard(
                    tab = tab,
                    current = tab.id == currentId,
                    onSelect = { onSelect(tab.id) },
                    onClose = { onClose(tab.id) },
                    pictureHidden = tab.id == hiddenId,
                    onPicturePlaced = { onPicturePlaced(tab.id, it) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

/** What a tab is called: its page's title, else its address, else (a new window still opening) a word for that. */
@Composable
private fun tabName(tab: TabInfo): String =
    tab.title?.takeIf { it.isNotBlank() } ?: tab.url?.let(BrowserAddress::display)
        ?: stringResource(
            when {
                !tab.blank -> R.string.browser_tab_opening
                tab.private -> R.string.browser_private_title
                else -> R.string.browser_new_tab
            },
        )

/**
 * A tab's card. Swiped sideways it follows the finger and fades; let go far enough (or flung) it
 * slides off and the tab closes, as in Chrome; otherwise it springs back.
 */
@Composable
private fun TabCard(
    tab: TabInfo,
    current: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    pictureHidden: Boolean,
    onPicturePlaced: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = tabName(tab)
    val currentLabel = stringResource(R.string.browser_tab_current)
    // Moved with each touch, at once (the end of a drag must see every move before it).
    var swipe by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(1) }
    val flingPx = with(LocalDensity.current) { CLOSE_FLING_VELOCITY.toPx() }
    val currentOnClose by rememberUpdatedState(onClose)
    Surface(
        onClick = onSelect,
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width.coerceAtLeast(1) }
            .graphicsLayer {
                translationX = swipe
                alpha = 1f - (abs(swipe) / width).coerceIn(0f, 1f)
            }
            .draggable(
                state = rememberDraggableState { delta -> swipe += delta },
                orientation = Orientation.Horizontal,
                onDragStopped = { velocity ->
                    val offset = swipe
                    val flung = abs(velocity) > flingPx && sign(velocity) == sign(offset)
                    if (offset != 0f && (abs(offset) > width * CLOSE_DISTANCE || flung)) {
                        // The rest of the way out, as quick as the way left is short.
                        val target = sign(offset) * width * 1.2f
                        val left = (abs(target - offset) / (width * 1.2f)).coerceIn(0f, 1f)
                        animate(offset, target, animationSpec = tween((CLOSE_SLIDE_MS * left).toInt())) { value, _ -> swipe = value }
                        currentOnClose()
                    } else {
                        animate(offset, 0f, animationSpec = spring()) { value, _ -> swipe = value }
                    }
                },
            )
            .semantics {
                selected = current
                if (current) stateDescription = currentLabel
            },
        shape = ShapeTokens.Tile,
        color = if (current) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (current) BorderStroke(CURRENT_BORDER, MaterialTheme.colorScheme.primary) else null,
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = Spacing.m)) {
                if (tab.private) {
                    Icon(
                        painterResource(R.drawable.ic_private),
                        contentDescription = stringResource(R.string.browser_private),
                        modifier = Modifier.padding(end = Spacing.xs).size(Dimens.IconSmall),
                    )
                }
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (current) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.browser_tab_close, name),
                        modifier = Modifier.size(Dimens.IconSmall),
                    )
                }
            }
            TabPicture(
                tab,
                modifier = Modifier
                    .padding(start = Spacing.xs, end = Spacing.xs, bottom = Spacing.xs)
                    .fillMaxWidth()
                    .aspectRatio(PageSnapshot.THUMBNAIL_ASPECT)
                    .onGloballyPositioned { onPicturePlaced(it.boundsInWindow()) }
                    .graphicsLayer { alpha = if (pictureHidden) 0f else 1f }
                    .clip(RoundedCornerShape(TAB_PICTURE_CORNER)),
            )
        }
    }
}

/**
 * A tab's page as it was last seen, its top first, the width it is given: in a card, and beside the
 * page while swiping between tabs. A tab never shown has its site's initial.
 */
@Composable
fun TabPicture(tab: TabInfo?, modifier: Modifier = Modifier) {
    val picture = tab?.thumbnail
    Box(
        // A page with no background of its own is white, as the WebView draws it.
        modifier = modifier.background(if (picture != null) tab.fill ?: Color.White else MaterialTheme.colorScheme.surfaceContainerLowest),
        contentAlignment = Alignment.Center,
    ) {
        if (picture != null) {
            Image(
                bitmap = picture,
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (tab != null) {
            // Not shown yet (opened in the background, or restored).
            TabInitial(tab)
        }
    }
}

/** The corners of a tab's picture in its card (the zoom rounds the page to this). */
val TAB_PICTURE_CORNER = 10.dp

/** How far a card is swiped, of its width, to close its tab when let go. */
private const val CLOSE_DISTANCE = 0.4f
private val CLOSE_FLING_VELOCITY = 800.dp
private const val CLOSE_SLIDE_MS = 180

@Composable
private fun TabInitial(tab: TabInfo) {
    val host = tab.url?.let(BrowserAddress::display)?.substringBefore('/').orEmpty()
    val initial = host.firstOrNull()?.takeIf { it.isLetter() }
    Box(
        modifier = Modifier.size(Dimens.CategoryTile).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (initial != null) {
            Text(initial.uppercase(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
        } else {
            Icon(
                painterResource(R.drawable.ic_public),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(Dimens.IconMedium),
            )
        }
    }
}

private val CARD_MIN_WIDTH = 150.dp
private val CURRENT_BORDER = 2.dp

private val sampleTabs = listOf(
    TabInfo(1, "https://www.example.com/files", "Example files", null),
    TabInfo(2, "https://mirror.example.org/iso", "Mirror downloads", null),
    TabInfo(3, "https://videos.example.net/watch", null, null),
    TabInfo(4, null, null, null),
    TabInfo(5, null, null, null, blank = true, private = true),
)

@ScreenPreviews
@Composable
private fun TabSwitcherPreview() {
    PreviewTheme { TabSwitcher(sampleTabs, currentId = 2, onSelect = {}, onClose = {}, onNewTab = {}, onCloseAll = {}, onBack = {}) }
}

@Preview(name = "Empty", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun TabSwitcherEmptyPreview() {
    PreviewTheme { TabSwitcher(emptyList(), currentId = null, onSelect = {}, onClose = {}, onNewTab = {}, onCloseAll = {}, onBack = {}) }
}
