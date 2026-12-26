package com.tailrace.app.ui.downloads

import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.SortOrder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Every download is in one of the last three: what isn't finished and hasn't failed is active, also while it waits its turn. */
enum class DownloadFilter { ALL, ACTIVE, DONE, FAILED }

/** [COMPLETED] holds every finished download in one list, for the orders that aren't by date. */
enum class SectionKind { IN_PROGRESS, TODAY, YESTERDAY, EARLIER, COMPLETED }

data class DownloadSection(val kind: SectionKind, val items: List<Download>)

/**
 * Totals for the hero card. Only present while something is transferring. [moving]: some download
 * is receiving data; otherwise every active one is only finishing (joining, checking, saving), and
 * the card says so instead of showing a speed.
 */
data class HeroSummary(
    val bytesPerSecond: Long,
    val moving: Boolean = true,
    val activeCount: Int,
    val etaSeconds: Long?,
    /** "Pause all" on the card: with two or more downloads in progress, whatever the list shows. */
    val canPauseAll: Boolean = false,
)

sealed interface DownloadsUiState {
    data object Loading : DownloadsUiState

    data class Ready(
        val filter: DownloadFilter,
        /** How many downloads each filter has, of those that match the search. */
        val counts: Map<DownloadFilter, Int>,
        val query: String,
        val hero: HeroSummary?,
        val sections: List<DownloadSection>,
        /** The day the sections and the rows' times are told from. */
        val today: LocalDate,
        /** True when there are no downloads at all (not just none matching the filter). */
        val hasNoDownloads: Boolean,
        /**
         * Checked rows while selecting, null otherwise. Only rows on screen: anything checked
         * and then hidden by a filter or search is never counted or deleted.
         */
        val selection: Set<Long>? = null,
        val sort: SortOrder = SortOrder.NEWEST,
        /** The downloads waiting to start, first in line first (the Queue sheet). */
        val queue: List<Download> = emptyList(),
        /** Torrents held back until a VPN is connected: a banner says so. */
        val vpnWaiting: Int = 0,
        /**
         * "Pause all" and "Resume all" over the downloads in progress: offered with two or more to
         * pause or resume, when the whole list shows (they act on all of it, not on what a filter
         * leaves). Pause all is on the speed card instead while there is one ([HeroSummary.canPauseAll]).
         */
        val canPauseAll: Boolean = false,
        val canResumeAll: Boolean = false,
    ) : DownloadsUiState {
        /** The checked rows. */
        val selectedDownloads: List<Download>
            get() = selection?.let { ids -> sections.flatMap { it.items }.filter { it.id in ids } }.orEmpty()

        val selecting: Boolean get() = selection != null

        /** Every row on screen, in order. */
        val visibleIds: List<Long> get() = sections.flatMap { section -> section.items.map { it.id } }

        /** The filters worth showing: those with something in them, and the one that is on. */
        val filters: List<DownloadFilter>
            get() = DownloadFilter.entries.filter { it == DownloadFilter.ALL || it == filter || (counts[it] ?: 0) > 0 }

        val allSelected: Boolean get() = selection != null && selection.size == visibleIds.size && visibleIds.isNotEmpty()
    }
}

fun DownloadFilter.matches(status: DownloadStatus): Boolean = when (this) {
    DownloadFilter.ALL -> true
    DownloadFilter.ACTIVE -> !status.isFinished && !status.isProblem
    DownloadFilter.DONE -> status == DownloadStatus.COMPLETED
    DownloadFilter.FAILED -> status.isProblem
}

