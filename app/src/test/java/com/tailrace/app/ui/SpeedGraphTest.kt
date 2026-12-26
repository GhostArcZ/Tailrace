package com.tailrace.app.ui

import androidx.compose.ui.geometry.Size
import com.tailrace.app.ui.components.speedPoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedGraphTest {
    private val size = Size(590f, 100f)

    @Test
    fun theNewestIsAtTheEndAndAMinuteFillsTheWidth() {
        val few = speedPoints(listOf(1, 2, 4), size, rtl = false)
        assertEquals(listOf(570f, 580f, 590f), few.map { it.x })
        assertTrue("faster is higher", few[2].y < few[1].y && few[2].y > 0f)
        assertEquals(0f, speedPoints(List(60) { 5L }, size, rtl = false).first().x)
    }

    @Test
    fun rightToLeftItRunsTheOtherWay() {
        assertEquals(listOf(10f, 0f), speedPoints(listOf(3, 3), size, rtl = true).map { it.x })
    }

    @Test
    fun nothingToDrawWithoutTwoSecondsOrAnySpeed() {
        assertTrue(speedPoints(emptyList(), size, false).isEmpty())
        assertTrue(speedPoints(listOf(5), size, false).isEmpty())
        assertTrue(speedPoints(listOf(0, 0, 0), size, false).isEmpty())
    }
}
