package com.tailrace.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPaceTest {
    @Test
    fun `a quiet page is asked less often, until it changes`() {
        val pace = ScanPace()
        val often = pace.waitMs
        val quiet = VideoSources.readScan(null)
        repeat(10) { pace.heard(quiet) }
        assertTrue(pace.waitMs > often)
        pace.heard(quiet.copy(title = "Another"))
        assertEquals(often, pace.waitMs)
    }
}
