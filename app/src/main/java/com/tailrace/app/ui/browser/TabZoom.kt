package com.tailrace.app.ui.browser

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.DpSize

// The picture of a page that zooms between the page and its card in the tab switcher (see BrowserRoute).

internal enum class ZoomKind {
    /** The page shrinks into its card as the switcher opens. */
    OPENING,

    /** A card grows into its page as the switcher closes. */
    CLOSING,

    /** A tab's picture over its page (a swipe brought it in) until the page has drawn. */
    COVER,
}

/** A picture of a tab's page moving between its [page] area and its card in the switcher. */
internal class TabZoom(val tabId: Long, val image: ImageBitmap?, val fill: Color, val page: Rect, val kind: ZoomKind) {
    val progress = Animatable(0f)
    val fade = Animatable(1f)
}

/**
 * The zooming picture, over everything, which takes the touches meanwhile. It is placed in window
 * coordinates ([origin] is where this screen is in the window), its corners rounding to the card's.
 * Sized once to [TabZoom.page] and transformed on the GPU via [graphicsLayer] so animation frames
 * skip relayout and recomposition.
 */
@Composable
internal fun ZoomedPage(zoom: TabZoom, card: Rect?, origin: Offset) {
    val from = if (zoom.kind == ZoomKind.CLOSING) card ?: zoom.page else zoom.page
    val to = if (zoom.kind == ZoomKind.OPENING) card ?: zoom.page else zoom.page
    val baseW = zoom.page.width.coerceAtLeast(1f)
    val baseH = zoom.page.height.coerceAtLeast(1f)
    val density = LocalDensity.current
    val baseSize = with(density) { DpSize(baseW.toDp(), baseH.toDp()) }
    val cornerPx = with(density) { TAB_PICTURE_CORNER.toPx() }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .clearAndSetSemantics {},
    ) {
        Box(
            Modifier
                .size(baseSize)
                .graphicsLayer {
                    val t = zoom.progress.value
                    val rect = lerp(from, to, t)
                    val cardLike = when (zoom.kind) {
                        ZoomKind.OPENING -> t
                        ZoomKind.CLOSING -> 1f - t
                        ZoomKind.COVER -> 0f
                    }
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = rect.left - origin.x
                    translationY = rect.top - origin.y
                    val sx = (rect.width / baseW).coerceAtLeast(0.01f)
                    val sy = (rect.height / baseH).coerceAtLeast(0.01f)
                    scaleX = sx
                    scaleY = sy
                    alpha = zoom.fade.value
                    // Compensate corner radius for layer scale so visual corner radius matches the card.
                    val invScale = 1f / minOf(sx, sy).coerceAtLeast(0.01f)
                    shape = RoundedCornerShape(cornerPx * cardLike * invScale)
                    clip = true
                }
                .background(zoom.fill),
        ) {
            zoom.image?.let {
                Image(it, contentDescription = null, contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/** Material's emphasized curve: quick to start, long to settle. */
internal val ZoomEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
internal const val ZOOM_OUT_MS = 350
internal const val ZOOM_IN_MS = 300
internal const val SWITCHER_FADE_MS = 200

/** How long the page waits for its card to be laid out before the switcher just shows. */
internal const val CARD_WAIT_MS = 300L
