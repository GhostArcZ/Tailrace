package com.tailrace.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.tailrace.app.domain.model.FileCategory
import com.google.android.material.color.MaterialColors

@Immutable
data class ColorPair(val container: Color, val onContainer: Color)

/**
 * Colors the M3 scheme doesn't have: file-category pairs, card surfaces, the hero card's
 * progress colors, status badges and the storage chart.
 */
@Immutable
data class ExtendedColors(
    val video: ColorPair,
    val audio: ColorPair,
    val image: ColorPair,
    val document: ColorPair,
    val archive: ColorPair,
    val app: ColorPair,
    val other: ColorPair,
    /** Grouped list items and cards: white in light theme, a raised container in dark. */
    val card: Color,
    /** Boxes inside a card (stat tiles, URL box, hash field). */
    val cardInset: Color,
    /** Filled input fields and read-only values. */
    val field: Color,
    val heroIndicator: Color,
    val heroTrack: Color,
    val pass: ColorPair,
    val warn: ColorPair,
    val fail: ColorPair,
    /** Storage chart segments, ordered by size rank. Each differs from the others in lightness. */
    val chart: List<Color>,
) {
    fun category(category: FileCategory): ColorPair = when (category) {
        FileCategory.VIDEO -> video
        FileCategory.AUDIO -> audio
        FileCategory.IMAGE -> image
        FileCategory.DOCUMENT -> document
        FileCategory.ARCHIVE -> archive
        FileCategory.APP -> app
        FileCategory.OTHER -> other
    }
}

internal fun extendedColors(scheme: ColorScheme, isDark: Boolean, harmonize: Boolean): ExtendedColors {
    val neutral = ColorPair(scheme.surfaceContainerHigh, scheme.onSurfaceVariant)
    val archive: ColorPair
    val image: ColorPair
    val chart: List<Color>
    if (harmonize) {
        // Under wallpaper colors, shift the fixed hues toward the primary so they don't clash.
        archive = harmonizedPair(archiveContainerLight, scheme.primary, isDark)
        image = harmonizedPair(imageContainerLight, scheme.primary, isDark)
        chart = (if (isDark) chartDark else chartLight).map { harmonized(it, scheme.primary) }
    } else {
        archive = if (isDark) {
            ColorPair(archiveContainerDark, onArchiveContainerDark)
        } else {
            ColorPair(archiveContainerLight, onArchiveContainerLight)
        }
        image = if (isDark) {
            ColorPair(imageContainerDark, onImageContainerDark)
        } else {
            ColorPair(imageContainerLight, onImageContainerLight)
        }
        chart = if (isDark) chartDark else chartLight
    }
    val heroIndicator = if (isDark) scheme.onPrimaryContainer else scheme.onPrimaryFixedVariant
    return ExtendedColors(
        video = ColorPair(scheme.tertiaryContainer, scheme.onTertiaryContainer),
        audio = neutral,
        image = image,
        document = ColorPair(scheme.errorContainer, scheme.onErrorContainer),
        archive = archive,
        app = neutral,
        other = neutral,
        card = if (isDark) scheme.surfaceContainer else scheme.surfaceContainerLowest,
        cardInset = if (isDark) scheme.surfaceContainerHigh else scheme.surfaceContainer,
        field = if (isDark) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh,
        heroIndicator = heroIndicator,
        heroTrack = heroIndicator.copy(alpha = 0.18f),
        pass = ColorPair(scheme.primaryContainer, scheme.onPrimaryContainer),
        warn = archive,
        fail = ColorPair(scheme.errorContainer, scheme.onErrorContainer),
        chart = chart,
    )
}

private fun harmonized(color: Color, primary: Color): Color =
    Color(MaterialColors.harmonize(color.toArgb(), primary.toArgb()))

private fun harmonizedPair(seed: Color, primary: Color, isDark: Boolean): ColorPair {
    val roles = MaterialColors.getColorRoles(MaterialColors.harmonize(seed.toArgb(), primary.toArgb()), !isDark)
    return ColorPair(Color(roles.accentContainer), Color(roles.onAccentContainer))
}

val LocalExtendedColors = staticCompositionLocalOf {
    extendedColors(LightColors, isDark = false, harmonize = false)
}

/** `MaterialTheme.extendedColors` reads like the built-in scheme. */
@Suppress("UnusedReceiverParameter")
val MaterialTheme.extendedColors: ExtendedColors
    @Composable
    @ReadOnlyComposable
    get() = LocalExtendedColors.current
