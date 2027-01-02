package com.tailrace.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What the page's script hook may say, by the frame that says it. */
class PageReportTest {
    private val site = "https://site.example"
    private val top = "$site/watch"
    private val other = "https://ads.example"

    private fun form(to: String, body: String = "a=1") = """{"k":"f","u":"$to","x":"$body","p":"$top"}"""
    private fun window(to: String) = """{"k":"w","u":"$to","p":"$top"}"""

    @Test
    fun `a frame can't tell of a form for another site`() {
        assertNotNull(PageReport.heard(form("$site/export"), site, isMainFrame = true, top))
        assertNull(PageReport.heard(form("$site/export"), other, isMainFrame = false, top))
        assertNull(PageReport.heard(form("$site/export"), "null", isMainFrame = false, top))
        assertNotNull("its own site's", PageReport.heard(form("$other/get"), other, isMainFrame = false, top))
        assertNull("another port is another site", PageReport.heard(form("$other:8443/get"), other, isMainFrame = false, top))
    }

    @Test
    fun `a form is small`() {
        assertNotNull(PageReport.heard(form("$site/a", "x".repeat(65_536)), site, isMainFrame = true, top))
        assertNull(PageReport.heard(form("$site/a", "x".repeat(100_000)), site, isMainFrame = true, top))
    }

    @Test
    fun `only the page's own site says which window it opens`() {
        assertNotNull(PageReport.heard(window("$other/x"), site, isMainFrame = true, top))
        assertNotNull(PageReport.heard(window("$other/x"), site, isMainFrame = false, top))
        assertNull(PageReport.heard(window("$other/x"), other, isMainFrame = false, top))
    }

    @Test
    fun `a frame can't pass for another site's page`() {
        fun page(from: String, says: String) =
            PageReport.heard("""{"k":"m","u":"https://cdn.example/a.m3u8","p":"$says"}""", from, isMainFrame = false, top)?.page
        assertEquals("https://player.example/embed/4", page("https://player.example", "https://player.example/embed/4"))
        assertEquals("$other/", page(other, top))
        assertNull(page("null", top))
        assertNull("a frame the page wrote itself", page(site, "about:srcdoc"))
        assertEquals("$other/", page(other, "about:srcdoc"))
    }
}
