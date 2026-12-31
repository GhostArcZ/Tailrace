package com.tailrace.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.compositionLocalOf
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.util.Duration
import com.tailrace.app.util.Formatters
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Composable
@ReadOnlyComposable
fun currentLocale(): Locale = LocalLocale.current.platformLocale

@Composable
@ReadOnlyComposable
fun bytesText(bytes: Long): String = Formatters.bytes(bytes, currentLocale())

/** A whole number in the language's own digits, as the sizes and counts beside it have them. */
@Composable
@ReadOnlyComposable
fun numberText(value: Int): String = String.format(currentLocale(), "%,d", value)

/** A folder's path. Kept together left to right (an isolate), so a right-to-left screen doesn't move its slashes. */
@Composable
@ReadOnlyComposable
fun folderText(path: String): String = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "\u2066$path\u2069" else path

/** 83 seconds as "1:23", 3725 as "1:02:05". */
@Composable
@ReadOnlyComposable
fun clockText(seconds: Long): String {
    val locale = currentLocale()
    val clamped = seconds.coerceAtLeast(0L)
    val h = clamped / 3600
    val m = clamped % 3600 / 60
    val s = clamped % 60
    return if (h > 0) "%d:%02d:%02d".format(locale, h, m, s) else "%d:%02d".format(locale, m, s)
}

/** How speeds are written (MB/s or Mbps), from the settings; every screen that shows one reads it from here. */
val LocalSpeedFormat = compositionLocalOf { SpeedFormat.BYTES }

@Composable
@ReadOnlyComposable
fun speedText(bytesPerSecond: Long): String = Formatters.speed(bytesPerSecond, currentLocale(), LocalSpeedFormat.current)

/** A speed limit's unit as the field beside the number names it ("MB/s", "Mbps"). */
@Composable
fun speedUnitText(unit: com.tailrace.app.domain.model.SpeedUnit): String = stringResource(
    when (unit) {
        com.tailrace.app.domain.model.SpeedUnit.KBYTES -> R.string.unit_kb_per_second
        com.tailrace.app.domain.model.SpeedUnit.MBYTES -> R.string.unit_mb_per_second
        com.tailrace.app.domain.model.SpeedUnit.KBPS -> R.string.unit_kbps
        com.tailrace.app.domain.model.SpeedUnit.MBPS -> R.string.unit_mbps
    },
)

@Composable
@ReadOnlyComposable
fun durationText(seconds: Long): String = when (val d = Duration.of(seconds)) {
    is Duration.Seconds -> pluralStringResource(R.plurals.duration_seconds, d.value.toInt(), d.value.toInt())
    is Duration.Minutes -> pluralStringResource(R.plurals.duration_minutes, d.value.toInt(), d.value.toInt())
    is Duration.HoursMinutes -> stringResource(R.string.duration_hours_minutes, d.hours.toInt(), d.minutes.toInt())
}

/** "780 MB of 1.2 GB", or just the downloaded amount when the size is unknown. */
@Composable
@ReadOnlyComposable
fun amountText(download: Download): String {
    val total = download.totalBytes
    val done = bytesText(download.downloadedBytes)
    return if (total == null) done else stringResource(R.string.bytes_of_total, done, bytesText(total))
}

@Composable
@ReadOnlyComposable
fun errorText(error: DownloadError?): String = stringResource(
    when (error) {
        DownloadError.CONNECTION_LOST -> R.string.error_connection_lost
        DownloadError.LINK_EXPIRED -> R.string.error_link_expired
        DownloadError.NOT_FOUND -> R.string.error_not_found
        DownloadError.SERVER_ERROR -> R.string.error_server
        DownloadError.FILE_CHANGED -> R.string.error_file_changed
        DownloadError.STORAGE_FULL -> R.string.error_storage_full
        DownloadError.SAVE_FAILED -> R.string.error_save_failed
        DownloadError.FOLDER_NOT_ALLOWED -> R.string.error_folder_not_allowed
        DownloadError.HASH_MISMATCH -> R.string.error_hash_mismatch
        DownloadError.STREAM_LIVE -> R.string.error_stream_live
        DownloadError.STREAM_PROTECTED -> R.string.error_stream_protected
        DownloadError.STREAM_UNSUPPORTED -> R.string.error_stream_unsupported
        DownloadError.TORRENT_INVALID -> R.string.error_torrent_invalid
        DownloadError.TORRENT_NO_METADATA -> R.string.error_torrent_no_metadata
        DownloadError.UNKNOWN, null -> R.string.error_unknown
    },
)

