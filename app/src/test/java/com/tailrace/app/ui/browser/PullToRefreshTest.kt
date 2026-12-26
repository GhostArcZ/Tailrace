package com.tailrace.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PullToRefreshTest {
    private val pulls = mutableListOf<Float>()
    private var refreshed = 0
    private val pull = PullToRefresh(thresholdPx = 100f, onPull = { pulls += it }, onRefresh = { refreshed++ })

    /** Drags from [from] to [to] in steps of 20 px, keeping x. */
    private fun drag(from: Float, to: Float, x: Float = 500f, fingers: Int = 1) {
        var y = from
        val step = if (to > from) 20f else -20f
        while (if (step > 0) y < to else y > to) {
            y += step
            pull.onMove(fingers, y, x)
        }
    }

    @Test
    fun aDragTheWebViewNeverCallsAnOverscrollIsNotAPull() {
        pull.onDown(300f, 500f)
        drag(300f, 900f)
        pull.onUp()

        assertEquals(0f, pull.distance, 0f)
        assertEquals(0, refreshed)
        assertTrue(pulls.isEmpty())
    }

    @Test
    fun aDragPastTheTopThenLetGoPastTheThresholdReloads() {
        pull.onDown(300f, 500f)
        pull.onTopOverscroll()
        drag(300f, 600f) // 300 px of finger is 150 of pull, past 100
        assertTrue(pull.ready)
        pull.onUp()

        assertEquals(1, refreshed)
        assertEquals("the indicator goes back", 0f, pulls.last(), 0f)
    }

    @Test
    fun lettingGoBeforeTheThresholdDoesNothing() {
        pull.onDown(300f, 500f)
        pull.onTopOverscroll()
        drag(300f, 380f) // 80 px of finger is 40 of pull
        assertFalse(pull.ready)
        pull.onUp()

        assertEquals(0, refreshed)
        assertEquals(0f, pull.distance, 0f)
    }

    @Test
    fun theIndicatorFollowsTheFingerHalfwayAndStopsStretching() {
        pull.onDown(0f, 500f)
        pull.onTopOverscroll()
        drag(0f, 100f)
        assertEquals(50f, pull.distance, 0.01f)
        drag(100f, 2000f)
        assertEquals("at most 1.6 thresholds", 160f, pull.distance, 0.01f)
    }

    @Test
    fun pullingBackUpReturnsToThePageScrolling() {
        pull.onDown(300f, 500f)
        pull.onTopOverscroll()
        drag(300f, 400f)
        drag(400f, 200f) // past where it began
        assertEquals(0f, pull.distance, 0f)

        // The page scrolls now; further down is not a pull until it is overscrolled again.
        drag(200f, 700f)
        assertEquals(0f, pull.distance, 0f)
        pull.onUp()
        assertEquals(0, refreshed)
    }

    @Test
    fun aSecondFingerCancelsThePull() {
        pull.onDown(300f, 500f)
        pull.onTopOverscroll()
        drag(300f, 500f)
        pull.onMove(2, 520f, 500f)
        pull.onUp()

        assertEquals(0, refreshed)
        assertEquals(0f, pulls.last(), 0f)
    }

    @Test
    fun aSidewaysSwipeIsNotAPull() {
        pull.onDown(300f, 100f)
        pull.onTopOverscroll()
        pull.onMove(1, 310f, 400f) // mostly sideways
        pull.onMove(1, 320f, 700f)
        pull.onUp()

        assertEquals(0, refreshed)
        assertTrue(pulls.none { it > 0f })
    }

    @Test
    fun anOverscrollWithNoFingerDownIsIgnored() {
        pull.onTopOverscroll() // a fling arriving at the top
        pull.onDown(300f, 500f)
        drag(300f, 800f)
        pull.onUp()

        assertEquals(0, refreshed)
    }

    @Test
    fun aCancelledTouchEndsThePull() {
        pull.onDown(300f, 500f)
        pull.onTopOverscroll()
        drag(300f, 600f)
        pull.cancel()
        pull.onUp()

        assertEquals(0, refreshed)
        assertEquals(0f, pull.distance, 0f)
    }

    @Test
    fun aTouchThatBeganBelowThePageTopIsNeverAPull() {
        // Scrolled up to the top within one drag: only scrolling, as in Chrome.
        pull.onDown(300f, 500f, pageAtTop = false)
        pull.onTopOverscroll()
        drag(300f, 800f)
        pull.onUp()

        assertEquals(0, refreshed)
        assertEquals(0f, pull.distance, 0f)
    }

    @Test
    fun aNewTouchStartsFresh() {
        pull.onDown(300f, 500f)
        pull.onTopOverscroll()
        drag(300f, 400f)
        pull.onDown(300f, 500f)
        drag(300f, 700f)

        assertEquals("not armed until the page says so again", 0f, pull.distance, 0f)
    }
}
