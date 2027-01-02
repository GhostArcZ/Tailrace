package com.tailrace.app.ui.stats

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.inLanguage
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

/**
 * Bytes per week, one rounded bar each, in the theme's primary colour (one series: no legend),
 * growing in as the screen opens. A tap on a week names it and its amount above the chart; the
 * latest week with something is named at first.
 */
@Composable
internal fun WeeklyChart(weeks: List<WeekBytes>, modifier: Modifier = Modifier) {
    val locale = currentLocale()
    val dates = remember(locale) {
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd"), locale).inLanguage(locale)
    }
    val mediumDate = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).inLanguage(locale) }
    val max = weeks.maxOf { it.bytes }.coerceAtLeast(1)
    var picked by rememberSaveable { mutableIntStateOf(weeks.indexOfLast { it.bytes > 0 }.takeIf { it >= 0 } ?: weeks.lastIndex) }
    val shown = weeks[picked.coerceIn(weeks.indices)]
    val scheme = MaterialTheme.colorScheme
    val grow = remember { Animatable(0f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(Unit) { grow.animateTo(1f, spec) }
    Surface(modifier = modifier.fillMaxWidth(), shape = ShapeTokens.Card, color = scheme.surfaceContainerLow) {
        Column(Modifier.padding(Spacing.xl)) {
            Text(
                stringResource(R.string.stats_week_of, shown.start.format(mediumDate)),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
            )
            Text(bytesText(shown.bytes), style = MaterialTheme.typography.headlineMediumEmphasized)
            Row(
                modifier = Modifier.fillMaxWidth().height(ChartHeight).padding(top = Spacing.l),
                horizontalArrangement = Arrangement.spacedBy(BarGap),
                verticalAlignment = Alignment.Bottom,
            ) {
                weeks.forEachIndexed { index, week ->
                    val label = stringResource(R.string.stats_week_value, week.start.format(dates), bytesText(week.bytes))
                    // The whole column is the target, taller and wider than its bar.
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(role = Role.Button) { picked = index }
                            .semantics {
                                contentDescription = label
                                selected = index == picked
                            },
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        val fraction = if (week.bytes > 0) (week.bytes.toFloat() / max).coerceAtLeast(MIN_BAR) else 0f
                        // A week with nothing shows a dot on the baseline, so the eight weeks are always there.
                        Box(Modifier.widthIn(max = MaxBar).fillMaxWidth().height(EmptyBar).background(scheme.surfaceContainerHighest, CircleShape))
                        if (fraction > 0f) {
                            val color = if (index == picked) scheme.primary else scheme.primary.copy(alpha = UNPICKED_ALPHA)
                            // It grows as it is drawn: nothing is composed or laid out again for each step.
                            Spacer(
                                Modifier.widthIn(max = MaxBar).fillMaxWidth().fillMaxHeight().drawBehind {
                                    val height = (size.height * fraction * grow.value).coerceAtLeast(0f)
                                    val round = CornerRadius(minOf(size.width, height) / 2)
                                    drawRoundRect(color, Offset(0f, size.height - height), Size(size.width, height), round)
                                },
                            )
                        }
                    }
                }
            }
            WeekDates(weeks.map { it.start.format(dates) }, picked, Modifier.fillMaxWidth().padding(top = Spacing.s).clearAndSetSemantics { })
        }
    }
}

/** The dates under the bars, each in the middle of its own. As many as fit whole: every one, every second, every fourth… */
@Composable
private fun WeekDates(dates: List<String>, picked: Int, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Layout(
        content = {
            dates.forEachIndexed { index, date ->
                Text(date, style = MaterialTheme.typography.labelSmall, color = if (index == picked) scheme.primary else scheme.onSurfaceVariant, maxLines = 1, softWrap = false)
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val texts = measurables.map { it.measure(Constraints()) }
        val gap = BarGap.toPx()
        val column = (constraints.maxWidth - gap * (texts.size - 1)) / texts.size
        val step = dateStep(texts.maxOf { it.width }.toFloat(), column, gap, texts.size)
        layout(constraints.maxWidth, texts.maxOf { it.height }) {
            texts.forEachIndexed { index, text ->
                if (index % step == texts.lastIndex % step) {
                    val x = (index * (column + gap) + (column - text.width) / 2).roundToInt()
                    text.placeRelative(x.coerceIn(0, (constraints.maxWidth - text.width).coerceAtLeast(0)), 0)
                }
            }
        }
    }
}

/** Every how many of [count] bars gets its date, so dates up to [widest] wide don't touch; the ones at the ends are moved in to stay on the card. */
internal fun dateStep(widest: Float, column: Float, gap: Float, count: Int): Int {
    val movedIn = ((widest - column) / 2).coerceAtLeast(0f)
    var step = 1
    while (step < count && step * (column + gap) - movedIn < widest + gap) step *= 2
    return step
}

/** On a tablet a bar as wide as its column would be a ball. */
private val MaxBar = 44.dp
private val EmptyBar = 4.dp
/** The least of a bar that is still seen, of a week or a site with little. */
internal const val MIN_BAR = 0.04f
private const val UNPICKED_ALPHA = 0.4f
private val ChartHeight = 168.dp
private val BarGap = 6.dp
