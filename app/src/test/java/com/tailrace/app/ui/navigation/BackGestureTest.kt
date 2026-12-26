package com.tailrace.app.ui.navigation

import androidx.navigationevent.NavigationEvent
import com.tailrace.app.ui.theme.BackGestureTokens
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The numbers here were measured on Android's Settings app (1080 x 2400, 2.625 px per dp)
 * while holding a back swipe: the app's gesture is meant to land in the same places.
 */
class BackGestureTest {
    private val width = 1080f
    private val height = 2400f
    private val margin = 21f // 8dp

    @Test
    fun shrinkingFollowsAndroidsCurve() {
        // Scale of the Settings card with the finger 150, 300, 500 and 750 px in.
        val measured = mapOf(0.13f to 0.955f, 0.26f to 0.930f, 0.45f to 0.912f, 0.66f to 0.903f)
        measured.forEach { (progress, scale) ->
            val eased = BackGestureTokens.GestureEasing.transform(progress)
            assertEquals(scale, 1f - (1f - BackGestureTokens.MIN_SCALE) * eased, 0.005f)
        }
    }

    @Test
    fun fromTheLeftEdgeTheCardEndsEightDpFromTheRight() {
        val scale = BackGestureTokens.MIN_SCALE
        val shift = cardShiftX(width, scale, eased = 1f, margin, NavigationEvent.EDGE_LEFT)
        val right = width / 2f + width * scale / 2f + shift
        assertEquals(width - margin, right, 0.01f)
        // Measured: 87 px free on the left, 21 px on the right.
        assertEquals(87f, right - width * scale, 0.5f)
    }

    @Test
    fun fromTheRightEdgeTheCardStaysCentered() {
        assertEquals(0f, cardShiftX(width, BackGestureTokens.MIN_SCALE, eased = 1f, margin, NavigationEvent.EDGE_RIGHT), 0f)
    }

    @Test
    fun theCardStartsWhereTheScreenIs() {
        assertEquals(0f, cardShiftX(width, scale = 1f, eased = 0f, margin, NavigationEvent.EDGE_LEFT), 0f)
        assertEquals(0f, verticalShift(height, scale = 1f, fingerDy = 500f, margin), 0f)
    }

    @Test
    fun theCardFollowsTheFingerUpAndDown() {
        // Measured with the card at 0.9133: finger 300 px down moved it 36 px, 700 px down 68 px.
        val scale = 0.9133f
        assertEquals(36f, verticalShift(height, scale, fingerDy = 300f, margin), 1f)
        assertEquals(68f, verticalShift(height, scale, fingerDy = 700f, margin), 1f)
        assertEquals(-68f, verticalShift(height, scale, fingerDy = -700f, margin), 1f)
    }

    @Test
    fun theCardNeverLeavesItsMargin() {
        val scale = BackGestureTokens.MIN_SCALE
        val most = height * (1f - scale) / 2f - margin
        assertEquals(most, verticalShift(height, scale, fingerDy = 5_000f, margin), 0.01f)
        assertEquals(-most, verticalShift(height, scale, fingerDy = -5_000f, margin), 0.01f)
    }

    @Test
    fun aGestureWithoutAFingerPositionDoesNotMoveTheCard() {
        // Back from a button or keyboard reports no touch position.
        assertEquals(0f, verticalShift(height, BackGestureTokens.MIN_SCALE, fingerDy = Float.NaN, margin), 0f)
        assertEquals(0f, verticalShift(height, BackGestureTokens.MIN_SCALE, Float.POSITIVE_INFINITY, margin), 0f)
    }
}