fun buildDownloadsUiState(
    downloads: List<Download>,
    filter: DownloadFilter,
    query: String,
    now: Instant,
    zone: ZoneId,
    selected: Set<Long>? = null,
    sort: SortOrder = SortOrder.NEWEST,
): DownloadsUiState.Ready {
    val hero = heroSummary(downloads)
    val needle = query.trim()
    val found = if (needle.isEmpty()) {
        downloads
    } else {
        downloads.filter { it.fileName.contains(needle, ignoreCase = true) || it.host.contains(needle, ignoreCase = true) }
    }
    val visible = found.filter { filter.matches(it.status) }
    // A finished torrent stays with the finished ones whatever it does next: Pause and Resume don't move it.
    val (finished, inProgress) = visible.partition { it.staysWithFinished }
    val today = now.atZone(zone).toLocalDate()
    // Newest first is grouped by day; any other order is one list, since days would be out of order.
    val byDay = (if (sort == SortOrder.NEWEST) finished.sortedByDescending { it.completedAt ?: it.createdAt } else emptyList())
        .groupBy { download ->
            when ((download.completedAt ?: download.createdAt).atZone(zone).toLocalDate()) {
                today -> SectionKind.TODAY
                today.minusDays(1) -> SectionKind.YESTERDAY
                else -> SectionKind.EARLIER
            }
        }
    val sections = buildList {
        if (inProgress.isNotEmpty()) {
            // By place in line (the order they were added, or the one set in the Queue sheet), never by
            // state: a row stays where it is when it is paused, resumed, held back or fails.
            add(DownloadSection(SectionKind.IN_PROGRESS, inProgress.sortedWith(compareBy({ it.queueOrder }, { it.id }))))
        }
        if (sort == SortOrder.NEWEST) {
            listOf(SectionKind.TODAY, SectionKind.YESTERDAY, SectionKind.EARLIER).forEach { kind ->
                byDay[kind]?.let { add(DownloadSection(kind, it)) }
            }
        } else if (finished.isNotEmpty()) {
            add(DownloadSection(SectionKind.COMPLETED, finished.sortedWith(sort.downloadComparator())))
        }
    }
    val offersAll = filter == DownloadFilter.ALL && needle.isEmpty() && inProgress.size >= 2
    val visibleIds = visible.mapTo(HashSet()) { it.id }
    return DownloadsUiState.Ready(
        filter = filter,
        counts = DownloadFilter.entries.associateWith { f -> found.count { f.matches(it.status) } },
        query = query,
        hero = hero,
        sections = sections,
        today = today,
        hasNoDownloads = downloads.isEmpty(),
        selection = selected?.intersect(visibleIds),
        sort = sort,
        queue = downloads.filter { it.status == DownloadStatus.QUEUED || it.status.isWaitingForCondition }
            .sortedWith(compareBy<Download> { it.queueOrder }.thenBy { it.id }),
        vpnWaiting = downloads.count { it.status == DownloadStatus.WAITING_FOR_VPN },
        canPauseAll = offersAll && hero == null && inProgress.any { it.status.canPause },
        canResumeAll = offersAll && inProgress.count { it.status == DownloadStatus.PAUSED } >= 2,
    )
}

fun heroSummary(downloads: List<Download>): HeroSummary? {
    val active = downloads.filter { it.status.isTransferring }
    if (active.isEmpty()) return null
    // Only what is receiving data has a speed: one that is only finishing (its data all in) adds
    // nothing, rather than its last speed winding down.
    val moving = active.filter { it.status == DownloadStatus.CONNECTING || it.status == DownloadStatus.DOWNLOADING }
    val speed = moving.sumOf { it.bytesPerSecond }
    // All done when the last one is: the longest of their (steadily counting) times left, once
    // each moving download has one.
    val etas = moving.map { it.etaSeconds }
    return HeroSummary(
        bytesPerSecond = speed,
        moving = moving.isNotEmpty(),
        activeCount = active.size,
        etaSeconds = if (etas.isNotEmpty() && etas.all { it != null }) etas.maxOf { it ?: 0 } else null,
        canPauseAll = downloads.count { !it.staysWithFinished } >= 2 && downloads.any { it.status.canPause && !it.staysWithFinished },
    )
}

/** Paused or failed: "Resume" on several downloads goes on with it. */
val Download.canResumeSelected: Boolean get() = status == DownloadStatus.PAUSED || status == DownloadStatus.FAILED

/** Its one finished file, for sharing several at once: not a torrent's folder, which no app takes. */
val Download.canShareFile: Boolean
    get() = status.isFinished && fileLocation != null && torrent?.rootFolder == null

private fun SortOrder.downloadComparator(): Comparator<Download> = when (this) {
    SortOrder.NEWEST -> compareByDescending<Download> { it.completedAt ?: it.createdAt }
    SortOrder.OLDEST -> compareBy<Download> { it.completedAt ?: it.createdAt }
    SortOrder.NAME -> compareBy<Download, String>(String.CASE_INSENSITIVE_ORDER) { it.fileName }
    SortOrder.SIZE -> compareByDescending<Download> { it.totalBytes ?: it.downloadedBytes }
}.thenBy { it.id }
