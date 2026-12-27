package com.tailrace.app.data.sample

import com.tailrace.app.domain.model.CategoryUsage
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.LinkEntry
import com.tailrace.app.domain.model.LinkReason
import com.tailrace.app.domain.model.SegmentProgress
import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.domain.model.StoredFile
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Sample downloads, used only by previews and tests.
 */
object SampleData {
    private const val MB = 1_000_000L
    private const val GB = 1_000_000_000L

    fun downloads(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): List<Download> {
        val today = ZonedDateTime.ofInstant(now, zone).toLocalDate()
        fun todayAt(hour: Int, minute: Int): Instant {
            val at = today.atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant()
            return if (at.isAfter(now)) now.minus(Duration.ofMinutes(5)) else at
        }
        val started = now.minus(Duration.ofMinutes(4))
        // 780 MB of 1.2 GB at 64%, as in the design.
        val trailSegments = segments(1_218 * MB, listOf(1f, 1f, 0.82f, 0.70f, 0.58f, 0.46f, 0.30f, 0.26f))
        return listOf(
            Download(
                id = 1,
                url = "https://cdn.example.com/media/mountain-trail-4k.mp4",
                fileName = "mountain-trail-4k.mp4",
                category = FileCategory.VIDEO,
                status = DownloadStatus.DOWNLOADING,
                totalBytes = 1_218 * MB,
                downloadedBytes = trailSegments.sumOf { it.written },
                bytesPerSecond = 8_100_000,
                etaSeconds = 54,
                connections = 8,
                resumable = true,
                segments = trailSegments,
                createdAt = started,
                startedAt = started,
                savedTo = "/storage/emulated/0/Movies/Downloads",
                hashCheck = HashCheck(
                    algorithm = HashAlgorithm.SHA256,
                    expected = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
                ),
                linkHistory = listOf(
                    LinkEntry("https://cdn.example.com/media/mountain-trail-4k.mp4", started, LinkReason.INITIAL),
                ),
            ),
            Download(
                id = 2,
                url = "https://files.example.org/shared/project-assets.zip",
                fileName = "project-assets.zip",
                category = FileCategory.ARCHIVE,
                status = DownloadStatus.DOWNLOADING,
                totalBytes = 460 * MB,
                downloadedBytes = 142 * MB,
                bytesPerSecond = 3_600_000,
                etaSeconds = 88,
                connections = 4,
                resumable = true,
                segments = segments(460 * MB, listOf(0.42f, 0.33f, 0.28f, 0.21f)),
                createdAt = started,
                startedAt = started,
                savedTo = "/storage/emulated/0/Download/Tailrace",
            ),
            Download(
                id = 3,
                url = "https://podcasts.example.net/ep/podcast-episode-142.mp3",
                fileName = "podcast-episode-142.mp3",
                category = FileCategory.AUDIO,
                status = DownloadStatus.DOWNLOADING,
                totalBytes = 96 * MB,
                downloadedBytes = 61 * MB,
                bytesPerSecond = 700_000,
                etaSeconds = 50,
                connections = 1,
                resumable = false,
                createdAt = started,
                startedAt = started,
                savedTo = "/storage/emulated/0/Download/Tailrace",
            ),
            Download(
                id = 4,
                url = "https://apps.example.com/releases/notes-app-v3.2.apk",
                fileName = "notes-app-v3.2.apk",
                category = FileCategory.APP,
                status = DownloadStatus.PAUSED,
                totalBytes = 84 * MB,
                downloadedBytes = 38 * MB,
                connections = 4,
                resumable = true,
                segments = segments(84 * MB, listOf(0.62f, 0.48f, 0.40f, 0.31f)),
                createdAt = now.minus(Duration.ofMinutes(30)),
                startedAt = now.minus(Duration.ofMinutes(30)),
                savedTo = "/storage/emulated/0/Download/Tailrace",
            ),
            Download(
                id = 5,
                url = "https://reports.example.com/2026/annual-report-2026.pdf",
                fileName = "annual-report-2026.pdf",
                category = FileCategory.DOCUMENT,
                status = DownloadStatus.FAILED,
                totalBytes = 18 * MB,
                downloadedBytes = 7 * MB,
                connections = 4,
                resumable = true,
                error = DownloadError.CONNECTION_LOST,
                createdAt = now.minus(Duration.ofHours(1)),
                startedAt = now.minus(Duration.ofHours(1)),
                savedTo = "/storage/emulated/0/Documents",
            ),
            Download(
                id = 6,
                url = "https://releases.example.org/26.04/distro-26.04-desktop-amd64.iso",
                fileName = "distro-26.04-desktop-amd64.iso",
                category = FileCategory.ARCHIVE,
                status = DownloadStatus.QUEUED,
                totalBytes = (6.2 * GB).toLong(),
                downloadedBytes = 0,
                connections = 16,
                resumable = true,
                createdAt = now.minus(Duration.ofMinutes(2)),
                savedTo = "/storage/emulated/0/Download/Tailrace",
                wifiOnly = true,
            ),
            Download(
                id = 7,
                url = "https://media.example.com/talks/keynote-2026.mkv",
                fileName = "keynote-2026.mkv",
                category = FileCategory.VIDEO,
                status = DownloadStatus.QUEUED,
                totalBytes = (1.4 * GB).toLong(),
                downloadedBytes = 0,
                connections = 8,
                resumable = true,
                createdAt = now.minus(Duration.ofMinutes(1)),
                savedTo = "/storage/emulated/0/Movies/Downloads",
            ),
            completed(8, "wallpaper-pack.jpg", FileCategory.IMAGE, 24 * MB, todayAt(10, 42), "/storage/emulated/0/Pictures/Tailrace"),
            completed(9, "invoice-october.pdf", FileCategory.DOCUMENT, 312_000, now.minus(Duration.ofDays(1)), "/storage/emulated/0/Documents"),
            completed(10, "field-recording.flac", FileCategory.AUDIO, 58 * MB, now.minus(Duration.ofDays(4)), "/storage/emulated/0/Music/Tailrace"),
            completed(11, "design-tokens.zip", FileCategory.ARCHIVE, 6_400_000, now.minus(Duration.ofDays(9)), "/storage/emulated/0/Download/Tailrace"),
        )
    }

