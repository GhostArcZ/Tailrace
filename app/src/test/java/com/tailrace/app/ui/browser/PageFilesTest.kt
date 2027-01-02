package com.tailrace.app.ui.browser

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageFilesTest {
    private fun text(url: String) = DataLink.decode(url)?.toString(Charsets.UTF_8)

    @Test
    fun dataLinksAreRead() {
        assertEquals("a,b\n1,2", text("data:text/csv;charset=utf-8,a%2Cb%0A1%2C2"))
        assertEquals("1+1 = 100%", text("data:,1+1 = 100%"))
        assertEquals("caf\u00e9 \u20ac", text("data:text/plain;charset=utf-8,caf%C3%A9 \u20ac"))
        assertEquals("caf\u00e9", text("data:text/plain;charset=utf-8,caf\u00e9"))
        assertEquals("hello", text("data:text/plain;base64,aGVsbG8="))
        assertEquals("hello", text("DATA:text/plain;BASE64,aGVs bG8"))
        assertEquals("hello", text("data:text/plain;base64,aGVsbG8%3D"))
        assertArrayEquals(byteArrayOf(-1, 0, 16), DataLink.decode("data:application/octet-stream,%FF%00%10"))
        assertNull(DataLink.decode("data:text/plain;base64,***"))
        assertNull(DataLink.decode("data:text/plain"))
    }

    @Test
    fun aDataLinkSaysItsType() {
        assertEquals("text/csv", DataLink.typeOf("data:text/csv;charset=utf-8,x"))
        assertEquals("image/png", DataLink.typeOf("data:image/PNG;base64,x"))
        assertNull(DataLink.typeOf("data:,x"))
        assertNull(DataLink.typeOf("data:;base64,x"))
    }

    @Test
    fun namesAreSafeAndComplete() {
        assertEquals("report.csv", PageFiles.nameFor("report.csv", "text/csv"))
        assertEquals("report.pdf", PageFiles.nameFor("report", "application/pdf"))
        assertEquals("passwd.pdf", PageFiles.nameFor("../../etc/passwd", "application/pdf"))
        assertEquals("download.png", PageFiles.nameFor(null, "image/png"))
        assertEquals("download", PageFiles.nameFor("  ", null))
    }

    @Test
    fun aFrameOffersOnlyWhatItsOwnSiteMade() {
        assertTrue(PageFiles.isOf("blob:https://a.example/1-2", "https://a.example"))
        assertFalse(PageFiles.isOf("blob:https://a.example/1-2", "https://ads.example"))
        assertFalse(PageFiles.isOf("blob:https://a.example.evil/1-2", "https://a.example"))
        assertTrue("a sandboxed frame's", PageFiles.isOf("blob:null/1-2", "null"))
        assertTrue("a file in the link itself is nobody's", PageFiles.isOf("data:,x", "https://a.example"))
    }

    @Test
    fun aLongLinkIsKnownByItsStartAndLength() {
        assertEquals("blob:https://a/1", PageFiles.keyOf("blob:https://a/1"))
        val long = "data:," + "x".repeat(1_000)
        assertEquals(long.take(512) + "#1006", PageFiles.keyOf(long))
    }

    @Test
    fun aSecondNoSoonAfterRefusesThePageUntilAnotherLoads() {
        val files = PageFiles()
        files.declined(1_000)
        assertFalse(files.refused)
        // Much later: the user made the page offer it again.
        files.declined(60_000)
        assertFalse(files.refused)
        files.declined(61_000)
        assertTrue(files.refused)
        files.pageStarted()
        assertFalse(files.refused)
        files.declined(62_000)
        assertFalse(files.refused)
    }
}
