package com.tailrace.app.ui.browser

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Whether the tab switcher is on screen, and the page's zoom into its card and out of it, as in Chrome. */
@Stable
internal class SwitcherState(private val viewModel: BrowserViewModel, private val scope: CoroutineScope, shown: MutableState<Boolean>) {
    var shown by shown

    /** Where each card's picture is, and the page's area, both in the window. */
    val cards = mutableStateMapOf<Long, Rect>()
    var pageArea: Rect? = null

    /** Where the screen is in the window. */
    var origin by mutableStateOf(Offset.Zero)

    var zoom by mutableStateOf<TabZoom?>(null)
        private set

    /** The switcher fades in when there is no page to zoom out of (from the start screen). */
    private val fade = Animatable(1f)

    /** How much of the switcher is seen now. */
    val alpha: Float
        get() {
            val z = zoom
            val seen = when (z?.kind) {
                ZoomKind.OPENING -> z.progress.value
                ZoomKind.CLOSING -> 1f - z.progress.value
                else -> 1f
            }
            return seen * fade.value
        }

    /** The switcher opens over [leaving]'s page, [picture], which shrinks into its card; both null: over the start screen. */
    fun open(leaving: BrowserTab?, picture: PageSnapshot?) {
        cards.clear()
        if (picture != null && leaving != null) {
            // Also the picture the card grows back from, at full size.
            leaving.pageSnapshot = picture
            zoom = TabZoom(leaving.id, picture.image, picture.fill, picture.bounds, ZoomKind.OPENING)
        } else {
            scope.launch {
                fade.snapTo(0f)
                fade.animateTo(1f, tween(SWITCHER_FADE_MS))
            }
        }
        shown = true
    }

    /** Leaves the switcher for [target]'s page, its card growing into it (null: the start screen). */
    fun close(target: Long?) {
        if (zoom != null) return
        val card = target?.let { cards[it] }
        val area = pageArea
        val tab = target?.let(viewModel::tab)
        // A new tab is the start screen, not a page to grow into.
        if (tab == null || card == null || area == null || tab.isBlank) {
            shown = false
            if (target == null) viewModel.showStartScreen() else viewModel.select(target)
            return
        }
        val full = tab.pageSnapshot
        zoom = TabZoom(tab.id, full?.image ?: tab.thumbnail, full?.fill ?: tab.thumbnailFill ?: Color.White, area, ZoomKind.CLOSING)
    }

    /** The tab [id] has slid in beside the page as a picture: it stays over the real page until that has drawn. */
    fun swipedTo(id: Long) {
        val area = pageArea
        val tab = viewModel.tab(id)
        if (area == null || tab == null || zoom != null || tab.isBlank || tab.thumbnail == null) {
            viewModel.select(id)
        } else {
            zoom = TabZoom(id, tab.thumbnail, tab.thumbnailFill ?: Color.Transparent, area, ZoomKind.COVER)
        }
    }

    /**
     * The steps of [zoom]. Opening waits (a moment at most) for the card to be laid out; closing shows the
     * tab once the card has grown to the page, and its picture stays a moment for the page to draw.
     */
    suspend fun play() {
        val z = zoom ?: return
        when (z.kind) {
            ZoomKind.OPENING -> {
                val placed = withTimeoutOrNull(CARD_WAIT_MS) { snapshotFlow { cards[z.tabId] }.first { it != null } }
                if (placed != null) z.progress.animateTo(1f, tween(ZOOM_OUT_MS, easing = ZoomEasing))
            }
            ZoomKind.CLOSING, ZoomKind.COVER -> {
                if (z.kind == ZoomKind.CLOSING) z.progress.animateTo(1f, tween(ZOOM_IN_MS, easing = ZoomEasing)) else z.progress.snapTo(1f)
                shown = false
                viewModel.select(z.tabId)
                delay(SNAPSHOT_HOLD_MS)
                z.fade.animateTo(0f, tween(SNAPSHOT_FADE_MS))
                // The page itself is there again. Its picture is as big as the screen, and another is taken when it is left.
                viewModel.tab(z.tabId)?.let { tab -> if (tab.pageSnapshot?.image === z.image) tab.pageSnapshot = null }
            }
        }
        zoom = null
    }
}
