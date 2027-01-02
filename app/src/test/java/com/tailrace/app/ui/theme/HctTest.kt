package com.tailrace.app.ui.theme

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.random.Random

/** The app's own reckoning with colors gives what Google's library does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class HctTest {
    private fun assertAlike(what: String, wanted: Int, got: Color) {
        val color = Color(wanted)
        val apart = maxOf(abs(color.red - got.red), abs(color.green - got.green), abs(color.blue - got.blue)) * 255
        assertTrue("$what: ${Integer.toHexString(wanted)} but ${Integer.toHexString(got.toArgb())}", apart <= 3.01f)
    }

    private val random = Random(7)
    private val wallpapers = listOf(Color(0xFF006A60), Color(0xFFB3261E), Color(0xFF6750A4), Color(0xFFFFFF00), Color(0xFF808080), Color(0xFF82D5C8)) +
        List(60) { Color(0xFF000000.toInt() or random.nextInt(0x1000000)) }

    @Test
    fun colorsTurnTowardsTheWallpapersAsInGooglesLibrary() {
        for (primary in wallpapers) for (seed in listOf(archiveContainerLight, imageContainerLight) + chartLight + chartDark) {
            assertAlike("$seed with $primary", MaterialColors.harmonize(seed.toArgb(), primary.toArgb()), harmonized(seed, primary))
        }
    }

    @Test
    fun containersHaveTheSameTones() {
        for (primary in wallpapers) for (seed in listOf(archiveContainerLight, imageContainerLight)) for (dark in listOf(false, true)) {
            val roles = MaterialColors.getColorRoles(MaterialColors.harmonize(seed.toArgb(), primary.toArgb()), !dark)
            val pair = harmonizedPair(seed, primary, dark)
            assertAlike("container of $seed with $primary, dark $dark", roles.accentContainer, pair.container)
            assertAlike("its text", roles.onAccentContainer, pair.onContainer)
        }
    }

    @Test
    fun aColorGoesThereAndBack() {
        for (color in wallpapers) assertAlike("$color", color.toArgb(), Hct.of(color).toColor())
        assertEquals(Color.Black, Hct.of(Color.Black).toColor())
        assertEquals(Color.White, Hct.of(Color.White).toColor())
    }
}
