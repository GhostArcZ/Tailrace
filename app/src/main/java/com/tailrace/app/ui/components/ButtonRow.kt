package com.tailrace.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp

/**
 * Buttons side by side, sized by [weights] (the design's 2:1 and 1:2 rows). If a label would be
 * cut off at that size (narrow phones, long translations), each gets the width its label needs and
 * a share of what is left; if that is too wide as well, the buttons stack, each full width. Fills
 * the available width.
 */
@Composable
fun FittingButtonRow(
    weights: List<Float>,
    spacing: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        require(measurables.size == weights.size) { "one weight per button" }
        if (measurables.isEmpty()) return@Layout layout(0, 0) {}
        val gap = spacing.roundToPx()
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            (measurables.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) } + gap * (measurables.size - 1))
                .coerceIn(constraints.minWidth, constraints.maxWidth)
        }
        val available = (width - gap * (measurables.size - 1)).coerceAtLeast(0)
        val total = weights.sum().coerceAtLeast(0.0001f)
        val shares = IntArray(measurables.size) { i -> (available * weights[i] / total).toInt() }
        val remainder = available - shares.sum()
        if (remainder > 0) shares[shares.lastIndex] += remainder
        val needed = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        if (needed.indices.any { needed[it] > shares[it] }) {
            val spare = (available - needed.sum()).coerceAtLeast(0)
            needed.forEachIndexed { i, own -> shares[i] = own + (spare * weights[i] / total).toInt() }
            shares[shares.lastIndex] += (available - shares.sum()).coerceAtLeast(0)
        }
        val fits = available > 0 && shares.sum() <= available
        if (fits) {
            val placeables = measurables.mapIndexed { i, m ->
                m.measure(Constraints(minWidth = shares[i], maxWidth = shares[i], maxHeight = constraints.maxHeight))
            }
            val height = placeables.maxOf { it.height }
            layout(width, height) {
                var x = 0
                placeables.forEach {
                    it.placeRelative(x, (height - it.height) / 2)
                    x += it.width + gap
                }
            }
        } else {
            val placeables = measurables.map {
                it.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = constraints.maxHeight))
            }
            val height = placeables.sumOf { it.height } + gap * (placeables.size - 1)
            layout(width, height) {
                var y = 0
                placeables.forEach {
                    it.placeRelative(0, y)
                    y += it.height + gap
                }
            }
        }
    }
}
