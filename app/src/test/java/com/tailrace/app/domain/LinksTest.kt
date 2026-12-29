package com.tailrace.app.domain

import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.Links
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinksTest {
    @Test
    fun acceptsHttpAndHttpsWithHost() {
        assertEquals("https://a.com/x", Links.normalize("  https://a.com/x  "))
        assertEquals("http://a.com", Links.normalize("http://a.com"))
    }

    @Test
    fun acceptsCharactersRealLinksUse() {
        // java.net.URI rejects all of these; servers and browsers don't.
        assertEquals("https://a.com/files/[2024]/report.pdf", Links.normalize("https://a.com/files/[2024]/report.pdf"))
        assertEquals("https://a.com/d?name=a|b&x={1}", Links.normalize("https://a.com/d?name=a|b&x={1}"))
        assertEquals("https://a.com/música.mp3", Links.normalize("https://a.com/música.mp3"))
        assertEquals("report [final].pdf", Links.fileNameFrom("https://a.com/files/report%20[final].pdf"))
    }

    @Test
    fun rejectsOtherInput() {
        assertNull(Links.normalize(""))
        assertNull(Links.normalize("ftp://a.com/x"))
        assertNull(Links.normalize("a.com/x"))
        assertNull(Links.normalize("https://"))
        assertNull(Links.normalize("https://?q=1"))
        assertNull(Links.normalize("https://a b.com/x"))
    }

    @Test
    fun fileNameFromPath() {
        assertEquals("mountain-trail-4k.mp4", Links.fileNameFrom("https://cdn.example.com/media/mountain-trail-4k.mp4?sig=1"))
        assertEquals("My File.pdf", Links.fileNameFrom("https://x.com/docs/My%20File.pdf"))
        assertEquals("x.com", Links.fileNameFrom("https://x.com/"))
    }

    @Test
    fun categoryFromMimeThenExtension() {
        assertEquals(FileCategory.VIDEO, FileCategory.of("video/mp4", "a"))
        assertEquals(FileCategory.DOCUMENT, FileCategory.of("text/plain; charset=utf-8", "a"))
        assertEquals(FileCategory.DOCUMENT, FileCategory.of("application/pdf", "a"))
        assertEquals(FileCategory.APP, FileCategory.of(null, "notes.APK"))
        assertEquals(FileCategory.ARCHIVE, FileCategory.of("application/octet-stream", "assets.zip"))
        assertEquals(FileCategory.OTHER, FileCategory.of(null, "README"))
    }
}

class SharedTextTest {
    @Test
    fun aLinkTooLongToKeepIsNoLink() {
        assertNull(Links.normalize("https://e.example/" + "a".repeat(1_000_000)))
        assertEquals(10_018, Links.normalize("https://e.example/" + "a".repeat(10_000))?.length)
    }

    @Test
    fun findsTheLinkInSharedText() {
        assertEquals("https://example.com/a.iso", Links.firstUrlIn("Grab it here: https://example.com/a.iso."))
        assertEquals("http://x.org/f?id=1&k=2", Links.firstUrlIn("(see http://x.org/f?id=1&k=2)"))
        assertEquals("https://a.com/x", Links.firstUrlIn("https://a.com/x"))
        assertNull(Links.firstUrlIn("no links here"))
    }

    @Test
    fun aClosingBracketOpenedInTheLinkStays() {
        assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", Links.firstUrlIn("https://en.wikipedia.org/wiki/Foo_(bar)"))
        assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", Links.firstUrlIn("(see https://en.wikipedia.org/wiki/Foo_(bar))."))
        assertEquals("https://a.com/f[1]", Links.firstUrlIn("https://a.com/f[1], and more"))
        assertEquals(listOf("https://a.com/x_(1)", "https://b.com/y"), Links.allUrlsIn("[https://a.com/x_(1)] (https://b.com/y)!"))
    }

    @Test
    fun filesThatAreZipsInsideKeepTheirKind() {
        assertEquals(FileCategory.DOCUMENT, FileCategory.of("application/epub+zip", "book"))
        assertEquals(FileCategory.DOCUMENT, FileCategory.of("application/zip", "report.docx"))
        assertEquals(FileCategory.APP, FileCategory.of("application/zip", "app.apk"))
        assertEquals(FileCategory.ARCHIVE, FileCategory.of("application/zip", "photos.zip"))
        assertEquals(FileCategory.ARCHIVE, FileCategory.of("application/zip", "photos"))
    }

    @Test
    fun magnetAndWebLinksInOneText() {
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val magnet = "magnet:?xt=urn:btih:$hash&dn=A&tr=http://tracker.example/announce"
        val text = "$magnet, https://a.example/1.zip.\nagain magnet:?xt=urn:btih:${hash.uppercase()}&dn=B and magnet:?dn=nothing"
        // Its tracker's address is part of the magnet link, and one torrent is one link.
        assertEquals(listOf(magnet, "https://a.example/1.zip"), Links.allLinksIn(text))
        assertEquals(listOf(magnet), Links.allLinksIn("Get it: $magnet"))
        // A name that isn't encoded cuts the link short; its trackers still aren't links.
        val raw = "magnet:?xt=urn:btih:$hash&dn=Don't Look Up&tr=http://tracker.example/announce&ws.1=https://seed.example/a"
        assertEquals(1, Links.allLinksIn(raw).size)
    }

    @Test
    fun aBracketAfterALinkIsItsOwnOnlyWhenOpenedThere() {
        assertEquals("https://e.example/Foo_(bar)", Links.firstUrlIn("(see https://e.example/Foo_(bar))."))
        assertEquals("https://e.example/a[1]{2}", Links.firstUrlIn("https://e.example/a[1]{2}]}!"))
    }

    @Test(timeout = 5_000)
    fun veryLongPunctuationIsReadAtOnce() {
        assertEquals("https://e.example/a", Links.firstUrlIn("https://e.example/a" + ")".repeat(200_000)))
    }

    @Test
    fun anApostropheInALinkIsPartOfIt() {
        val link = "https://example.com/files/it's%20here.zip"
        assertEquals(listOf(link), Links.allLinksIn(link))
        assertEquals(listOf(link, "https://b.example/2.zip"), Links.allLinksIn("$link\nhttps://b.example/2.zip"))
        // Around a link it is a quotation mark.
        assertEquals(listOf("https://a.example/1.zip", "https://b.example/2.zip"), Links.allLinksIn("['https://a.example/1.zip', 'https://b.example/2.zip']"))
        assertEquals("https://a.example/1.zip", Links.firstUrlIn("Bob's 'https://a.example/1.zip'"))
        val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Don't&tr=http://tracker.example/announce"
        assertEquals(listOf(magnet), Links.allLinksIn(magnet))
        assertEquals(magnet, com.tailrace.app.domain.model.MagnetLinks.find("Get $magnet now"))
    }

    @Test
    fun aPlusInAPathIsAPlus() {
        assertEquals("c++ guide.pdf", Links.decodeSegment("c++%20guide.pdf"))
        assertNull(Links.decodeSegment("100%"))
    }
}
