package com.tailrace.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import com.tailrace.app.R
import com.tailrace.app.engine.SpeedHistory
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors

/**
 * Where the graph's points go in a box of [size]: the newest at the end of the line (the left in a
 * right-to-left language), a minute across the whole width, so a download that just began fills
 * only the end. The fastest second reaches [HEADROOM] of the height.
 */
internal fun speedPoints(speeds: List<Long>, size: Size, rtl: Boolean): List<Offset> {
    val top = speeds.maxOrNull()?.takeIf { it > 0 } ?: return emptyList()
    if (speeds.size < 2) return emptyList()
    val step = size.width / (SpeedHistory.SECONDS - 1)
    return speeds.mapIndexed { i, speed ->
        val x = size.width - (speeds.lastIndex - i) * step
        Offset(if (rtl) size.width - x else x, size.height * (1f - HEADROOM * speed / top))
    }
}

/** The speeds of the last minute as a line over a filled area. The speed itself is always written beside it: this says nothing to a screen reader. */
@Composable
fun SpeedGraph(speeds: List<Long>, line: Color, fill: Color, modifier: Modifier = Modifier) {
    Spacer(
        modifier.drawWithCache {
            val points = speedPoints(speeds, size, rtl = layoutDirection == LayoutDirection.Rtl)
            val stroke = Stroke(Dimens.GraphLine.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val curve = Path()
            points.forEachIndexed { i, p -> if (i == 0) curve.moveTo(p.x, p.y) else curve.lineTo(p.x, p.y) }
            val area = Path().apply {
                if (points.isNotEmpty()) {
                    addPath(curve)
                    lineTo(points.last().x, size.height)
                    lineTo(points.first().x, size.height)
                    close()
                }
            }
            onDrawBehind {
                if (points.isNotEmpty()) {
                    drawPath(area, fill)
                    drawPath(curve, line, style = stroke)
                }
            }
        },
    )
}

/** The speed now with the last minute's graph under it, for a download's Details. */
@Composable
fun SpeedPanel(bytesPerSecond: Long, recent: List<Long>, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        shape = ShapeTokens.Inset,
        color = MaterialTheme.extendedColors.cardInset,
        contentColor = scheme.onSurface,
    ) {
        Column {
            Row(
                Modifier.padding(start = Spacing.l, end = Spacing.l, top = Spacing.m),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                Text(
                    stringResource(R.string.speed_last_minute),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(speedText(bytesPerSecond), style = MaterialTheme.typography.titleSmallEmphasized)
            }
            SpeedGraph(recent, line = scheme.primary, fill = scheme.primary.copy(alpha = GRAPH_FILL), modifier = Modifier.fillMaxWidth().height(Dimens.SpeedGraph))
        }
    }
}

private const val HEADROOM = 0.86f
private const val GRAPH_FILL = 0.14f
