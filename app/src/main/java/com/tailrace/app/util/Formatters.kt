package com.tailrace.app.util

import com.tailrace.app.domain.model.SpeedFormat
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

/**
 * Byte, speed and duration formatting matching the design ("780 MB", "1.2 GB", "8.1 MB/s",
 * "54 sec"). Decimal units (1 KB = 1000 B), like Android's own file size formatter.
 */
object Formatters {
    private val units = listOf("B", "KB", "MB", "GB", "TB")
    private val byteSpeedUnits = listOf("B/s", "KB/s", "MB/s", "GB/s", "TB/s")
    private val bitUnits = listOf("bps", "Kbps", "Mbps", "Gbps", "Tbps")

    fun bytes(value: Long, locale: Locale = Locale.getDefault()): String {
        val (scaled, unit) = scale(value)
        // GB and above keep one decimal below 100 ("1.2 GB", "18.6 GB", "128 GB");
        // smaller units only below 10 ("3.6 MB", "780 MB").
        val decimals = when {
            unit == 0 -> 0
            unit >= 3 && abs(scaled) < 100 -> 1
            abs(scaled) < 10 -> 1
            else -> 0
        }
        return "${number(scaled, decimals, locale)} ${units[unit]}"
    }

    fun speed(bytesPerSecond: Long, locale: Locale = Locale.getDefault(), format: SpeedFormat = SpeedFormat.BYTES): String {
        val (number, unit) = speedParts(bytesPerSecond, locale, format)
        return "$number $unit"
    }

    /** Splits a speed into its number and unit, for the hero card ("12.4" + "MB/s", or "99.2" + "Mbps"). */
    fun speedParts(bytesPerSecond: Long, locale: Locale = Locale.getDefault(), format: SpeedFormat = SpeedFormat.BYTES): Pair<String, String> {
        // Bits are the bytes times 8, in decimal steps like the bytes: 1 Mbps is 1,000,000 bits a second.
        val names = if (format == SpeedFormat.BITS) bitUnits else byteSpeedUnits
        val (scaled, unit) = scale(if (format == SpeedFormat.BITS) bytesPerSecond * 8 else bytesPerSecond, names.size)
        val decimals = if (unit >= 2) 1 else 0
        return number(scaled, decimals, locale) to names[unit]
    }

    fun percent(fraction: Float): Int = (fraction.coerceIn(0f, 1f) * 100).toInt()

    /** A torrent's share ratio, two decimals: "0.42", "1.00", "12.5" from 10 up. */
    fun ratio(value: Float, locale: Locale = Locale.getDefault()): String {
        // Shared without having downloaded anything: no number.
        val shown = if (value.isFinite()) value.toDouble().coerceAtLeast(0.0) else 0.0
        return number(shown, if (shown >= 10) 1 else 2, locale)
    }

    private fun scale(value: Long, unitCount: Int = units.size): Pair<Double, Int> {
        val last = unitCount - 1
        var scaled = value.toDouble()
        var unit = 0
        while (abs(scaled) >= 1000 && unit < last) {
            scaled /= 1000
            unit++
        }
        // Avoid "1000 KB": if rounding would reach 1000, move up a unit.
        if (unit in 1 until last && abs(scaled) >= 999.5) {
            scaled /= 1000
            unit++
        }
        return scaled to unit
    }

    private fun number(value: Double, decimals: Int, locale: Locale): String {
        val made = formats.get()!!
        // One language at a time, but for the moment after it was changed.
        if (made.locale != locale) {
            made.locale = locale
            made.byDecimals.clear()
        }
        return made.byDecimals.getOrPut(decimals) {
            NumberFormat.getNumberInstance(locale).apply {
                minimumFractionDigits = decimals
                maximumFractionDigits = decimals
                isGroupingUsed = false
            }
        }.format(value)
    }

    /** A format takes far longer to make than to use, and rows are written anew every second. Each thread has its own: they can't be shared. */
    private class Formats(var locale: Locale? = null, val byDecimals: HashMap<Int, NumberFormat> = HashMap())

    private val formats: ThreadLocal<Formats> = ThreadLocal.withInitial { Formats() }
}

/** Duration pieces for ETA strings; the UI turns them into localized text. */
sealed interface Duration {
    data class Seconds(val value: Long) : Duration
    data class Minutes(val value: Long) : Duration
    data class HoursMinutes(val hours: Long, val minutes: Long) : Duration

    companion object {
        fun of(totalSeconds: Long): Duration {
            val s = totalSeconds.coerceAtLeast(0)
            if (s < 60) return Seconds(s)
            val minutes = (s + 30) / 60
            return if (minutes < 60) Minutes(minutes) else HoursMinutes(minutes / 60, minutes % 60)
        }
    }
}
