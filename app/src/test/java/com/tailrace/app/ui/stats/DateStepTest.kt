package com.tailrace.app.ui.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class DateStepTest {
    @Test
    fun everyBarHasItsDateWhereTheyFit() = assertEquals(1, dateStep(widest = 40f, column = 60f, gap = 6f, count = 8))

    @Test
    fun widerDatesSkipBarsInsteadOfTouching() {
        assertEquals(2, dateStep(widest = 50f, column = 34f, gap = 6f, count = 8))
        assertEquals(4, dateStep(widest = 90f, column = 34f, gap = 6f, count = 8))
    }

    @Test
    fun withRoomForOneOnlyTheLastHasIt() = assertEquals(8, dateStep(widest = 400f, column = 34f, gap = 6f, count = 8))
}
