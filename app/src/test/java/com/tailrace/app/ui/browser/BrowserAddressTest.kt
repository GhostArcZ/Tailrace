package com.tailrace.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserAddressTest {
    @Test
    fun `a full link is loaded as typed`() {
        assertEquals("https://example.com/a?b=1", BrowserAddress.resolve("  https://example.com/a?b=1 "))
        assertEquals("http://example.com/file.zip", BrowserAddress.resolve("http://example.com/file.zip"))
    }

    @Test
    fun `a bare host gets https`() {
        assertEquals("https://example.com", BrowserAddress.resolve("example.com"))
        assertEquals("https://www.example.com/dl/file.zip", BrowserAddress.resolve("www.example.com/dl/file.zip"))
        assertEquals("https://example.com:8443/x", BrowserAddress.resolve("example.com:8443/x"))
    }

    @Test
    fun `local addresses get http`() {
        assertEquals("http://localhost:8080", BrowserAddress.resolve("localhost:8080"))
        assertEquals("http://192.168.1.10:8000/files", BrowserAddress.resolve("192.168.1.10:8000/files"))
        assertEquals("http://nas.local/share", BrowserAddress.resolve("nas.local/share"))
    }

    @Test
    fun `words are a search`() {
        val url = BrowserAddress.resolve("ubuntu 24.04 iso")!!
        assertTrue(url, url.startsWith("https://duckduckgo.com/?q=ubuntu"))
        assertTrue(url, url.contains("iso"))
        assertTrue(BrowserAddress.resolve("ubuntu")!!.startsWith("https://duckduckgo.com/"))
    }

    @Test
    fun `search text is encoded`() {
        val url = BrowserAddress.resolve("a&b=c d")!!
        assertEquals("https://duckduckgo.com/?q=a%26b%3Dc%20d", url)
    }

    @Test
    fun `other schemes are never loaded`() {
        for (input in listOf("javascript:alert(1)", "file:///sdcard/x.html", "mailto:a@b.com", "intent://x#Intent;end", "about:blank")) {
            val url = BrowserAddress.resolve(input)!!
            assertTrue("$input -> $url", url.startsWith("https://duckduckgo.com/"))
        }
    }

    @Test
    fun `user info does not make a host`() {
        // "example.com@evil.example" would show one host and load another.
        assertTrue(BrowserAddress.resolve("example.com@evil.example")!!.startsWith("https://duckduckgo.com/"))
    }

    @Test
    fun `blank is nothing`() {
        assertNull(BrowserAddress.resolve("   "))
    }

    @Test
    fun `display drops the scheme and www`() {
        assertEquals("example.com/a", BrowserAddress.display("https://www.example.com/a"))
        assertEquals("example.com", BrowserAddress.display("http://example.com/"))
    }

    @Test
    fun `the bar never hides whose page it is`() {
        assertEquals("example.com/a", BrowserAddress.inBar("https://www.example.com/a"))
        assertEquals("…evil.example/login", BrowserAddress.inBar("https://accounts.bank.example.secure-session.evil.example/login"))
        assertEquals("…shop.example.co.uk?a=b", BrowserAddress.inBar("https://a-rather-long-subdomain.shop.example.co.uk/?a=b".replace("/?", "?")))
        assertEquals("…a-very-long-name-of-a-site-indeed.co.uk", BrowserAddress.inBar("https://m.a-very-long-name-of-a-site-indeed.co.uk/"))
        assertEquals("a-very-long-name-of-a-site-indeed.example", BrowserAddress.inBar("https://a-very-long-name-of-a-site-indeed.example/"))
    }

    @Test
    fun `search respects chosen search engine`() {
        assertEquals("https://duckduckgo.com/?q=linux", BrowserAddress.resolve("linux", com.tailrace.app.domain.model.SearchEngine.DUCKDUCKGO))
        assertEquals("https://www.google.com/search?q=linux", BrowserAddress.resolve("linux", com.tailrace.app.domain.model.SearchEngine.GOOGLE))
        assertEquals("https://search.brave.com/search?q=linux", BrowserAddress.resolve("linux", com.tailrace.app.domain.model.SearchEngine.BRAVE))
        assertEquals("https://www.startpage.com/sp/search?query=linux", BrowserAddress.resolve("linux", com.tailrace.app.domain.model.SearchEngine.STARTPAGE))
        assertEquals("https://www.qwant.com/?q=linux", BrowserAddress.resolve("linux", com.tailrace.app.domain.model.SearchEngine.QWANT))
    }
}

class DesktopUserAgentTest {
    @org.junit.Test
    fun aPhoneBrowserBecomesADesktopOne() {
        val phone = "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        org.junit.Assert.assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            BrowserWebView.desktopUserAgent(phone),
        )
    }
}
