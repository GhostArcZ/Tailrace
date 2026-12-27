package com.tailrace.app.ui.settings

import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.domain.model.SpeedUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedInputTest {
    @Test
    fun digitsAndOnePointAreAccepted() {
        assertEquals("25", SpeedInput.accept("25"))
        assertEquals("2.5", SpeedInput.accept("2.5"))
        assertEquals("2.", SpeedInput.accept("2."))
        assertEquals("", SpeedInput.accept(""))
    }

    @Test
    fun aCommaCountsAsAPoint() {
        assertEquals("2.5", SpeedInput.accept("2,5"))
    }

    @Test
    fun lettersSecondPointsAndLongFractionsAreRefused() {
        assertNull(SpeedInput.accept("2a"))
        assertNull(SpeedInput.accept("-1"))
        assertNull(SpeedInput.accept("1.2.3"))
        assertNull(SpeedInput.accept("1.234"))
        assertNull(SpeedInput.accept("100001"))
    }

    @Test
    fun theLargestSpeedIsAllowedAndOneMoreIsNot() {
        assertEquals("100000", SpeedInput.accept("100000"))
        assertNull(SpeedInput.accept("100000.5"))
    }

    @Test
    fun theDefaultZeroCanBeTypedOver() {
        assertEquals("5", SpeedInput.accept("05"))
        assertEquals("0", SpeedInput.accept("00"))
        assertEquals("0.5", SpeedInput.accept("0.5"))
        assertEquals("0.5", SpeedInput.accept(".5"))
    }

    @Test
    fun aTextIsANumberAndEmptyMeansNoLimit() {
        assertEquals(2.5, SpeedInput.value("2.5"), 0.0)
        assertEquals(0.0, SpeedInput.value(""), 0.0)
        assertEquals(0.0, SpeedInput.value("."), 0.0)
    }

    @Test
    fun aSavedNumberReadsBackWithoutNeedlessZeros() {
        assertEquals("2", SpeedInput.text(2.0))
        assertEquals("2.5", SpeedInput.text(2.5))
        assertEquals("0", SpeedInput.text(0.0))
        assertEquals("0.25", SpeedInput.text(0.25))
    }

    @Test
    fun theLimitInBytesFollowsTheUnitAndTheSwitch() {
        // 8 Mbit/s is 1,000,000 bytes per second; 800 Kbit/s is 100,000.
        assertEquals(1_000_000L, AppSettings(speedLimitOn = true, speedLimitValue = 8.0, speedLimitUnit = SpeedUnit.MBPS).speedLimit)
        assertEquals(100_000L, AppSettings(speedLimitOn = true, speedLimitValue = 800.0, speedLimitUnit = SpeedUnit.KBPS).speedLimit)
        assertEquals(312_500L, AppSettings(speedLimitOn = true, speedLimitValue = 2.5, speedLimitUnit = SpeedUnit.MBPS).speedLimit)
        assertEquals("off keeps the number but applies nothing", 0L, AppSettings(speedLimitOn = false, speedLimitValue = 8.0).speedLimit)
        assertEquals("zero is no limit", 0L, AppSettings(speedLimitOn = true, speedLimitValue = 0.0).speedLimit)
    }

    @Test
    fun aVerySmallLimitIsStillALimit() {
        assertEquals(1L, AppSettings(speedLimitOn = true, speedLimitValue = 0.01, speedLimitUnit = SpeedUnit.KBPS).speedLimit)
    }

    @Test
    fun aSpeedIsWrittenInTheLargerUnitWhenThatIsAShortNumber() {
        assertEquals(1.0 to SpeedUnit.MBYTES, SpeedUnit.best(1_000_000.0, SpeedFormat.BYTES))
        assertEquals(12.5 to SpeedUnit.MBYTES, SpeedUnit.best(12_500_000.0, SpeedFormat.BYTES))
        assertEquals(8.0 to SpeedUnit.MBPS, SpeedUnit.best(1_000_000.0, SpeedFormat.BITS))
        assertEquals(2.5 to SpeedUnit.MBPS, SpeedUnit.best(312_500.0, SpeedFormat.BITS))
    }

    @Test
    fun otherwiseInTheSmallerUnitSoNothingIsRoundedAway() {
        assertEquals(312.5 to SpeedUnit.KBYTES, SpeedUnit.best(312_500.0, SpeedFormat.BYTES))
        assertEquals(100.0 to SpeedUnit.KBYTES, SpeedUnit.best(100_000.0, SpeedFormat.BYTES))
        assertEquals(800.0 to SpeedUnit.KBPS, SpeedUnit.best(100_000.0, SpeedFormat.BITS))
        assertEquals(0.0 to SpeedUnit.MBYTES, SpeedUnit.best(0.0, SpeedFormat.BYTES))
    }

    @Test
    fun everyUnitBelongsToOneFormat() {
        assertEquals(setOf(SpeedUnit.KBYTES, SpeedUnit.MBYTES), SpeedUnit.entries.filter { it.format == SpeedFormat.BYTES }.toSet())
        assertEquals(setOf(SpeedUnit.KBPS, SpeedUnit.MBPS), SpeedUnit.entries.filter { it.format == SpeedFormat.BITS }.toSet())
        assertEquals(SpeedUnit.MBPS, SpeedUnit.fromName("MBIT"))
        assertEquals(SpeedUnit.KBPS, SpeedUnit.fromName("KBIT"))
        assertEquals(SpeedUnit.MBYTES, SpeedUnit.fromName("MBYTES"))
    }

    @Test
    fun aFieldsOwnValueComingBackIsNotAChangeFromElsewhere() {
        val sent = SentValues()
        sent.add(1.0)
        sent.add(12.0)
        // "1" is saved while the field already says "12".
        assertTrue(sent.comesBack(1.0))
        assertTrue(sent.comesBack(12.0))
        // A backup restored later brings a value of its own.
        assertFalse(sent.comesBack(12.0))
        assertFalse(sent.comesBack(5.0))
    }

    @Test
    fun valuesSavedTooQuicklyToBeSeenAreSkipped() {
        val sent = SentValues()
        listOf(1.0, 12.0, 125.0).forEach(sent::add)
        assertTrue(sent.comesBack(125.0))
        assertFalse(sent.comesBack(1.0))
    }

    @Test
    fun theDigitsOfAnyKeyboardAreRead() {
        assertEquals("12.5", SpeedInput.accept("١٢٫٥"))
        assertEquals("7", SpeedInput.accept("७"))
        assertEquals(12.5, SpeedInput.value("١٢٫٥"), 0.0)
    }

    @Test
    fun aLimitSwitchedOnWithNoneTypedStartsAtOneMegabyteASecondInAnyUnit() {
        com.tailrace.app.domain.model.SpeedUnit.entries.forEach { assertEquals(1_000_000L, it.bytesPerSecond(it.firstLimit)) }
    }
}
