package com.tailrace.app.ui.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.annotation.DrawableRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndSelectAll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.inputmethod.EditorInfoCompat
import com.tailrace.app.R
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.currentWindowLayout
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import kotlin.math.sign
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Puts [address] in the box with the cursor before it, which keeps its beginning in view. */
private fun TextFieldState.showFromStart(address: String) = edit {
    replace(0, length, address)
    placeCursorBeforeCharAt(0)
}

/**
 * The bar: the address box, then the open tabs, private browsing and the menu; on the start screen
 * too, so everything is where it is on a page. While something is typed the box has the whole width.
 * A wide window has Back and Forward before the box.
 */
@Composable
internal fun BrowserBar(
    state: BrowserUiState,
    text: TextFieldState,
    focused: Boolean,
    onFocusChange: (Boolean) -> Unit,
    finding: Boolean,
    onFindingChange: (Boolean) -> Unit,
    actions: BrowserActions,
    loadProgress: () -> Float,
    adsBlocked: () -> Int,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var siteSettings by remember(state.tabId) { mutableStateOf(false) }
    var leavingPrivate by rememberSaveable(state.tabId) { mutableStateOf(false) }
    val site = remember(state.url) { state.url?.toHttpUrlOrNull()?.host }
    if (siteSettings && site != null) {
        SiteSettingsDialog(
            site = site,
            connection = state.connection,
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
    if (leavingPrivate && state.private) {
        PrivateOffDialog(
            tabs = state.privateCount,
            onConfirm = {
                leavingPrivate = false
                actions.onClosePrivateTabs()
            },
            onDismiss = { leavingPrivate = false },
        )
    }
    val wide = currentWindowLayout().useRail
    val alone = focused && !wide
    // The start screen's bar begins where the cards under it do.
    val edge = if (state.pageOpen) Spacing.s else Dimens.ScreenGutter
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = edge, end = if (alone) edge else Spacing.xs, top = Spacing.s, bottom = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.pageOpen && wide) {
                BarButton(R.drawable.ic_arrow_back, stringResource(R.string.action_back), actions.onBack)
                BarButton(R.drawable.ic_arrow_forward, stringResource(R.string.browser_forward), actions.onForward, enabled = state.canGoForward)
            }
            AddressBox(state, text, focused, onFocusChange, actions, onSite = { siteSettings = true }, modifier = Modifier.weight(1f))
            if (!alone) {
                TabsButton(state.tabCount, actions.onShowTabs)
                PrivateButton(active = state.private, onClick = { if (state.private) leavingPrivate = true else actions.onNewPrivateTab() })
                Box {
                    BarButton(R.drawable.ic_more_vert, stringResource(R.string.action_more), onClick = { menuOpen = true })
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        // Material's menus stop at 280 dp, whatever the size of the text.
                        modifier = if (LocalDensity.current.fontScale > 1.2f) Modifier.width(LargeTextMenuWidth) else Modifier,
                    ) {
                        val dismiss = { menuOpen = false }
                        if (state.pageOpen) {
                            BrowserMenuContent(state, actions, dismiss, onFind = { onFindingChange(true) }, onSiteSettings = { siteSettings = true }, adsBlocked = adsBlocked)
                        } else {
                            StartMenuContent(state, actions, dismiss)
                        }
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
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l).heightIn(min = Dimens.ThinProgress)) {
                if (state.loading) LoadProgress(loadProgress)
            }
        }
    }
}

/** Apart, as it is drawn again with every step of the loading page. */
@Composable
private fun LoadProgress(progress: () -> Float) {
    val label = stringResource(R.string.browser_page_progress)
    DownloadProgressBar(progress = progress(), modifier = Modifier.semantics { contentDescription = label })
}

