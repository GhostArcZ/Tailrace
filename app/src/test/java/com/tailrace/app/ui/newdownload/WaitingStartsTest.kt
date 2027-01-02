package com.tailrace.app.ui.newdownload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitingStartsTest {
    @Test
    fun eachPlaceWaitsForItsOwnAnswerAndStartsOnce() {
        val waiting = WaitingStarts()
        val started = mutableListOf<String>()
        waiting.wait("browser") { started += "browser" }
        waiting.wait("sheet") { started += "sheet" }

        waiting.take("sheet")?.invoke()
        assertEquals(listOf("sheet"), started)
        assertNull("answered twice, started once", waiting.take("sheet"))
        assertTrue(waiting.isWaiting("browser"))

        waiting.take("browser")
        assertFalse("its screen is gone", waiting.isWaiting("browser"))
        assertEquals(listOf("sheet"), started)
    }
}
