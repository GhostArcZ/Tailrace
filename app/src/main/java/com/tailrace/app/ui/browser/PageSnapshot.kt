package com.tailrace.app.ui.browser

import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.roundToInt

/**
 * A picture of the page as the Browser tab was left. When the tab comes back it slides in showing
 * this picture while the real page waits: attaching a WebView with a lot on it takes many frames,
 * and doing it during the slide stutters it. The real page takes over once the slide is over.
 * [fill] is the colour for what lies below the picture (the part under the floating navigation).
 */
class PageSnapshot(val image: ImageBitmap, val fill: Color, val bounds: Rect = Rect.Zero) {
    /**
     * The picture, small: [THUMBNAIL_WIDTH] pixels wide at most (about half a MB, where the full one is
     * over ten times that). The tab switcher's card shows its top; a swipe between tabs and the tab
     * switcher's zoom show all of it, the size of the page, for a moment.
     */
    fun thumbnail(): ImageBitmap {
        val source = image.asAndroidBitmap()
        val scale = minOf(1f, THUMBNAIL_WIDTH.toFloat() / source.width)
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        // A page has nothing to see through: half the memory without room for that.
        val small = createBitmap(width, height, Bitmap.Config.RGB_565)
        Canvas(small).drawBitmap(source, null, android.graphics.Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
        return small.asImageBitmap()
    }

    companion object {
        /** Width to height of a tab's picture in the switcher. */
        const val THUMBNAIL_ASPECT = 0.75f
        private const val THUMBNAIL_WIDTH = 360

        /**
         * Copies what is on screen where [view] is, down to [bottomChromePx] above the screen's end (the
         * floating navigation sits over the page's lower part and must not end up in the picture), and
         * hands it to [onResult], or null when it can't be had. Uses the window's own pixels: no drawing
         * of the page again, which for a heavy page would cost as much as the stutter it avoids.
         */
        fun capture(window: Window, view: View, bottomChromePx: Int, onResult: (PageSnapshot?) -> Unit) {
            if (!view.isAttachedToWindow || !view.isShown || view.width == 0 || view.height == 0) {
                onResult(null)
                return
            }
            val at = IntArray(2)
            view.getLocationInWindow(at)
            val decor = window.decorView
            val area = android.graphics.Rect(at[0], at[1], at[0] + view.width, at[1] + view.height)
            area.bottom = minOf(area.bottom, decor.height - bottomChromePx)
            if (!area.intersect(0, 0, decor.width, decor.height) || area.width() < MIN_SIDE || area.height() < MIN_SIDE) {
                onResult(null)
                return
            }
            val bitmap = createBitmap(area.width(), area.height())
            try {
                PixelCopy.request(window, area, bitmap, { result ->
                    val where = Rect(area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat())
                    if (result == PixelCopy.SUCCESS) {
                        onResult(PageSnapshot(bitmap.asImageBitmap(), Color(bitmap[EDGE, bitmap.height - 1 - EDGE]), where))
                    } else {
                        bitmap.recycle()
                        onResult(null)
                    }
                }, Handler(Looper.getMainLooper()))
            } catch (e: IllegalArgumentException) {
                // A window that is not drawn right now.
                bitmap.recycle()
                onResult(null)
            }
        }

        private const val MIN_SIDE = 16
        private const val EDGE = 2
    }
}