/** The box a page's address or a search is typed in. While it isn't, it names the page: whose it is first of all. */
@Composable
private fun AddressBox(
    state: BrowserUiState,
    text: TextFieldState,
    focused: Boolean,
    onFocusChange: (Boolean) -> Unit,
    actions: BrowserActions,
    /** The sign before the address was pressed. */
    onSite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // The typing session keeps the Go action it started with: it must call the screen's latest
    // (a new tab shown since would otherwise get its address put in the tab shown before).
    val onSubmit by rememberUpdatedState(actions.onSubmit)
    val addressLabel = stringResource(R.string.browser_search_hint)
    val shownAddress = remember(state.url) { state.url?.let(BrowserAddress::inBar).orEmpty() }

    // The box names the page until it is edited; then it holds the whole link, selected.
    LaunchedEffect(focused) {
        if (focused) text.setTextAndSelectAll(state.url.orEmpty()) else text.showFromStart(shownAddress)
    }
    // A page that moves on by itself (a redirect, a link), or was closed, renames the box.
    LaunchedEffect(shownAddress) {
        if (!focused) text.showFromStart(shownAddress)
    }

    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface)
    val fieldColor = MaterialTheme.extendedColors.field
    val density = LocalDensity.current
    // Beside the buttons there is little room: only typed text grows as far as the phone's setting says.
    val textDensity = if (focused || !state.pageOpen || density.fontScale <= MaxAddressScale) density else Density(density.density, MaxAddressScale)
    val scroll = rememberScrollState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    if (!focused) RestOnHost(scroll, shownAddress, style, textDensity, rtl)

    Surface(modifier = modifier, shape = ShapeTokens.Full, color = fieldColor, shadowElevation = if (state.pageOpen) 0.dp else 3.dp) {
        Box {
            WithoutLearning(state.private) {
                CompositionLocalProvider(LocalDensity provides textDensity) {
                    BasicTextField(
                        state = text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onFocusChange(it.isFocused) }
                            .semantics { contentDescription = addressLabel },
                        textStyle = style,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        scrollState = scroll,
                        cursorBrush = SolidColor(colors.primary),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                        onKeyboardAction = {
                            onSubmit(text.text.toString())
                            keyboard?.hide()
                            focusManager.clearFocus()
                        },
                        // Whose page it is counts more than which of its pages.
                        outputTransformation = if (focused || !state.pageOpen) {
                            null
                        } else {
                            OutputTransformation {
                                val host = BrowserAddress.hostLength(asCharSequence().toString())
                                if (host < length) addStyle(SpanStyle(color = colors.onSurfaceVariant), host, length)
                            }
                        },
                        decorator = { field ->
                            Box(
                                modifier = Modifier
                                    .heightIn(min = Dimens.ActionButton)
                                    .padding(start = SignRoom, end = if (focused || state.pageOpen) SignRoom else Spacing.l)
                                    .fadeWhereCut(scroll, fieldColor, rtl, on = !focused),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (text.text.isEmpty()) {
                                    Text(stringResource(R.string.browser_search_hint), style = style, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                field()
                            }
                        },
                    )
                }
            }
            Box(Modifier.align(Alignment.CenterStart)) { AddressSign(state, focused, onSite) }
            Box(Modifier.align(Alignment.CenterEnd)) {
                when {
                    focused -> if (text.text.isNotEmpty()) BarButton(R.drawable.ic_close, stringResource(R.string.browser_clear_address), onClick = { text.clearText() })
                    !state.pageOpen -> Unit
                    state.loading -> BarButton(R.drawable.ic_close, stringResource(R.string.browser_stop), actions.onStop)
                    else -> BarButton(R.drawable.ic_refresh, stringResource(R.string.browser_reload), actions.onReload)
                }
            }
        }
    }
}

