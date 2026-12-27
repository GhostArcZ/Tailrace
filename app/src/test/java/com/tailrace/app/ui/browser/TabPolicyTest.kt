package com.tailrace.app.ui.browser

import com.tailrace.app.ui.browser.TabPolicy.Entry
import com.tailrace.app.ui.browser.TabPolicy.Live
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TabPolicyTest {
    @Test
    fun noWebViewIsLetGoOfWhileThereIsRoom() {
        val live = (1L..4L).map { Live(it, lastShown = it, onScreen = false) }
        assertEquals(emptyList<Long>(), TabPolicy.toLetGo(live, max = 4))
    }

    @Test
    fun theLeastRecentlyShownAreLetGoOfFirst() {
        val live = listOf(Live(1, 50, false), Live(2, 10, false), Live(3, 30, false), Live(4, 40, false), Live(5, 20, false), Live(6, 60, false))
        assertEquals(listOf(2L, 5L), TabPolicy.toLetGo(live, max = 4))
    }

    @Test
    fun theTabOnScreenAndTheOneAboutToBeShownKeepTheirs() {
        val live = listOf(Live(1, 10, onScreen = true), Live(2, 20, false), Live(3, 30, false))
        // 1 is on a screen and 2 is about to be: 3 goes, though it was shown more recently.
        assertEquals(listOf(3L), TabPolicy.toLetGo(live, keep = 2, max = 2))
    }

    @Test
    fun whenOnlyKeptOnesAreLeftNoneIsLetGoOf() {
        val live = listOf(Live(1, 10, onScreen = true), Live(2, 20, false))
        assertEquals(emptyList<Long>(), TabPolicy.toLetGo(live, keep = 2, max = 1))
    }

    @Test
    fun aTabFromTheStartScreenGoesAtTheEnd() {
        val tabs = listOf(Entry(1, null), Entry(2, null))
        assertEquals(2, TabPolicy.insertAt(tabs, openerId = null))
    }

    @Test
    fun aLinkOpenedInANewTabGoesRightAfterItsPage() {
        val tabs = listOf(Entry(1, null), Entry(2, null), Entry(3, null))
        assertEquals(1, TabPolicy.insertAt(tabs, openerId = 1))
    }

    @Test
    fun linksOpenedOneAfterAnotherStayInThatOrder() {
        // Tab 1 opened 4 and 5 already; the next one from 1 goes after them, before 2.
        val tabs = listOf(Entry(1, null), Entry(4, 1), Entry(5, 1), Entry(2, null))
        assertEquals(3, TabPolicy.insertAt(tabs, openerId = 1))
    }

    @Test
    fun anOpenerThatIsGoneMeansTheEnd() {
        val tabs = listOf(Entry(1, null))
        assertEquals(1, TabPolicy.insertAt(tabs, openerId = 9))
    }

    @Test
    fun closingATabShowsItsOpenerWhileItIsOpenElseTheStartScreen() {
        assertEquals(1L, TabPolicy.afterClosing(openerId = 1, remaining = listOf(1, 3)))
        assertEquals(null, TabPolicy.afterClosing(openerId = 2, remaining = listOf(1, 3)))
        assertEquals(null, TabPolicy.afterClosing(openerId = null, remaining = listOf(1, 3)))
    }

    @Test
    fun theCountFitsTheSquare() {
        assertEquals("1", TabPolicy.countLabel(1))
        assertEquals("99", TabPolicy.countLabel(99))
        assertEquals("∞", TabPolicy.countLabel(100))
    }

    @Test
    fun savedTabsComeBackWithTheirTitlesAndTheShownOne() {
        val saved = TabPolicy.restore(listOf("https://a.example/", "https://b.example/"), listOf("A", ""), 1)
        assertEquals(listOf("https://a.example/", "https://b.example/"), saved.urls)
        assertEquals(listOf("A", null), saved.titles)
        assertEquals(1, saved.current)
    }

    @Test
    fun savedTabsThatDoNotFitTogetherAreReadCarefully() {
        assertEquals(TabPolicy.Saved(emptyList(), emptyList(), -1), TabPolicy.restore(null, null, null))
        // Titles of another length are dropped, a shown index out of range is the start screen.
        val saved = TabPolicy.restore(listOf("https://a.example/"), listOf("A", "B"), 4)
        assertEquals(listOf<String?>(null), saved.titles)
        assertEquals(-1, saved.current)
    }

    /** More than about a megabyte handed to the system as the app leaves the screen ends it. */
    @Test
    fun whatIsSavedOfTheTabsStaysSmall() {
        val plain = listOf("https://example.com/a?b=c#d", "")
        assertEquals(plain, TabPolicy.urlsToSave(plain))
        val long = "x".repeat(1_000_000)
        assertEquals(
            listOf("https://example.com/editor", "https://example.com/", ""),
            TabPolicy.urlsToSave(listOf("https://example.com/editor#$long", "https://example.com/?q=$long", "data:text/html,$long")),
        )
        val many = TabPolicy.urlsToSave(List(500) { "https://example.com/" + "y".repeat(5_000) })
        assertEquals(500, many.size)
        assertTrue(many.sumOf { it.length } < 150_000)
        assertEquals(100, TabPolicy.titleToSave(long).length)
    }
}
