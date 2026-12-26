package com.tailrace.app.ui.browser

import kotlin.math.abs

/**
 * Pull down to reload, as in any browser: drag the page down while it is at its top and let go
 * past a threshold.
 *
 * Whether the page is "at its top" is not for this class to guess from the scroll position: a page
 * with a map, a video seek bar or a scrolling panel inside it stays at 0 while the finger moves it.
 * The WebView says so itself: it reports an overscroll at the top only when nothing in the page took
 * the drag ([onTopOverscroll]). Until then a drag is the page's, and a pull never starts.
 *
 * Positions are on the screen. [thresholdPx] is how far the indicator has to be pulled; the
 * finger has to travel further, since the indicator follows it at [DRAG] of its movement.
 */
class PullToRefresh(
    private val thresholdPx: Float,
    private val onPull: (Float) -> Unit,
    private val onRefresh: () -> Unit,
) {
    private var tracking = false
    private var armed = false
    private var lastX = 0f
    private var lastY = 0f

    /** How far the indicator is pulled, in pixels: 0 when no pull is going on. */
    var distance = 0f
        private set

    /** Past the threshold, so letting go reloads. */
    val ready: Boolean get() = distance >= thresholdPx

    /**
     * The first finger went down. A pull belongs to a touch that began with the page at its top, as
     * in Chrome: a drag that scrolls the page up and happens to arrive there is only scrolling.
     */
    fun onDown(y: Float, x: Float, pageAtTop: Boolean = true) {
        reset()
        tracking = pageAtTop
        lastX = x
        lastY = y
    }

    /** The page reports that it was dragged past its top and nothing in it used the drag. */
    fun onTopOverscroll() {
        if (tracking) armed = true
    }

    /** A move of the finger; any second finger ends the gesture (a pinch is not a pull). */
    fun onMove(pointerCount: Int, y: Float, x: Float) {
        if (!tracking) return
        if (pointerCount != 1) {
            cancel()
            return
        }
        val dx = x - lastX
        val dy = y - lastY
        lastX = x
        lastY = y
        if (!armed) return
        // A sideways swipe (a carousel) is not a pull, but once pulling, a wobble doesn't stop it.
        if (distance == 0f && abs(dx) > abs(dy)) return
        distance = (distance + dy * DRAG).coerceIn(0f, thresholdPx * MAX_STRETCH)
        // Back to the top: the page scrolls normally until it is overscrolled again.
        if (distance == 0f && dy < 0) armed = false
        onPull(distance)
    }

    /** The finger lifted: reload when pulled far enough. */
    fun onUp() {
        val reload = armed && ready
        reset()
        if (reload) onRefresh()
    }

    /** The touch was taken away (the system, a scroll in the page, a second finger). */
    fun cancel() = reset()

    private fun reset() {
        val was = distance
        tracking = false
        armed = false
        distance = 0f
        if (was != 0f) onPull(0f)
    }

    companion object {
        /** The indicator follows the finger at this fraction, so a pull gets heavier and a stray drag doesn't reload. */
        const val DRAG = 0.5f

        /** The most the indicator stretches, in thresholds. */
        const val MAX_STRETCH = 1.6f
    }
}