    fun storedFiles(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): List<StoredFile> =
        downloads(now, zone).filter { it.status == DownloadStatus.COMPLETED }.map {
            StoredFile(
                downloadId = it.id,
                name = it.fileName,
                category = it.category,
                sizeBytes = it.totalBytes ?: it.downloadedBytes,
                completedAt = it.completedAt ?: it.createdAt,
                location = it.savedTo,
                uri = it.fileLocation,
            )
        }

    val storage = StorageSummary(
        usedBytes = 82_300 * MB,
        totalBytes = 128 * GB,
        byCategory = listOf(
            CategoryUsage(FileCategory.VIDEO, 23, 43_500 * MB),
            CategoryUsage(FileCategory.DOCUMENT, 148, 1_900 * MB),
            CategoryUsage(FileCategory.IMAGE, 312, 3_100 * MB),
            CategoryUsage(FileCategory.APP, 9, 12_800 * MB),
            CategoryUsage(FileCategory.ARCHIVE, 17, 18_000 * MB),
            CategoryUsage(FileCategory.AUDIO, 41, 2_700 * MB),
        ),
    )

    private fun completed(
        id: Long,
        name: String,
        category: FileCategory,
        size: Long,
        at: Instant,
        savedTo: String,
    ) = Download(
        id = id,
        url = "https://downloads.example.com/$name",
        fileName = name,
        category = category,
        status = DownloadStatus.COMPLETED,
        totalBytes = size,
        downloadedBytes = size,
        connections = 4,
        resumable = true,
        createdAt = at.minus(Duration.ofMinutes(3)),
        startedAt = at.minus(Duration.ofMinutes(3)),
        completedAt = at,
        savedTo = savedTo,
        fileLocation = "/storage/emulated/0/Download/$name",
    )

    private fun segments(total: Long, fractions: List<Float>): List<SegmentProgress> {
        val n = fractions.size
        val base = total / n
        return fractions.mapIndexed { i, f ->
            val start = i * base
            val end = if (i == n - 1) total - 1 else start + base - 1
            SegmentProgress(start, end, ((end - start + 1) * f).toLong())
        }
    }
}
