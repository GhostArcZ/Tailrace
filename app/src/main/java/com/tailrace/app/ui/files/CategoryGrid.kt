package com.tailrace.app.ui.files

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.CategoryUsage
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.components.iconRes
import com.tailrace.app.ui.components.pluralLabelRes
import com.tailrace.app.ui.theme.ColorPair
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors

@Composable
internal fun CategoryGrid(
    categories: List<CategoryUsage>,
    selected: FileCategory?,
    onToggle: (FileCategory) -> Unit,
    enabled: Boolean = true,
) {
    val names = categories.map { stringResource(it.category.pluralLabelRes()) }
    val nameStyle = MaterialTheme.typography.titleSmallEmphasized
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(
        modifier = Modifier
            .padding(horizontal = Dimens.ScreenGutter)
            .graphicsLayer { alpha = if (enabled) 1f else DISABLED_ALPHA },
    ) {
        // Two beside each other where a name is too long for a third of the width (large text).
        val room = with(LocalDensity.current) { ((maxWidth - Spacing.s * (GRID_COLUMNS - 1)) / GRID_COLUMNS - Spacing.m * 2).toPx() }
        val columns = remember(names, nameStyle, room, measurer) {
            if (names.all { measurer.measure(it, nameStyle, softWrap = false).size.width <= room }) GRID_COLUMNS else GRID_COLUMNS - 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            categories.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    row.forEach { usage ->
                        CategoryCard(usage, usage.category == selected, { onToggle(usage.category) }, enabled = enabled, modifier = Modifier.weight(1f))
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun CategoryCard(
    usage: CategoryUsage,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val extended = MaterialTheme.extendedColors
    // In the grid, Apps uses primaryContainer so it doesn't match Audio.
    val colors = if (usage.category == FileCategory.APP) {
        ColorPair(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
    } else {
        extended.category(usage.category)
    }
    val name = stringResource(usage.category.pluralLabelRes())
    val count = pluralStringResource(R.plurals.file_count, usage.fileCount, usage.fileCount)
    // Tapping filters the recent list; the selected tile gets an outline.
    Surface(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = "$name, $count" },
        shape = ShapeTokens.CategoryCard,
        color = colors.container,
        contentColor = colors.onContainer,
        border = if (selected) BorderStroke(Dimens.FocusBorder, colors.onContainer) else null,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.m + Spacing.xs / 2),
            verticalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            Icon(painterResource(usage.category.iconRes()), contentDescription = null)
            Column {
                Text(name, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(count, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

private const val GRID_COLUMNS = 3
