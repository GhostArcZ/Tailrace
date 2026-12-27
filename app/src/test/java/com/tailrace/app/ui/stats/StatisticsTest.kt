package com.tailrace.app.ui.stats

import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class StatisticsTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 25) // a Wednesday

    private fun done(id: Long, url: String, bytes: Long, day: LocalDate, seconds: Long = 10) = Download(
        id = id, url = url, fileName = "f$id", category = FileCategory.OTHER, status = DownloadStatus.COMPLETED,
        totalBytes = bytes, downloadedBytes = bytes,
        createdAt = day.atStartOfDay(zone).toInstant(),
        startedAt = day.atStartOfDay(zone).toInstant(),
        completedAt = day.atStartOfDay(zone).toInstant().plusSeconds(seconds),
    )

    @Test
    fun finishedDownloadsAddUpByWeekAndSite() {
        val list = listOf(
            done(1, "https://www.a.example/x", 1_000, today),
            done(2, "https://a.example/y", 3_000, today.minusDays(1)),
            done(3, "https://b.example/z", 500, today.minusWeeks(3)),
            done(4, "https://c.example/old", 9_999, today.minusWeeks(20)),
            done(5, "https://a.example/w", 7, today).copy(status = DownloadStatus.PAUSED),
        )
        val s = Statistics.of(list, today, zone)
        assertEquals(4, s.files)
        assertEquals(14_499, s.totalBytes)
        assertEquals(8, s.weeks.size)
        assertEquals(LocalDate.of(2026, 11, 23), s.weeks.last().start)
        // This week: today and Tuesday; three weeks ago: one; twenty weeks ago is off the chart.
        assertEquals(4_000, s.weeks.last().bytes)
        assertEquals(500, s.weeks[s.weeks.size - 4].bytes)
        assertEquals("c.example", s.sites.first().host)
        assertEquals(4_000, s.sites.first { it.host == "a.example" }.bytes)
        assertTrue(s.averageSpeed!! > 0)
    }

    @Test
    fun nothingFinishedIsEmpty() {
        assertTrue(Statistics.of(emptyList(), today, zone).isEmpty)
    }

    @Test
    fun deletedStatisticsCountOnlyWhatFinishedAfterwards() {
        val list = listOf(
            done(1, "https://a.example/x", 1_000, today.minusDays(3)),
            done(2, "https://b.example/y", 5_000_000, today, seconds = 4),
            done(3, "https://b.example/z", 2_000, today, seconds = 1),
        )
        val since = today.minusDays(1).atStartOfDay(zone).toInstant()
        val s = Statistics.of(list, today, zone, since)
        assertEquals(2, s.files)
        assertEquals(5_002_000, s.totalBytes)
        assertEquals(since, s.since)
        assertEquals(1, s.siteCount)
        assertEquals(Standout("f2", 5_000_000), s.largest)
        // The fastest: 5 MB in 4 s (the 2 KB one in 1 s is slower).
        assertEquals(Standout("f2", 1_250_000), s.fastest)
        assertEquals(DayBytes(today, 5_002_000), s.busiestDay)
        // Deleted later than anything finished: nothing to show, though every download is still there.
        assertTrue(Statistics.of(list, today, zone, today.plusDays(1).atStartOfDay(zone).toInstant()).isEmpty)
    }

    @Test
    fun seedingTorrentsAndBlockedAdsAreCounted() {
        val torrent = done(1, "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567", 4_000, today)
            .copy(
                kind = com.tailrace.app.domain.model.DownloadKind.TORRENT,
                status = DownloadStatus.SEEDING,
                torrent = com.tailrace.app.domain.model.TorrentState(
                    infoHash = "0123456789abcdef0123456789abcdef01234567",
                    files = emptyList(),
                ),
            )
        val s = Statistics.of(listOf(torrent), today, zone, adsBlocked = 42)
        assertEquals(1, s.files)
        assertEquals(4_000, s.totalBytes)
        assertNull("named on the screen, in its language", s.sites.single().host)
        assertEquals(42L, s.adsBlocked)
        assertEquals(false, Statistics.of(emptyList(), today, zone, adsBlocked = 5).isEmpty)
    }

    @Test
    fun theTimeADownloadWasPausedIsNoneOfItsSpeed() {
        // An hour from start to end, of which it ran ten seconds.
        val paused = done(1, "https://a.example/x", 10_000_000, today, seconds = 3_600).copy(activeMs = 10_000)
        assertEquals(1_000_000L, Statistics.of(listOf(paused), today, zone).averageSpeed)
        assertEquals(1_000_000L, Statistics.of(listOf(paused), today, zone).fastest?.value)
        // From before that was counted: all of it.
        assertEquals(2_777L, Statistics.of(listOf(paused.copy(activeMs = null)), today, zone).averageSpeed)
    }
}
