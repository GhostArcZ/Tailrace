package com.tailrace.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class PageDragTest {
    private val moves = mutableListOf<Float>()
    private val drag = PageDrag { moves += it }

    @Test
    fun aSwipeUpReportsNegativeAndASwipeDownPositiveMovement() {
        drag.onTouch(moving = false, pointerCount = 1, x = 500f, y = 1500f)
        drag.onTouch(moving = true, pointerCount = 1, x = 500f, y = 1400f)
        drag.onTouch(moving = true, pointerCount = 1, x = 500f, y = 1450f)
        assertEquals(listOf(-100f, 50f), moves)
    }

    @Test
    fun aSidewaysSwipeIsNotScrolling() {
        drag.onTouch(moving = false, pointerCount = 1, x = 100f, y = 1000f)
        drag.onTouch(moving = true, pointerCount = 1, x = 400f, y = 1030f)
        assertEquals(emptyList<Float>(), moves)
    }

    @Test
    fun pinchingIsNotScrolling() {
        drag.onTouch(moving = false, pointerCount = 2, x = 500f, y = 1500f)
        drag.onTouch(moving = true, pointerCount = 2, x = 500f, y = 1300f)
        assertEquals(emptyList<Float>(), moves)
    }

    @Test
    fun aNewTouchStartsFromWhereItLandsSoThereIsNoJump() {
        drag.onTouch(moving = false, pointerCount = 1, x = 500f, y = 300f)
        drag.onTouch(moving = false, pointerCount = 1, x = 500f, y = 1800f)
        drag.onTouch(moving = true, pointerCount = 1, x = 500f, y = 1790f)
        assertEquals(listOf(-10f), moves)
    }
}
