package com.tailrace.app.ui.downloads

import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.SortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class DownloadsUiStateTest {
    private val now = Instant.parse("2026-11-09T18:00:00Z")
    private val zone = ZoneOffset.UTC
    private val downloads = SampleData.downloads(now, zone)

    private fun build(filter: DownloadFilter = DownloadFilter.ALL, query: String = "") =
        buildDownloadsUiState(downloads, filter, query, now, zone)

    @Test
    fun sectionsInOrder() {
        assertEquals(
            listOf(SectionKind.IN_PROGRESS, SectionKind.TODAY, SectionKind.YESTERDAY, SectionKind.EARLIER),
            build().sections.map { it.kind },
        )
    }

    @Test
    fun inProgressKeepsItsOrderWhateverEachDownloadIsDoing() {
        val base = downloads.first()
        val rows = (1L..4L).map { base.copy(id = it, queueOrder = it, status = DownloadStatus.DOWNLOADING) }
        fun order(list: List<com.tailrace.app.domain.model.Download>) =
            buildDownloadsUiState(list, DownloadFilter.ALL, "", now, zone).sections.single().items.map { it.id }
        // Pause, resume (waits in line, connects), held back, failed: every row stays where it was.
        DownloadStatus.entries.filter { it != DownloadStatus.COMPLETED }.forEach { status ->
            rows.indices.forEach { changed ->
                val list = rows.mapIndexed { i, d -> if (i == changed) d.copy(status = status) else d }
                assertEquals("row ${changed + 1} $status", listOf(1L, 2L, 3L, 4L), order(list))
            }
        }
    }

    @Test
    fun inProgressFollowsTheQueueOrder() {
        val base = downloads.first()
        // Third in the Queue sheet was moved to the front.
        val rows = listOf(1L to 1L, 2L to 2L, 3L to 0L).map { (id, place) -> base.copy(id = id, queueOrder = place) }
        val ids = buildDownloadsUiState(rows, DownloadFilter.ALL, "", now, zone).sections.single().items.map { it.id }
        assertEquals(listOf(3L, 1L, 2L), ids)
    }

    @Test
    fun heroSumsActiveDownloads() {
        val hero = build().hero!!
        assertEquals(3, hero.activeCount)
        assertEquals(12_400_000, hero.bytesPerSecond)
        assertTrue(hero.canPauseAll)
    }

    @Test
    fun filtersAndQuery() {
        assertEquals(listOf(5L), build(DownloadFilter.FAILED).sections.flatMap { it.items }.map { it.id })
        assertEquals("what waits is active too", true, build(DownloadFilter.ACTIVE).visibleIds.containsAll(listOf(6L, 7L)))
        // Matches the host, not just the name.
        assertEquals(listOf(3L), build(query = "podcasts.example").sections.flatMap { it.items }.map { it.id })
    }

    @Test
    fun everyDownloadIsUnderOneFilterAndCounted() {
        DownloadStatus.entries.forEach { status ->
            val under = DownloadFilter.entries.filter { it != DownloadFilter.ALL && it.matches(status) }
            assertEquals(status.name, 1, under.size)
        }
        val counts = build().counts
        assertEquals(downloads.size, counts[DownloadFilter.ALL])
        assertEquals(downloads.size, counts.filterKeys { it != DownloadFilter.ALL }.values.sum())
        assertEquals("only what the search finds", 1, build(query = "podcasts.example").counts[DownloadFilter.ALL])
    }

    @Test
    fun aFilterWithNothingInItIsHiddenUnlessItIsOn() {
        val done = downloads.filter { it.status == DownloadStatus.COMPLETED }
        fun filters(on: DownloadFilter) = buildDownloadsUiState(done, on, "", now, zone).filters
        assertEquals(listOf(DownloadFilter.ALL, DownloadFilter.DONE), filters(DownloadFilter.ALL))
        assertEquals(listOf(DownloadFilter.ALL, DownloadFilter.DONE, DownloadFilter.FAILED), filters(DownloadFilter.FAILED))
    }

    @Test
    fun emptyListHasNoHero() {
        val state = buildDownloadsUiState(emptyList(), DownloadFilter.ALL, "", now, zone)
        assertTrue(state.hasNoDownloads)
        assertNull(state.hero)
        assertTrue(state.sections.isEmpty())
    }

    @Test
    fun notSelectingByDefault() {
        val state = build()
        assertNull(state.selection)
        assertFalse(state.selecting)
    }

    @Test
    fun selectionOnlyCountsRowsOnScreen() {
        // 5 is failed, 6 and 7 queued: with the Active filter, the checked 5 is out of sight.
        val state = buildDownloadsUiState(downloads, DownloadFilter.ACTIVE, "", now, zone, selected = setOf(5L, 6L))
        assertEquals(setOf(6L), state.selection)
        assertFalse(state.allSelected)
    }

    @Test
    fun allSelectedMeansEveryVisibleRow() {
        val queued = setOf(6L, 7L)
        val list = downloads.filter { it.id >= 5L }
        val state = buildDownloadsUiState(list, DownloadFilter.ACTIVE, "", now, zone, selected = queued + 5L)
        assertEquals(queued, state.selection)
        assertTrue(state.allSelected)
        assertEquals(listOf(6L, 7L), state.visibleIds)
    }

    @Test
    fun rowsThatDisappearDropOutOfTheSelection() {
        val remaining = downloads.filterNot { it.id == 6L }
        val state = buildDownloadsUiState(remaining, DownloadFilter.ALL, "", now, zone, selected = setOf(6L, 7L))
        assertEquals(setOf(7L), state.selection)
    }

    @Test
    fun selectingWithNothingCheckedIsStillSelecting() {
        val state = buildDownloadsUiState(downloads, DownloadFilter.ALL, "", now, zone, selected = emptySet())
        assertTrue(state.selecting)
        assertFalse(state.allSelected)
    }

    private fun finished(sort: SortOrder) = buildDownloadsUiState(downloads, DownloadFilter.ALL, "", now, zone, sort = sort)
        .sections.filter { it.kind != SectionKind.IN_PROGRESS }

    private val completed get() = downloads.filter { it.status == DownloadStatus.COMPLETED }

    @Test
    fun newestFirstKeepsTheDayGroups() {
        assertEquals(
            listOf(SectionKind.TODAY, SectionKind.YESTERDAY, SectionKind.EARLIER),
            finished(SortOrder.NEWEST).map { it.kind },
        )
    }

    @Test
    fun otherOrdersMakeOneFinishedListAndKeepInProgressOnTop() {
        SortOrder.entries.filter { it != SortOrder.NEWEST }.forEach { sort ->
            val state = buildDownloadsUiState(downloads, DownloadFilter.ALL, "", now, zone, sort = sort)
            assertEquals(listOf(SectionKind.IN_PROGRESS, SectionKind.COMPLETED), state.sections.map { it.kind })
            assertEquals(completed.map { it.id }.toSet(), state.sections.last().items.map { it.id }.toSet())
        }
    }

    @Test
    fun sortsFinishedByNameIgnoringCase() {
        val names = finished(SortOrder.NAME).single().items.map { it.fileName }
        assertEquals(names.sortedBy { it.lowercase() }, names)
    }

    @Test
    fun sortsFinishedBySizeLargestFirst() {
        val sizes = finished(SortOrder.SIZE).single().items.map { it.totalBytes ?: it.downloadedBytes }
        assertEquals(sizes.sortedDescending(), sizes)
    }

    @Test
    fun oldestIsTheReverseOfNewest() {
        val newest = completed.sortedByDescending { it.completedAt ?: it.createdAt }.map { it.id }
        assertEquals(newest.reversed(), finished(SortOrder.OLDEST).single().items.map { it.id })
    }

    @Test
    fun aDownloadOnlyFinishingAddsNoSpeedAndTheCardSaysSo() {
        val base = com.tailrace.app.domain.model.Download(
            id = 1, url = "https://example.com/a.bin", fileName = "a.bin", category = com.tailrace.app.domain.model.FileCategory.OTHER,
            status = DownloadStatus.DOWNLOADING, totalBytes = 100, downloadedBytes = 50, bytesPerSecond = 2_000_000, createdAt = now,
        )
        val finishing = base.copy(id = 2, status = DownloadStatus.PUBLISHING, downloadedBytes = 100, bytesPerSecond = 700_000)
        val both = heroSummary(listOf(base, finishing))!!
        assertEquals(2_000_000L, both.bytesPerSecond)
        assertTrue(both.moving)
        assertEquals(2, both.activeCount)
        val onlyFinishing = heroSummary(listOf(finishing))!!
        assertFalse(onlyFinishing.moving)
        assertEquals(0L, onlyFinishing.bytesPerSecond)
        assertNull(onlyFinishing.etaSeconds)
        assertNull(heroSummary(listOf(base.copy(status = DownloadStatus.PAUSED))))
    }

    @Test
    fun aFinishedTorrentStaysInItsDayWhileItSharesOrSavesAgain() {
        val torrent = downloads.first().copy(id = 100, kind = com.tailrace.app.domain.model.DownloadKind.TORRENT, completedAt = now.minusSeconds(60))
        fun sectionOf(d: com.tailrace.app.domain.model.Download) =
            buildDownloadsUiState(listOf(d), DownloadFilter.ALL, "", now, zone).sections.single().kind
        // Paused (finished), sharing, or saving its files again after sharing: Pause and Resume don't move it.
        assertEquals(SectionKind.TODAY, sectionOf(torrent.copy(status = DownloadStatus.COMPLETED)))
        assertEquals(SectionKind.TODAY, sectionOf(torrent.copy(status = DownloadStatus.SEEDING)))
        assertEquals(SectionKind.TODAY, sectionOf(torrent.copy(status = DownloadStatus.PUBLISHING)))
        // Downloading again, or sharing before it was ever finished (from an early version): in progress.
        assertEquals(SectionKind.IN_PROGRESS, sectionOf(torrent.copy(status = DownloadStatus.DOWNLOADING)))
        assertEquals(SectionKind.IN_PROGRESS, sectionOf(torrent.copy(status = DownloadStatus.SEEDING, completedAt = null)))
        // Paused from its notification, held back or starting again with everything here: stays put.
        val whole = torrent.copy(downloadedBytes = torrent.totalBytes!!)
        listOf(DownloadStatus.PAUSED, DownloadStatus.QUEUED, DownloadStatus.CONNECTING, DownloadStatus.WAITING_FOR_VPN, DownloadStatus.WAITING_FOR_NETWORK)
            .forEach { assertEquals(it.name, SectionKind.TODAY, sectionOf(whole.copy(status = it))) }
        // Part of it has to be fetched again, or it failed: in progress.
        assertEquals(SectionKind.IN_PROGRESS, sectionOf(whole.copy(status = DownloadStatus.PAUSED, downloadedBytes = torrent.totalBytes!! - 1)))
        assertEquals(SectionKind.IN_PROGRESS, sectionOf(whole.copy(status = DownloadStatus.FAILED)))
        // Any other download saving its file: in progress.
        assertEquals(SectionKind.IN_PROGRESS, sectionOf(torrent.copy(kind = com.tailrace.app.domain.model.DownloadKind.FILE, status = DownloadStatus.PUBLISHING)))
    }

    private fun inProgress(vararg status: DownloadStatus) =
        status.mapIndexed { i, s -> downloads.first().copy(id = i + 1L, queueOrder = i.toLong(), status = s) }

    @Test
    fun pauseAllAndResumeAllAreOfferedWhenThereIsSomethingForThem() {
        fun card(list: List<com.tailrace.app.domain.model.Download>, filter: DownloadFilter = DownloadFilter.ALL) =
            buildDownloadsUiState(list, filter, "", now, zone).hero?.canPauseAll
        fun ready(list: List<com.tailrace.app.domain.model.Download>, filter: DownloadFilter = DownloadFilter.ALL, query: String = "") =
            buildDownloadsUiState(list, filter, query, now, zone).let { it.canPauseAll to it.canResumeAll }

        // While something downloads, Pause all is on the speed card, whatever part of the list shows.
        assertEquals(true, card(inProgress(DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED)))
        assertEquals(true, card(inProgress(DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED), DownloadFilter.DONE))
        assertEquals("one has its own button", false, card(inProgress(DownloadStatus.DOWNLOADING)))
        assertEquals("nothing left to pause", false, card(inProgress(DownloadStatus.PUBLISHING, DownloadStatus.PAUSED)))
        assertEquals("one paused has its own button", false to false, ready(inProgress(DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED)))
        assertEquals(false to true, ready(inProgress(DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED, DownloadStatus.PAUSED)))
        // Nothing downloads, so there is no card: over the list.
        assertEquals(true to false, ready(inProgress(DownloadStatus.WAITING_FOR_NETWORK, DownloadStatus.QUEUED)))
        assertEquals(false to true, ready(inProgress(DownloadStatus.PAUSED, DownloadStatus.PAUSED)))
        assertEquals("nothing to pause or resume", false to false, ready(inProgress(DownloadStatus.FAILED, DownloadStatus.SCHEDULED)))
        assertEquals("one has its own button", false to false, ready(inProgress(DownloadStatus.DOWNLOADING)))
        assertEquals("not over a part of the list", false to false, ready(inProgress(DownloadStatus.PAUSED, DownloadStatus.PAUSED), DownloadFilter.ACTIVE))
        assertEquals("nor a search", false to false, ready(inProgress(DownloadStatus.PAUSED, DownloadStatus.PAUSED), query = downloads.first().fileName))
    }
}
