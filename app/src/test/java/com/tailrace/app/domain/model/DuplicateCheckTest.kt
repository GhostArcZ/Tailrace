package com.tailrace.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DuplicateCheckTest {
    private fun download(
        id: Long,
        url: String,
        name: String,
        status: DownloadStatus = DownloadStatus.COMPLETED,
        created: Long = id,
    ) = Download(
        id = id,
        url = url,
        fileName = name,
        category = FileCategory.OTHER,
        status = status,
        totalBytes = null,
        downloadedBytes = 0,
        createdAt = Instant.ofEpochSecond(created),
    )

    @Test
    fun nothingWhenNothingMatches() {
        val list = listOf(download(1, "https://a.example/x.zip", "x.zip"))
        assertNull(DuplicateCheck.find(list, "https://a.example/y.zip", "y.zip"))
        assertNull(DuplicateCheck.find(emptyList(), "https://a.example/y.zip", "y.zip"))
    }

    @Test
    fun sameLinkIgnoresFragmentAndHostCase() {
        val list = listOf(download(1, "https://A.example/x.zip#top", "x.zip"))
        val found = DuplicateCheck.find(list, "https://a.example/x.zip", "other.zip")!!
        assertEquals(DuplicateKind.SAME_LINK, found.kind)
        assertEquals(1L, found.download.id)
    }

    @Test
    fun aDifferentQueryIsAnotherLink() {
        val list = listOf(download(1, "https://a.example/get?id=1", "get"))
        assertNull(DuplicateCheck.find(list, "https://a.example/get?id=2", "other"))
    }

    @Test
    fun sameNameFromAnotherLinkIgnoresCase() {
        val list = listOf(download(1, "https://a.example/x.zip", "Movie.MP4"))
        val found = DuplicateCheck.find(list, "https://b.example/v", "movie.mp4")!!
        assertEquals(DuplicateKind.SAME_NAME, found.kind)
    }

    @Test
    fun aLinkMatchBeatsANameMatch() {
        val list = listOf(
            download(1, "https://b.example/v", "movie.mp4", created = 9),
            download(2, "https://a.example/m", "other.mp4", created = 1),
        )
        val found = DuplicateCheck.find(list, "https://a.example/m", "movie.mp4")!!
        assertEquals(2L, found.download.id)
        assertEquals(DuplicateKind.SAME_LINK, found.kind)
    }

    @Test
    fun anUnfinishedMatchBeatsAFinishedOne() {
        val list = listOf(
            download(1, "https://a.example/x", "x", DownloadStatus.COMPLETED, created = 9),
            download(2, "https://a.example/x", "x", DownloadStatus.PAUSED, created = 1),
        )
        assertEquals(2L, DuplicateCheck.find(list, "https://a.example/x", "x")!!.download.id)
    }

    @Test
    fun theNewestOfSeveralFinishedMatchesWins() {
        val list = listOf(
            download(1, "https://a.example/x", "x", created = 1),
            download(2, "https://a.example/x", "x", created = 5),
        )
        assertEquals(2L, DuplicateCheck.find(list, "https://a.example/x", "x")!!.download.id)
    }

    @Test
    fun anEmptyNameMatchesNothing() {
        val list = listOf(download(1, "https://a.example/x", ""))
        assertNull(DuplicateCheck.find(list, "https://b.example/y", " "))
    }

    @Test
    fun magnetLinksMatchByInfoHashAcrossDifferentTrackers() {
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val existing = download(1, "magnet:?xt=urn:btih:$hash&dn=Alpha&tr=https://t1.example", "Alpha")
        val found = DuplicateCheck.find(
            listOf(existing),
            "magnet:?xt=urn:btih:${hash.uppercase()}&dn=Beta&tr=https://t2.example",
            "Beta",
        )!!
        assertEquals(DuplicateKind.SAME_LINK, found.kind)
        assertEquals(1L, found.download.id)
    }

    @Test
    fun aVideoIsKnownAgainOnItsPage() {
        val page = "https://films.example/watch/7"
        fun saved(id: Long, url: String, name: String) = download(id, url, name).copy(browserSession = BrowserSession(null, page))
        val list = listOf(saved(1, "https://cdn.example/7/master.m3u8?token=old", "The ridge.mp4"))
        val now = "https://cdn.example/7/master.m3u8?token=new"
        fun found(url: String, page: String?, name: String, only: Boolean) = DuplicateCheck.findVideo(list, url, page, name, only)?.id
        // The same link needs no page.
        assertEquals(1L, found("https://cdn.example/7/master.m3u8?token=old", null, "x", only = false))
        assertEquals("a new token", 1L, found(now, page, "x.mp4", only = true))
        assertEquals("another server, the same name", 1L, found("https://cdn2.example/7.mp4", page, "the ridge.mp4", only = true))
        assertNull("another page", found(now, "https://films.example/watch/8", "The ridge.mp4", only = true))
        // Among several, one address or one name may stand for many.
        assertEquals(1L, found(now, page, "The ridge.mp4", only = false))
        assertNull(found(now, page, "The valley.mp4", only = false))
        assertNull(found("https://cdn2.example/7.mp4", page, "The ridge.mp4", only = false))
    }

    @Test
    fun aFormSentWithOtherFieldsIsAnotherLink() {
        val first = download(1, "https://a.com/get#tailrace-form=aaa", "report.pdf")
        assertNull(DuplicateCheck.find(listOf(first), "https://a.com/get#tailrace-form=bbb", "other.pdf"))
        assertEquals(DuplicateKind.SAME_LINK, DuplicateCheck.find(listOf(first), "https://a.com/get#tailrace-form=aaa", "other.pdf")?.kind)
    }

    @Test
    fun manyLinksAreLookedUpInOneListAsOneIs() {
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val all = listOf(download(1, "https://a.example/x.zip#top", "x.zip"), download(2, "magnet:?xt=urn:btih:$hash&dn=A", "A").copy(kind = DownloadKind.TORRENT))
        val added = DuplicateCheck.Added(all)
        assertTrue(added.hasLink("https://a.example/x.zip"))
        assertFalse(added.hasLink("https://a.example/y.zip"))
        assertTrue(added.hasTorrent(hash.uppercase()))
        assertFalse(added.hasTorrent(hash.reversed()))
    }
}
