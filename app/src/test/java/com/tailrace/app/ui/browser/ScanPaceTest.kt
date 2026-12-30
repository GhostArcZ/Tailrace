package com.tailrace.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPaceTest {
    @Test
    fun `a quiet page is asked less often, until it changes`() {
        val pace = ScanPace()
        val quiet = VideoSources.readScan(null)
        repeat(3) { pace.heard(quiet) }
        val often = pace.waitMs
        repeat(10) { pace.heard(quiet) }
        assertTrue(pace.waitMs > often)
        pace.heard(quiet.copy(title = "Another"))
        assertEquals(often, pace.waitMs)
    }

    /** A new page after a quiet one isn't kept waiting by it. */
    @Test
    fun `a page that has just come is asked more often at first`() {
        val pace = ScanPace()
        val first = pace.waitMs
        val quiet = VideoSources.readScan(null)
        repeat(10) { pace.heard(quiet) }
        val seldom = pace.waitMs
        pace.again()
        assertEquals(first, pace.waitMs)
        repeat(3) { pace.heard(quiet) }
        assertTrue(pace.waitMs in first + 1 until seldom)
    }
}
