package com.tailrace.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import com.tailrace.app.domain.model.SegmentProgress
import com.tailrace.app.ui.theme.Dimens

/** The room [DownloadWavyBar] takes: other bars in its place get the same, so nothing below moves. */
val DownloadBarHeight: Dp get() = WavyProgressIndicatorDefaults.LinearContainerHeight

/** Linear progress with the M3 gap and stop indicator, animated between updates (indeterminate when [progress] is null). */
@Composable
fun DownloadProgressBar(
    progress: Float?,
    modifier: Modifier = Modifier,
    thickness: Dp = Dimens.ThinProgress,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.secondaryContainer,
) {
    if (progress == null) {
        LinearProgressIndicator(
            modifier = modifier
                .fillMaxWidth()
                .height(thickness),
            color = color,
            trackColor = trackColor,
            strokeCap = StrokeCap.Round,
            gapSize = Dimens.ProgressGap,
        )
        return
    }
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "progress",
    )
    LinearProgressIndicator(
        progress = { animated },
        modifier = modifier
            .fillMaxWidth()
            .height(thickness),
        color = color,
        trackColor = trackColor,
        strokeCap = StrokeCap.Round,
        gapSize = Dimens.ProgressGap,
    )
}

/**
 * A download card's wavy bar: waving while [moving], level while not, and with no [progress] the
 * one that runs back and forth. It is drawn in a layer of its own, so its wave moving every frame
 * redraws only itself, not the card and page around it. Not [animate]d (its page out of sight),
 * it only keeps its room.
 */
@Composable
fun DownloadWavyBar(progress: Float?, moving: Boolean, modifier: Modifier = Modifier, animate: Boolean = true) {
    val bar = modifier.fillMaxWidth().graphicsLayer()
    when {
        !animate -> Spacer(bar.height(WavyProgressIndicatorDefaults.LinearContainerHeight))
        progress != null -> LinearWavyProgressIndicator(progress = { progress }, modifier = bar, amplitude = { if (moving) 1f else 0f })
        else -> LinearWavyProgressIndicator(modifier = bar)
    }
}

/** One rounded 14dp bar per range of the file, as wide as its share of it, each filling with its own progress. */
@Composable
fun SegmentedConnectionBar(segments: List<SegmentProgress>, modifier: Modifier = Modifier) {
    if (segments.isEmpty()) return
    val fill = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.secondaryContainer
    val animSpec = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    val bars = remember(segments) { segments.joinedWhenMany() }
    val fractions = bars.map { bar ->
        // By where it starts: a range split off another is a bar of its own, and the others go on as they were.
        key(bar.start) {
            animateFloatAsState(
                targetValue = bar.fraction,
                animationSpec = animSpec,
                label = "segment",
            )
        }
    }
    val total = bars.sumOf { it.length.coerceAtLeast(1) }.toFloat()
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(Dimens.SegmentBar)
            .clearAndSetSemantics { },
    ) {
        val count = fractions.size
        val gap = Dimens.SegmentGap.toPx()
        val room = (size.width - gap * (count - 1)).coerceAtLeast(0f)
        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
        var at = 0f
        for (i in 0 until count) {
            val segWidth = room * (bars[i].length.coerceAtLeast(1) / total)
            val left = if (rtl) size.width - at - segWidth else at
            at += segWidth + gap
            val radius = minOf(size.height, segWidth).let { CornerRadius(it / 2f, it / 2f) }
            drawRoundRect(
                color = track,
                topLeft = Offset(left, 0f),
                size = Size(segWidth, size.height),
                cornerRadius = radius,
            )
            val f = fractions[i].value
            if (f > 0f) {
                val fillW = segWidth * f
                val fillLeft = if (rtl) left + (segWidth - fillW) else left
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(fillLeft, 0f),
                    size = Size(fillW, size.height),
                    cornerRadius = radius,
                )
            }
        }
    }
}

/**
 * The ranges with those that are done joined to what follows them, once there are more than
 * [MAX_BARS]: the file as it fills, instead of slivers.
 */
internal fun List<SegmentProgress>.joinedWhenMany(): List<SegmentProgress> {
    if (size <= MAX_BARS) return this
    return fold(ArrayList<SegmentProgress>()) { bars, next ->
        val last = bars.lastOrNull()
        if (last != null && last.written >= last.length && last.endInclusive + 1 == next.start) {
            bars[bars.lastIndex] = SegmentProgress(last.start, next.endInclusive, last.written + next.written)
        } else {
            bars += next
        }
        bars
    }
}

private const val MAX_BARS = 16
