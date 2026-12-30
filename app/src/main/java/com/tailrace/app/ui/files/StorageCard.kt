package com.tailrace.app.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.tailrace.app.R
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.pluralLabelRes
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors

@Composable
internal fun StorageCard(chart: StorageChart, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.extendedColors.chart
    TailraceCard(modifier = modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(bytesText(chart.usedBytes), style = MaterialTheme.typography.headlineMediumEmphasized, modifier = Modifier.alignByBaseline())
            Text(
                stringResource(R.string.storage_of_total_used, bytesText(chart.totalBytes)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.alignByBaseline(),
            )
        }
        StorageBar(chart)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
        ) {
            chart.segments.forEachIndexed { index, segment ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2)) {
                    Box(
                        Modifier
                            .size(Dimens.LegendDot)
                            .background(colors[index % colors.size], ShapeTokens.Full),
                    )
                    Text(
                        // The null bucket is the rest of the device, not a download category.
                        stringResource(segment.category?.pluralLabelRes() ?: R.string.storage_everything_else),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Segments sized by bytes over total capacity; free space is the neutral track. */
@Composable
private fun StorageBar(chart: StorageChart) {
    val colors = MaterialTheme.extendedColors.chart
    val total = chart.totalBytes.coerceAtLeast(1).toFloat()
    val pieces = chart.segments.mapIndexed { i, s -> colors[i % colors.size] to s.bytes } +
        (MaterialTheme.colorScheme.surfaceContainerHigh to chart.freeBytes)
    val visible = pieces.filter { it.second > 0 }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Dimens.StorageBar)
            .clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(Dimens.StorageGap),
    ) {
        visible.forEachIndexed { index, (color, bytes) ->
            val outer = Dimens.StorageBar / 2
            val inner = Dimens.StorageGap
            val shape = RoundedCornerShape(
                topStart = if (index == 0) outer else inner,
                bottomStart = if (index == 0) outer else inner,
                topEnd = if (index == visible.lastIndex) outer else inner,
                bottomEnd = if (index == visible.lastIndex) outer else inner,
            )
            Spacer(
                Modifier
                    .weight(bytes / total)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(color),
            )
        }
    }
}
