package com.tailrace.app.ui.browser

import kotlin.math.abs

/**
 * Turns a page's touch events into how far the finger moved up or down, for the bars around the
 * page to follow: a swipe up slides them away, a swipe down brings them back. It works on a page
 * with nothing to scroll too, where there is still something to read or tap behind the floating
 * navigation. Positions are on the screen, not in the page, because the page moves as the bars do.
 *
 * Once the finger has left, the page's own scrolling goes on as its fling ([onPageScrolled]). While it
 * is down only the finger counts: counting both would be twice the way, and what the page scrolls as
 * the bars move under a resting finger isn't the user's doing.
 */
class PageDrag(private val onMoved: (dy: Float) -> Unit) {
    private var lastX = 0f
    private var lastY = 0f
    private var held = false

    /** One touch event: [moving] for a move, others only reset where the finger is; [over]: the last finger left. */
    fun onTouch(moving: Boolean, pointerCount: Int, x: Float, y: Float, over: Boolean = false) {
        held = !over
        if (moving && pointerCount == 1) {
            val dx = x - lastX
            val dy = y - lastY
            // Mostly vertical only: a sideways swipe (a carousel) is not scrolling.
            if (abs(dy) > abs(dx)) onMoved(dy)
        }
        lastX = x
        lastY = y
    }

    /** The page scrolled by [dy] (negative: further down), soon after a touch. */
    fun onPageScrolled(dy: Float) {
        if (!held) onMoved(dy)
    }
}
