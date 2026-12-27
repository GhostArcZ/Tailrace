package com.tailrace.app.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow

/**
 * One line that says [text], or [short] where all of it doesn't fit (large text, a narrow screen):
 * a few whole words say more than the start of a sentence. Screen readers are told all of it.
 */
@Composable
internal fun WholeText(text: String, short: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Layout(
        content = {
            Text(text, style = style, color = color, maxLines = 1, softWrap = false)
            Text(
                short, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = text },
            )
        },
        modifier = modifier,
    ) { (whole, part), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        // Only the one that is placed is seen, by the eye and by a screen reader.
        val shown = (if (whole.maxIntrinsicWidth(loose.maxHeight) <= loose.maxWidth) whole else part).measure(loose)
        layout(shown.width.coerceAtLeast(constraints.minWidth), shown.height.coerceAtLeast(constraints.minHeight)) { shown.placeRelative(0, 0) }
    }
}
