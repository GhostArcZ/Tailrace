package com.tailrace.app.ui.details

import org.junit.Assert.assertEquals
import org.junit.Test

class TorrentTabsTest {
    @Test
    fun pagesAreBuiltNearestFirstAndEachOnce() {
        assertEquals(listOf(1, 2, 3, 4, 5), buildOrder(0, 6))
        assertEquals(listOf(1, 3, 0, 4, 5), buildOrder(2, 6))
        assertEquals(listOf(4, 3, 2, 1, 0), buildOrder(5, 6))
        assertEquals(emptyList<Int>(), buildOrder(0, 1))
    }
}