/** The status in a few words, for small spaces: "Paused", "Waiting for Wi-Fi", "Starts 4:00 PM". */
@Composable
@ReadOnlyComposable
fun shortStatus(download: Download, zone: ZoneId = ZoneId.systemDefault()): String = download.torrent?.checking?.let {
    stringResource(R.string.torrent_checking, Formatters.percent(it))
} ?: when (download.status) {
    DownloadStatus.DOWNLOADING -> stringResource(R.string.status_short_downloading)
    DownloadStatus.CONNECTING -> torrentConnecting(download) ?: stringResource(R.string.status_connecting)
    DownloadStatus.PAUSED -> stringResource(R.string.status_paused)
    DownloadStatus.WAITING_FOR_NETWORK ->
        stringResource(if (download.wifiOnly) R.string.status_waiting_wifi else R.string.status_waiting_network)
    DownloadStatus.WAITING_FOR_CHARGER -> stringResource(R.string.status_waiting_charger)
    DownloadStatus.WAITING_FOR_BATTERY -> stringResource(R.string.status_waiting_battery)
    DownloadStatus.WAITING_FOR_HOURS -> stringResource(R.string.status_waiting_hours)
    DownloadStatus.WAITING_FOR_VPN -> stringResource(R.string.status_waiting_vpn)
    DownloadStatus.SEEDING -> stringResource(R.string.status_seeding)
    DownloadStatus.QUEUED -> stringResource(R.string.status_queued)
    DownloadStatus.SCHEDULED -> stringResource(
        R.string.status_scheduled,
        download.scheduledAt?.let { timeText(it, zone) }.orEmpty(),
    )
    DownloadStatus.PROCESSING -> stringResource(R.string.status_short_processing)
    DownloadStatus.VERIFYING -> stringResource(R.string.status_short_verifying)
    DownloadStatus.PUBLISHING -> stringResource(R.string.status_publishing)
    DownloadStatus.COMPLETED -> stringResource(R.string.finished)
    DownloadStatus.FAILED -> stringResource(R.string.status_short_failed)
    DownloadStatus.QUARANTINED -> stringResource(R.string.status_short_held)
}

/** For a torrent still connecting: "Getting file list" (a magnet link) or "Finding peers". */
@Composable
@ReadOnlyComposable
private fun torrentConnecting(download: Download): String? = download.torrent?.let {
    stringResource(if (it.hasMetadata) R.string.status_finding_peers else R.string.status_getting_metadata)
}

/** What stands under a file name in the downloads list: what it is doing or how long it still takes, and at the end of the line how fast or how big. */
data class RowText(val start: String, val end: String? = null)

