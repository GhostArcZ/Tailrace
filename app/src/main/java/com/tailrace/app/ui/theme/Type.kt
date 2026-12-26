package com.tailrace.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.tailrace.app.R

private fun flex(weight: FontWeight) = Font(
    resId = R.font.google_sans_flex,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
)

private fun mono(weight: FontWeight) = Font(
    resId = R.font.roboto_mono,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
)

val GoogleSansFlex = FontFamily(
    flex(FontWeight.Normal),
    flex(FontWeight.Medium),
    flex(FontWeight.SemiBold),
    flex(FontWeight.Bold),
)

val RobotoMono = FontFamily(
    mono(FontWeight.Normal),
    mono(FontWeight.Medium),
)

/**
 * M3 type scale set in Google Sans Flex (variable; only its weight axis is set, the others stay
 * at their defaults). Sizes follow the M3 scale, nudged where the design is
 * explicit (screen titles 34, hero numbers 40, meta lines 13). Emphasized styles are the M3
 * Expressive heavier variants used for numbers, titles and selected labels.
 */
private fun typeScale(spaced: Boolean): Typography {
    fun style(size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0) = TextStyle(
        fontFamily = GoogleSansFlex,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = if (spaced) tracking.em else 0.em,
    )
    return Typography(
        displayLarge = style(57, 64, FontWeight.Normal, -0.004),
        displayMedium = style(45, 52, FontWeight.Normal),
        displaySmall = style(36, 44, FontWeight.Normal),
        headlineLarge = style(32, 40, FontWeight.Normal),
        headlineMedium = style(28, 36, FontWeight.Normal),
        headlineSmall = style(24, 32, FontWeight.Normal),
        titleLarge = style(22, 28, FontWeight.Normal),
        titleMedium = style(16, 24, FontWeight.Medium, 0.009),
        titleSmall = style(14, 20, FontWeight.Medium, 0.007),
        bodyLarge = style(16, 24, FontWeight.Normal, 0.031),
        bodyMedium = style(14, 20, FontWeight.Normal, 0.018),
        bodySmall = style(13, 18, FontWeight.Normal, 0.03),
        labelLarge = style(14, 20, FontWeight.Medium, 0.007),
        labelMedium = style(12, 16, FontWeight.Medium, 0.042),
        labelSmall = style(11, 16, FontWeight.Medium, 0.045),
        // Hero numbers ("64%", "12.4").
        displayLargeEmphasized = style(57, 60, FontWeight.Bold, -0.035),
        displayMediumEmphasized = style(45, 52, FontWeight.Bold, -0.02),
        displaySmallEmphasized = style(40, 44, FontWeight.Bold, -0.025),
        // Screen titles ("Downloads", "Files").
        headlineLargeEmphasized = style(34, 40, FontWeight.SemiBold, -0.015),
        // Storage figure ("18.6 GB").
        headlineMediumEmphasized = style(28, 36, FontWeight.Bold, -0.018),
        // Sheet titles.
        headlineSmallEmphasized = style(24, 32, FontWeight.SemiBold),
        // Details file name.
        titleLargeEmphasized = style(22, 28, FontWeight.SemiBold),
        // Stat values, card titles, large button labels.
        titleMediumEmphasized = style(16, 24, FontWeight.SemiBold, 0.009),
        // Section headers.
        titleSmallEmphasized = style(14, 20, FontWeight.SemiBold, 0.014),
        bodyLargeEmphasized = style(16, 24, FontWeight.Medium, 0.031),
        bodyMediumEmphasized = style(14, 20, FontWeight.Medium, 0.018),
        bodySmallEmphasized = style(13, 18, FontWeight.Medium, 0.03),
        // Selected chip / nav labels, text buttons.
        labelLargeEmphasized = style(14, 20, FontWeight.SemiBold, 0.007),
        labelMediumEmphasized = style(12, 16, FontWeight.SemiBold, 0.042),
        labelSmallEmphasized = style(11, 16, FontWeight.SemiBold, 0.045),
    )
}

val TailraceTypography = typeScale(spaced = true)

/**
 * For Arabic: its letters are joined, so nothing is put between them or taken away. (With it, a
 * speed was measured narrower than it is drawn, and broke in two.)
 */
val JoinedTypography = typeScale(spaced = false)

private val TailraceMono: TextStyle = TailraceTypography.bodySmall.copy(fontFamily = RobotoMono, letterSpacing = 0.em)
private val TailraceMonoLarge: TextStyle = TailraceTypography.bodyMedium.copy(fontFamily = RobotoMono, letterSpacing = 0.em)

/** Roboto Mono, for URLs and hashes. Derived from bodySmall so it scales with the type scale. */
val Typography.mono: TextStyle
    get() = if (this === TailraceTypography) TailraceMono else bodySmall.copy(fontFamily = RobotoMono, letterSpacing = 0.em)

/** Roboto Mono at body size, for editable link fields. */
val Typography.monoLarge: TextStyle
    get() = if (this === TailraceTypography) TailraceMonoLarge else bodyMedium.copy(fontFamily = RobotoMono, letterSpacing = 0.em)
