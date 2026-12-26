package com.tailrace.app.ui.components

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.tailrace.app.ui.theme.TailraceTheme

/** Every screen previews in light, dark, 200% font and tablet width. */
@Preview(name = "Light", widthDp = 390, heightDp = 844, showBackground = true)
@Preview(
    name = "Dark",
    widthDp = 390,
    heightDp = 844,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
)
@Preview(name = "Large font", widthDp = 390, heightDp = 844, showBackground = true, fontScale = 2f)
@Preview(name = "Tablet", widthDp = 1280, heightDp = 800, showBackground = true)
annotation class ScreenPreviews

/** Theme wrapper for previews: static colors, so previews match the design. */
@Composable
fun PreviewTheme(content: @Composable () -> Unit) {
    TailraceTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background, content = content)
    }
}
