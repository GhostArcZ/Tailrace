package com.tailrace.app.ui

import androidx.compose.ui.graphics.Color
import com.tailrace.app.ui.components.ScreenColorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenColorStateTest {
    @Test
    fun `the colour stays while one of two screens is still there`() {
        val app = ScreenColorState()
        val first = ScreenColorState(app)
        val second = ScreenColorState(app)
        first.show(Color.Black)
        second.show(Color.Black)

        first.leave(Color.Black)

        assertNull(first.color)
        assertEquals(Color.Black, second.color)
        assertEquals(Color.Black, app.color)

        second.leave(Color.Black)

        assertNull(app.color)
    }

    @Test
    fun `the screen that came last counts`() {
        val app = ScreenColorState()
        app.show(Color.Black)
        app.show(Color.Blue)
        assertEquals(Color.Blue, app.color)
        app.leave(Color.Blue)
        assertEquals(Color.Black, app.color)
    }
}