/** Before the address: how the page got here, which opens what there is to know and set about its site. */
@Composable
private fun AddressSign(state: BrowserUiState, focused: Boolean, onSite: () -> Unit) {
    val connection = state.connection
    if (focused || connection == null) {
        val private = state.private && !state.pageOpen
        Box(Modifier.size(Dimens.MinTouchTarget), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(if (private) R.drawable.ic_private else R.drawable.ic_search),
                contentDescription = if (private) stringResource(R.string.browser_private_title) else null,
                tint = if (private) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Dimens.IconMedium),
            )
        }
        return
    }
    val secure = connection == Connection.SECURE
    val what = stringResource(R.string.browser_site_settings)
    IconButton(onClick = onSite, modifier = Modifier.size(Dimens.MinTouchTarget).semantics { onClick(label = what, action = null) }) {
        Icon(
            painterResource(if (secure) R.drawable.ic_shield_lock else R.drawable.ic_warning),
            contentDescription = stringResource(if (secure) R.string.browser_connection_secure else R.string.browser_connection_insecure),
            tint = if (secure) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(Dimens.IconMedium),
        )
    }
}

/**
 * Keeps an address that isn't typed in where it says whose page it is: at its beginning, or, when the
 * host alone is longer than the box, at the host's end. The box otherwise stays where typing had
 * scrolled it to, whatever address it is given next. An address runs left to right in every language,
 * while in a right-to-left one the box counts from its right edge.
 */
@Composable
private fun RestOnHost(scroll: ScrollState, address: String, style: TextStyle, density: Density, rtl: Boolean) {
    val measurer = rememberTextMeasurer()
    val hostWidth = remember(address, style, density) {
        measurer.measure(address.take(BrowserAddress.hostLength(address)), style, softWrap = false, maxLines = 1, density = density).size.width
    }
    LaunchedEffect(scroll, hostWidth, rtl) {
        snapshotFlow { Triple(scroll.value, scroll.maxValue, scroll.viewportSize) }.collect { (at, max, room) ->
            // Not measured yet: it has no end to go to.
            if (max == Int.MAX_VALUE || room == 0) return@collect
            val cut = (hostWidth - room).coerceIn(0, max)
            val rest = if (rtl) max - cut else cut
            if (at != rest) scroll.scrollTo(rest)
        }
    }
}

/** A soft fade to [color] over an edge of the box the address goes on beyond, so no letter is cut in half. */
private fun Modifier.fadeWhereCut(scroll: ScrollState, color: Color, rtl: Boolean, on: Boolean): Modifier = drawWithContent {
    drawContent()
    val max = scroll.maxValue
    if (!on || max !in 1 until Int.MAX_VALUE) return@drawWithContent
    val left = if (rtl) max - scroll.value else scroll.value
    val width = FadeWidth.toPx()
    val clear = color.copy(alpha = 0f)
    if (left > 0) drawRect(Brush.horizontalGradient(listOf(color, clear), startX = 0f, endX = width), size = Size(width, size.height))
    if (left < max) {
        val from = size.width - width
        drawRect(Brush.horizontalGradient(listOf(clear, color), startX = from, endX = size.width), topLeft = Offset(from, 0f), size = Size(width, size.height))
    }
}

/** How much larger than usual an address beside the buttons is written at most. */
private const val MaxAddressScale = 1.3f

/** What the sign before the address, and the button after it, leave of the box; they reach a little into the text to be easy to hit. */
private val SignRoom = 42.dp
private val FadeWidth = 16.dp
private val LargeTextMenuWidth = 340.dp

@Composable
private fun BarButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
        Icon(painterResource(icon), contentDescription = label)
    }
}

/** Opens a new private tab; while one is shown ([active]) it is filled, and turns private browsing off. */
@Composable
internal fun PrivateButton(active: Boolean, onClick: () -> Unit) {
    val here = stringResource(R.string.browser_private_title)
    IconButton(
        onClick = onClick,
        modifier = Modifier.semantics { if (active) stateDescription = here },
        colors = if (active) IconButtonDefaults.filledTonalIconButtonColors() else IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
    ) {
        Icon(painterResource(R.drawable.ic_private), contentDescription = stringResource(if (active) R.string.browser_private_turn_off else R.string.browser_new_private_tab))
    }
}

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
