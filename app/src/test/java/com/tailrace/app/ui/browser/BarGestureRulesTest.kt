package com.tailrace.app.ui.browser

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class BarGestureRulesTest {
    private val slop = 10f

    @Test
    fun aDragIsNothingUntilItPassesTheSlop() {
        assertEquals(BarDrag.UNDECIDED, BarGestureRules.classify(Offset(6f, 4f), slop, sideways = true))
    }

    @Test
    fun mostlySidewaysSwitchesTabsMostlyDownOpensThem() {
        assertEquals(BarDrag.SIDEWAYS, BarGestureRules.classify(Offset(-14f, 5f), slop, sideways = true))
        assertEquals(BarDrag.DOWN, BarGestureRules.classify(Offset(4f, 15f), slop, sideways = true))
    }

    @Test
    fun upIsLeftToTheBar() {
        assertEquals(BarDrag.NONE, BarGestureRules.classify(Offset(2f, -15f), slop, sideways = true))
    }

    @Test
    fun sidewaysIsLeftToTheBarWhereThereIsNoPageToSlide() {
        assertEquals(BarDrag.NONE, BarGestureRules.classify(Offset(20f, 3f), slop, sideways = false))
        assertEquals(BarDrag.DOWN, BarGestureRules.classify(Offset(3f, 20f), slop, sideways = false))
    }

    private fun outcome(offset: Float, velocity: Float = 0f, left: Boolean = true, right: Boolean = true) =
        BarGestureRules.swipeOutcome(offset, velocity, width = 1000f, flingVelocity = 2000f, hasLeft = left, hasRight = right)

    @Test
    fun farEnoughSwitchesToTheTabOnThatSide() {
        assertEquals(1, outcome(400f))
        assertEquals(-1, outcome(-400f))
    }

    @Test
    fun aShortSlowSwipePutsThePageBack() {
        assertEquals(0, outcome(200f, velocity = 500f))
    }

    @Test
    fun aFlingSwitchesEvenWhenShortButOnlyTheWayItGoes() {
        assertEquals(-1, outcome(-100f, velocity = -3000f))
        // Dragged left, then flung back right: not a switch.
        assertEquals(0, outcome(-100f, velocity = 3000f))
    }

    @Test
    fun noTabOnThatSideMeansNoSwitch() {
        assertEquals(0, outcome(600f, left = false))
        assertEquals(0, outcome(-600f, right = false))
        assertEquals(0, outcome(0f, velocity = 5000f))
    }
}