@Composable
@ReadOnlyComposable
fun rowText(download: Download, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): RowText {
    // A torrent checking its files says so, whatever it was doing before.
    if (download.torrent?.checking != null) return RowText(shortStatus(download, zone))
    val size = download.totalBytes?.let { bytesText(it) }
    val peers = download.torrent?.peers?.let { pluralStringResource(R.plurals.torrent_peers, it, it) }
    return when (download.status) {
        DownloadStatus.DOWNLOADING -> {
            val speed = download.bytesPerSecond
            val left = download.etaSeconds?.takeIf { speed > 0 }?.let { stringResource(R.string.details_time_left, durationText(it)) }
            // No time to tell: nothing arrives, or how big it is isn't known. A torrent then says whether anyone is there.
            RowText(left ?: amountText(download), if (speed > 0) speedText(speed) else peers)
        }
        DownloadStatus.CONNECTING -> RowText(shortStatus(download, zone), peers?.takeIf { download.torrent.peers > 0 })
        DownloadStatus.PAUSED -> {
            val percent = download.progress?.let { Formatters.percent(it) }?.takeIf { it > 0 }
            RowText(
                if (percent != null) stringResource(R.string.status_paused_at, stringResource(R.string.percent, percent)) else shortStatus(download, zone),
                size ?: bytesText(download.downloadedBytes),
            )
        }
        DownloadStatus.QUEUED -> RowText(shortStatus(download, zone), size)
        DownloadStatus.SCHEDULED -> RowText(shortStatus(download, zone), size)
        DownloadStatus.SEEDING -> {
            val sharing = stringResource(R.string.status_seeding)
            val upload = download.torrent?.uploadBytesPerSecond ?: 0
            RowText(
                if (upload > 0) "$sharing · ${stringResource(R.string.upload_speed, speedText(upload))}" else sharing,
                stringResource(R.string.torrent_ratio, Formatters.ratio(download.shareRatio, currentLocale())),
            )
        }
        DownloadStatus.PROCESSING -> RowText(stringResource(R.string.status_processing))
        DownloadStatus.VERIFYING -> RowText(stringResource(R.string.status_verifying, Formatters.percent(download.hashProgress ?: 0f)))
        // A finished torrent saving its files again after sharing: a moment, it reads as finished.
        DownloadStatus.PUBLISHING -> if (download.isFinishedTorrent) finishedText(download, now, zone) else RowText(stringResource(R.string.status_publishing))
        DownloadStatus.COMPLETED -> finishedText(download, now, zone)
        DownloadStatus.FAILED -> {
            val percent = download.progress?.let { Formatters.percent(it) }?.takeIf { it > 0 && download.error == DownloadError.CONNECTION_LOST }
            RowText(percent?.let { stringResource(R.string.error_connection_lost_at, stringResource(R.string.percent, it)) } ?: errorText(download.error))
        }
        DownloadStatus.QUARANTINED -> RowText(stringResource(R.string.status_quarantined))
        DownloadStatus.WAITING_FOR_NETWORK,
        DownloadStatus.WAITING_FOR_CHARGER,
        DownloadStatus.WAITING_FOR_BATTERY,
        DownloadStatus.WAITING_FOR_HOURS,
        DownloadStatus.WAITING_FOR_VPN,
        -> RowText(shortStatus(download, zone), size ?: bytesText(download.downloadedBytes))
    }
}

@Composable
@ReadOnlyComposable
private fun finishedText(download: Download, now: Instant, zone: ZoneId) =
    RowText("${bytesText(download.totalBytes ?: download.downloadedBytes)} · ${whenText(download.completedAt ?: download.createdAt, now, zone)}")

@Composable
@ReadOnlyComposable
fun timeText(instant: Instant, zone: ZoneId = ZoneId.systemDefault()): String = timeText(instant.atZone(zone).toLocalTime())

/** "1:00 AM", as the language writes it. */
@Composable
@ReadOnlyComposable
fun timeText(time: java.time.LocalTime): String {
    val locale = currentLocale()
    val formatter = shortTimeFormatters.computeIfAbsent(locale) {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).inLanguage(it)
    }
    return formatter.format(time)
}

/** "10:42 AM" today, "Yesterday", otherwise a short date. */
@Composable
@ReadOnlyComposable
fun whenText(instant: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val day = instant.atZone(zone).toLocalDate()
    val today = now.atZone(zone).toLocalDate()
    return when (day) {
        today -> timeText(instant, zone)
        today.minusDays(1) -> stringResource(R.string.yesterday)
        else -> shortDate(day)
    }
}

/** "Today, 4:12 PM" / "Yesterday, 9:03 AM" / "Nov 3, 8:15 PM". */
@Composable
@ReadOnlyComposable
fun dateTimeText(instant: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val day = instant.atZone(zone).toLocalDate()
    val today = now.atZone(zone).toLocalDate()
    val time = timeText(instant, zone)
    return when (day) {
        today -> stringResource(R.string.today_at, time)
        today.minusDays(1) -> stringResource(R.string.yesterday_at, time)
        else -> "${shortDate(day, withYear = day.year != today.year)}, $time"
    }
}

/** "Nov 3", or "Sep 30, 2010" for another year (a torrent made long ago). */
@Composable
@ReadOnlyComposable
private fun shortDate(day: LocalDate, withYear: Boolean = false): String {
    val locale = currentLocale()
    val key = locale to withYear
    val formatter = shortDateFormatters.computeIfAbsent(key) { (loc, year) ->
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(loc, if (year) "yMMMd" else "MMMd")
        DateTimeFormatter.ofPattern(pattern, loc).inLanguage(loc)
    }
    return formatter.format(day)
}

/** The words and the digits of [locale]: a formatter keeps to 0–9 by itself, whatever the language. */
fun DateTimeFormatter.inLanguage(locale: Locale): DateTimeFormatter = withLocale(locale).withDecimalStyle(DecimalStyle.of(locale))

private val shortTimeFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
private val shortDateFormatters = ConcurrentHashMap<Pair<Locale, Boolean>, DateTimeFormatter>()
