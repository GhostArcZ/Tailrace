package com.tailrace.app.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.pow

class ThemeTokensTest {
    /** CIE L* (0..100) of an sRGB color. */
    private fun lightness(color: Color): Double {
        fun linear(c: Float) = if (c <= 0.04045f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        val y = 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
        return if (y > 216.0 / 24389) 116 * cbrt(y) - 16 else y * 24389 / 27
    }

    private fun assertDistinctLightness(colors: List<Color>) {
        for (i in colors.indices) for (j in i + 1 until colors.size) {
            val delta = abs(lightness(colors[i]) - lightness(colors[j]))
            assertTrue("chart colors $i and $j differ by only $delta L*", delta >= MIN_DELTA)
        }
    }

    @Test
    fun chartColorsDifferInLightness() {
        assertDistinctLightness(chartLight)
        assertDistinctLightness(chartDark)
    }

    @Test
    fun groupPositions() {
        assertEquals(GroupPosition.Single, groupPosition(0, 1))
        assertEquals(GroupPosition.First, groupPosition(0, 3))
        assertEquals(GroupPosition.Middle, groupPosition(1, 3))
        assertEquals(GroupPosition.Last, groupPosition(2, 3))
    }

    @Test
    fun lightSchemeUsesSpecValues() {
        assertEquals(Color(0xFF006A60), LightColors.primary)
        assertEquals(Color(0xFF9EF2E4), LightColors.primaryContainer)
        assertEquals(Color(0xFFF5FAF8), LightColors.surface)
        assertEquals(Color(0xFF93000A), LightColors.onErrorContainer)
    }

    private companion object {
        const val MIN_DELTA = 12.0
    }
}
