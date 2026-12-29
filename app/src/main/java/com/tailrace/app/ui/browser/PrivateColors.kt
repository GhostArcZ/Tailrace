package com.tailrace.app.ui.browser

import androidx.activity.compose.LocalActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import com.tailrace.app.ui.theme.LocalExtendedColors
import com.tailrace.app.ui.theme.extendedColors

/**
 * The colours of private tabs: a dark violet, whatever the app's theme and the wallpaper's colours are,
 * so that a private tab is told from the others at a glance, in the dark theme (a green black) too.
 */
internal val PrivateScheme = darkColorScheme(
    primary = Color(0xFFD3BCFD),
    onPrimary = Color(0xFF38265C),
    primaryContainer = Color(0xFF56427C),
    onPrimaryContainer = Color(0xFFEEDFFF),
    inversePrimary = Color(0xFF695391),
    secondary = Color(0xFFCFC3DE),
    onSecondary = Color(0xFF352D41),
    secondaryContainer = Color(0xFF4F4560),
    onSecondaryContainer = Color(0xFFECE0FA),
    tertiary = Color(0xFFF0B8CB),
    onTertiary = Color(0xFF4A2535),
    tertiaryContainer = Color(0xFF643B4C),
    onTertiaryContainer = Color(0xFFFFD9E4),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF251E37),
    onBackground = Color(0xFFECE6F7),
    surface = Color(0xFF251E37),
    onSurface = Color(0xFFECE6F7),
    surfaceVariant = Color(0xFF4B4459),
    onSurfaceVariant = Color(0xFFD0C6E1),
    surfaceTint = Color(0xFFD3BCFD),
    inverseSurface = Color(0xFFECE6F7),
    inverseOnSurface = Color(0xFF332C45),
    outline = Color(0xFF9A91A9),
    outlineVariant = Color(0xFF4F4860),
    surfaceBright = Color(0xFF4A4161),
    surfaceDim = Color(0xFF251E37),
    surfaceContainerLowest = Color(0xFF1C162B),
    surfaceContainerLow = Color(0xFF2B2440),
    surfaceContainer = Color(0xFF302847),
    surfaceContainerHigh = Color(0xFF3A3153),
    surfaceContainerHighest = Color(0xFF443A5F),
)

private val PrivateExtended = extendedColors(PrivateScheme, isDark = true, harmonize = false)

/** [content] in the colours of private tabs when it is [private]'s. */
@Composable
internal fun PrivateTheme(private: Boolean, content: @Composable () -> Unit) {
    // The same calls either way: what is under them stays when the tab beside is of the other kind.
    CompositionLocalProvider(LocalExtendedColors provides if (private) PrivateExtended else LocalExtendedColors.current) {
        MaterialTheme(colorScheme = if (private) PrivateScheme else MaterialTheme.colorScheme, content = content)
    }
}

/** While [on], the clock and the other signs at the top of the screen are light, as what is behind them is dark. */
@Composable
internal fun LightStatusIcons(on: Boolean) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, on) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val before = bars?.isAppearanceLightStatusBars
        if (on) bars?.isAppearanceLightStatusBars = false
        onDispose { if (on && before != null) bars.isAppearanceLightStatusBars = before }
    }
}
