package com.tailrace.app.ui.stats

import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** One week of the chart: from its Monday, and how much was downloaded in it. */
data class WeekBytes(val start: LocalDate, val bytes: Long)

/** A site and what came from it. */
/** [host]: null for torrents, which come from no site. */
data class SiteBytes(val host: String?, val bytes: Long, val files: Int)

/** A day and how much was downloaded on it. */
data class DayBytes(val day: LocalDate, val bytes: Long)

/** A file that stands out (the largest, the fastest), with the number that makes it stand out. */
data class Standout(val name: String, val value: Long)

/**
 * What the Statistics screen shows, from the finished downloads since [since] (the last time the
 * statistics were deleted; null: all of them). Deleting statistics touches no download or file:
 * it only moves [since].
 */
data class Statistics(
    val totalBytes: Long,
    val files: Int,
    /** Bytes per second over the time the finished downloads took; null when none says how long. */
    val averageSpeed: Long?,
    /** The last [WEEKS] weeks, oldest first, this week last. */
    val weeks: List<WeekBytes>,
    /** The sites most was downloaded from, most first. */
    val sites: List<SiteBytes>,
    val since: Instant? = null,
    /** The largest file (its size). */
    val largest: Standout? = null,
    /** The download that went fastest (its bytes per second). */
    val fastest: Standout? = null,
    /** How many sites anything came from. */
    val siteCount: Int = 0,
    /** The day most was downloaded on, and how much. */
    val busiestDay: DayBytes? = null,
    /** Total ads and trackers blocked by the Browser since stats were last reset. */
    val adsBlocked: Long = 0L,
) {
    val isEmpty: Boolean get() = files == 0 && adsBlocked == 0L

    companion object {
        const val WEEKS = 8
        const val SITES = 5

        /** A download quicker than this says nothing about speed (a few bytes, a cached file). */
        private const val MIN_TIMED_MS = 1_000L

        /** Whether [d] is finished, so that it has a part in them. */
        fun counts(d: Download): Boolean = d.status == DownloadStatus.COMPLETED || d.isFinishedTorrent

        fun of(downloads: List<Download>, today: LocalDate, zone: ZoneId, since: Instant? = null, adsBlocked: Long = 0L): Statistics {
            val done = downloads.filter { d ->
                counts(d) &&
                    (since == null || !(d.completedAt ?: d.createdAt).isBefore(since))
            }
            fun size(d: Download) = d.totalBytes ?: d.downloadedBytes
            val timed = done.mapNotNull { d ->
                val start = d.startedAt ?: return@mapNotNull null
                val end = d.completedAt ?: return@mapNotNull null
                // Without the time it was paused; for one from before that was counted, all of it.
                val ms = d.activeMs?.takeIf { it > 0 } ?: (end.toEpochMilli() - start.toEpochMilli())
                if (ms <= 0) null else Triple(d, size(d), ms)
            }
            val average = timed.takeIf { it.isNotEmpty() }?.let { list -> list.sumOf { it.second } * 1000 / list.sumOf { it.third }.coerceAtLeast(1) }
            val fastest = timed.filter { it.third >= MIN_TIMED_MS }
                .maxByOrNull { it.second * 1000 / it.third }
                ?.let { (d, bytes, ms) -> Standout(d.fileName, bytes * 1000 / ms) }
            val largest = done.maxByOrNull(::size)?.let { Standout(it.fileName, size(it)) }
            val thisWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val weeks = (WEEKS - 1 downTo 0).map { back ->
                val start = thisWeek.minusWeeks(back.toLong())
                val end = start.plusWeeks(1)
                WeekBytes(
                    start,
                    done.filter { d ->
                        val day = (d.completedAt ?: d.createdAt).atZone(zone).toLocalDate()
                        !day.isBefore(start) && day.isBefore(end)
                    }.sumOf(::size),
                )
            }
            val bySite = done.groupBy {
                it.host.removePrefix("www.").ifEmpty { if (it.kind == DownloadKind.TORRENT) null else "?" }
            }
            val sites = bySite
                .map { (host, list) -> SiteBytes(host, list.sumOf(::size), list.size) }
                .sortedByDescending { it.bytes }
                .take(SITES)
            val busiest = done.groupBy { (it.completedAt ?: it.createdAt).atZone(zone).toLocalDate() }
                .map { (day, list) -> DayBytes(day, list.sumOf(::size)) }
                .maxByOrNull { it.bytes }
            return Statistics(done.sumOf(::size), done.size, average, weeks, sites, since, largest, fastest, bySite.size, busiest, adsBlocked.coerceAtLeast(0L))
        }
    }
}
