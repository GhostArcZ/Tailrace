package com.tailrace.app.util

import com.tailrace.app.domain.model.SpeedFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class FormattersTest {
    private val us = Locale.US

    @Test
    fun bytesMatchDesignStrings() {
        assertEquals("0 B", Formatters.bytes(0, us))
        assertEquals("999 B", Formatters.bytes(999, us))
        assertEquals("312 KB", Formatters.bytes(312_000, us))
        assertEquals("24 MB", Formatters.bytes(24_000_000, us))
        assertEquals("780 MB", Formatters.bytes(779_520_000, us))
        assertEquals("1.2 GB", Formatters.bytes(1_218_000_000, us))
        assertEquals("18.6 GB", Formatters.bytes(18_600_000_000, us))
        assertEquals("128 GB", Formatters.bytes(128_000_000_000, us))
    }

    @Test
    fun smallValuesKeepOneDecimal() {
        assertEquals("1.0 KB", Formatters.bytes(1_000, us))
        assertEquals("3.6 MB", Formatters.bytes(3_600_000, us))
    }

    @Test
    fun roundingUpMovesToNextUnit() {
        assertEquals("1.0 MB", Formatters.bytes(999_600, us))
    }

    @Test
    fun speeds() {
        assertEquals("8.1 MB/s", Formatters.speed(8_100_000, us))
        assertEquals("12.4 MB/s", Formatters.speed(12_400_000, us))
        assertEquals("700 KB/s", Formatters.speed(700_000, us))
        assertEquals("500 B/s", Formatters.speed(500, us))
        assertEquals("12.4" to "MB/s", Formatters.speedParts(12_400_000, us))
    }

    @Test
    fun speedsInBitsAreTheBytesTimesEightInDecimalSteps() {
        val us = Locale.US
        val bits = SpeedFormat.BITS
        assertEquals("64.8 Mbps", Formatters.speed(8_100_000, us, bits))
        assertEquals("99.2 Mbps", Formatters.speed(12_400_000, us, bits))
        assertEquals("5.6 Mbps", Formatters.speed(700_000, us, bits))
        assertEquals("4 Kbps", Formatters.speed(500, us, bits))
        assertEquals("1.0 Gbps", Formatters.speed(125_000_000, us, bits))
        assertEquals("0 bps", Formatters.speed(0, us, bits))
        assertEquals("99.2" to "Mbps", Formatters.speedParts(12_400_000, us, bits))
        assertEquals("the default is bytes", "8.1 MB/s", Formatters.speed(8_100_000, us))
    }

    @Test
    fun usesLocaleDecimalSeparator() {
        assertEquals("1,2 GB", Formatters.bytes(1_218_000_000, Locale.GERMANY))
    }

    @Test
    fun percentClamps() {
        assertEquals(64, Formatters.percent(0.64f))
        assertEquals(100, Formatters.percent(1.5f))
        assertEquals(0, Formatters.percent(-1f))
    }

    @Test
    fun durations() {
        assertEquals(Duration.Seconds(54), Duration.of(54))
        assertEquals(Duration.Minutes(2), Duration.of(90))
        assertEquals(Duration.HoursMinutes(1, 0), Duration.of(3_599))
        assertEquals(Duration.HoursMinutes(2, 1), Duration.of(7_260))
        assertEquals(Duration.Seconds(0), Duration.of(-5))
    }

    @Test
    fun aNumberThatIsNoneIsShownAsNothing() {
        assertEquals("0.00", Formatters.ratio(Float.NaN, Locale.US))
        assertEquals("0.00", Formatters.ratio(Float.POSITIVE_INFINITY, Locale.US))
        assertEquals("12.5", Formatters.ratio(12.5f, Locale.US))
    }
}
