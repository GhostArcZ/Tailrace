package com.tailrace.app.ui.stats

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.tailrace.app.ui.components.AppSnackbar
import com.tailrace.app.ui.components.inLanguage
import com.tailrace.app.R
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.engine.TimeSource
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.ExpressiveShapes
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.util.launchAction
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@HiltViewModel
class StatsViewModel @Inject constructor(
    repository: DownloadRepository,
    private val settings: SettingsRepository,
    private val time: TimeSource,
) : ViewModel() {
    val state: StateFlow<Statistics?> = combine(repository.downloads, settings.settings) { downloads, s ->
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(time.nowMs()).atZone(zone).toLocalDate()
        Statistics.of(downloads, today, zone, s.statsSince?.let(Instant::ofEpochMilli), s.adsBlockedCount)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /** What [delete] replaced, for its undo. */
    private var before: Long? = null
    private var beforeAdsBlocked: Long = 0L

    /** Statistics start again from now. No download or file is touched. */
    fun delete() {
        before = state.value?.since?.toEpochMilli()
        beforeAdsBlocked = state.value?.adsBlocked ?: 0L
        viewModelScope.launchAction("delete statistics") {
            settings.setStatsSince(time.nowMs())
            settings.setAdsBlockedCount(0L)
        }
    }

    fun undoDelete() {
        viewModelScope.launchAction("undo deleting statistics") {
            settings.setStatsSince(before)
            settings.setAdsBlockedCount(beforeAdsBlocked)
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

@Composable
fun StatsRoute(onBack: () -> Unit, viewModel: StatsViewModel = hiltViewModel()) {
    val stats by viewModel.state.collectAsStateWithLifecycle()
    StatsScreen(stats, onBack, onDelete = viewModel::delete, onUndoDelete = viewModel::undoDelete)
}

/** What was downloaded: in all, its standouts, week by week, and from which sites. */
@Composable
fun StatsScreen(stats: Statistics?, onBack: () -> Unit, onDelete: () -> Unit = {}, onUndoDelete: () -> Unit = {}) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var confirming by rememberSaveable { mutableStateOf(false) }
    val deletedMessage = stringResource(R.string.stats_deleted)
    val undoLabel = stringResource(R.string.action_undo)
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbar) { AppSnackbar(it) } },
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.stats_title), modifier = Modifier.semantics { heading() }) },
                subtitle = { Text(if (stats != null) sinceText(stats.since) else "") },
                navigationIcon = {
                    IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (stats != null && !stats.isEmpty) {
                        IconButton(onClick = { confirming = true }, shapes = IconButtonDefaults.shapes()) {
                            Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.stats_delete))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()), contentAlignment = Alignment.TopCenter) {
            when {
                stats == null -> {
                    val loading = stringResource(R.string.loading)
                    AppLoadingIndicator(
                        modifier = Modifier.padding(Spacing.xxl * 2).semantics { contentDescription = loading },
                    )
                }
                stats.isEmpty -> EmptyState(
                    icon = R.drawable.ic_speed,
                    title = stringResource(if (stats.since != null) R.string.stats_empty_since_title else R.string.stats_empty_title),
                    body = if (stats.since != null) {
                        stringResource(R.string.stats_empty_since_body, dateText(stats.since))
                    } else {
                        stringResource(R.string.stats_empty_body)
                    },
                )
                else -> StatsContent(stats)
            }
        }
    }
    if (confirming) {
        DeleteStatsDialog(
            onConfirm = {
                confirming = false
                onDelete()
                scope.launch {
                    if (snackbar.showSnackbar(deletedMessage, undoLabel, withDismissAction = true) == SnackbarResult.ActionPerformed) onUndoDelete()
                }
            },
            onDismiss = { confirming = false },
        )
    }
}

@Composable
private fun sinceText(since: Instant?): String =
    if (since == null) stringResource(R.string.stats_all_time) else stringResource(R.string.stats_since, dateText(since))

@Composable
private fun dateText(at: Instant): String =
    at.atZone(ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).inLanguage(currentLocale()))

/** "Delete statistics?": what goes (the numbers) and what stays (every download and file). */
@Composable
private fun DeleteStatsDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
        title = { Text(stringResource(R.string.stats_delete_title)) },
        text = { Text(stringResource(R.string.stats_delete_body)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.stats_delete_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun StatsContent(stats: Statistics) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = Dimens.MaxContentWidth)
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = Spacing.xxl * 2)
            .testTag(STATS_TAG),
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        SummaryCard(stats, Modifier.padding(horizontal = Dimens.ScreenGutter))
        if (stats.adsBlocked > 0L) {
            AdsBlockedCard(stats.adsBlocked, Modifier.padding(horizontal = Dimens.ScreenGutter))
        }
        StandoutTiles(stats, Modifier.padding(horizontal = Dimens.ScreenGutter))
        SectionHeader(stringResource(R.string.stats_weeks))
        WeeklyChart(stats.weeks, Modifier.padding(horizontal = Dimens.ScreenGutter))
        if (stats.sites.isNotEmpty()) {
            SectionHeader(stringResource(R.string.stats_sites))
            SiteList(stats.sites, Modifier.padding(horizontal = Dimens.ScreenGutter))
        }
    }
}

/** The total, large, as the Downloads screen's card shows what is downloading now. */
@Composable
private fun SummaryCard(stats: Statistics, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val files = pluralStringResource(R.plurals.stats_files_count, stats.files, stats.files)
    val sites = pluralStringResource(R.plurals.stats_sites_count, stats.siteCount, stats.siteCount)
    val label = stringResource(R.string.stats_total)
    val total = bytesText(stats.totalBytes)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$label $total. $files · $sites" },
        shape = ShapeTokens.Card,
        color = scheme.primaryContainer,
        contentColor = scheme.onPrimaryContainer,
    ) {
        Row(Modifier.padding(Spacing.xl), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(label, style = MaterialTheme.typography.labelLarge)
                Text(total, style = MaterialTheme.typography.displaySmallEmphasized, maxLines = 1)
                Text("$files · $sites", style = MaterialTheme.typography.bodyMedium)
            }
            ShapedIcon(R.drawable.ic_download, ExpressiveShapes.Cookie9, scheme.primary, scheme.onPrimary, Modifier.size(HeroBadge))
        }
    }
}

@Composable
private fun AdsBlockedCard(count: Long, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val locale = currentLocale()
    val formatted = remember(count, locale) { java.text.NumberFormat.getIntegerInstance(locale).format(count) }
    val title = stringResource(R.string.stats_ads_blocked_title)
    val subtitle = pluralStringResource(R.plurals.stats_ads_blocked_count, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), formatted)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$title. $subtitle" },
        shape = ShapeTokens.CategoryCard,
        color = scheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(Spacing.l),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            ShapedIcon(R.drawable.ic_block, ExpressiveShapes.Cookie6, scheme.secondaryContainer, scheme.onSecondaryContainer, Modifier.size(Dimens.CategoryTile))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
                Text(title, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                Text(subtitle, style = MaterialTheme.typography.titleLargeEmphasized)
            }
        }
    }
}

/** Four tiles, each with its own shape: the average and best speed, the largest file, the sites. */
@Composable
private fun StandoutTiles(stats: Statistics, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val locale = currentLocale()
    val dayFormat = remember(locale) {
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEMMMd"), locale).inLanguage(locale)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Row(
            modifier = Modifier.height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            StatCard(
                icon = R.drawable.ic_speed,
                shape = ExpressiveShapes.Sunny,
                colors = scheme.secondaryContainer to scheme.onSecondaryContainer,
                label = stringResource(R.string.stats_speed),
                value = stats.averageSpeed?.let { speedText(it) } ?: "—",
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            StatCard(
                icon = R.drawable.ic_skip_next,
                shape = ExpressiveShapes.Pill,
                colors = scheme.tertiaryContainer to scheme.onTertiaryContainer,
                label = stringResource(R.string.stats_fastest),
                value = stats.fastest?.let { speedText(it.value) } ?: "—",
                detail = stats.fastest?.name,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
        Row(
            modifier = Modifier.height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            StatCard(
                icon = R.drawable.ic_inventory_2,
                shape = ExpressiveShapes.Cookie4,
                colors = scheme.tertiaryContainer to scheme.onTertiaryContainer,
                label = stringResource(R.string.stats_largest),
                value = stats.largest?.let { bytesText(it.value) } ?: "—",
                detail = stats.largest?.name,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            StatCard(
                icon = R.drawable.ic_schedule,
                shape = ExpressiveShapes.Clover4,
                colors = scheme.secondaryContainer to scheme.onSecondaryContainer,
                label = stringResource(R.string.stats_busiest_day),
                value = stats.busiestDay?.let { bytesText(it.bytes) } ?: "—",
                detail = stats.busiestDay?.day?.format(dayFormat),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun StatCard(
    @DrawableRes icon: Int,
    shape: Shape,
    colors: Pair<Color, Color>,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) { },
        shape = ShapeTokens.CategoryCard,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            ShapedIcon(icon, shape, colors.first, colors.second, Modifier.size(Dimens.CategoryTile).padding(bottom = Spacing.xs))
            Text(label, style = MaterialTheme.typography.labelLarge.copy(hyphens = Hyphens.Auto), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Always a line, so tiles side by side stay one height.
            Text(
                detail ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ShapedIcon(@DrawableRes icon: Int, shape: Shape, container: Color, content: Color, modifier: Modifier = Modifier) {
    Box(modifier.background(container, shape), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null, tint = content)
    }
}

/**
 * Bytes per week, one rounded bar each, in the theme's primary colour (one series: no legend),
 * growing in as the screen opens. A tap on a week names it and its amount above the chart; the
 * latest week with something is named at first.
 */
@Composable
private fun WeeklyChart(weeks: List<WeekBytes>, modifier: Modifier = Modifier) {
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
                            Box(
                                Modifier
                                    .widthIn(max = MaxBar)
                                    .fillMaxWidth()
                                    .fillMaxHeight(fraction * grow.value)
                                    .background(if (index == picked) scheme.primary else scheme.primary.copy(alpha = UNPICKED_ALPHA), BarShape),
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

/** The sites most came from: a lettered badge, the amount, and a bar of its share of the largest. */
@Composable
private fun SiteList(sites: List<SiteBytes>, modifier: Modifier = Modifier) {
    val max = sites.maxOf { it.bytes }.coerceAtLeast(1)
    val scheme = MaterialTheme.colorScheme
    val badge = ExpressiveShapes.Cookie6
    GroupedColumn(modifier) {
        sites.forEachIndexed { index, site ->
            val name = site.host ?: stringResource(R.string.stats_site_torrents)
            GroupedItem(position = groupPosition(index, sites.size)) {
                Row(
                    modifier = Modifier.padding(start = Spacing.l, end = Spacing.l, top = Spacing.m, bottom = Spacing.m),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.l),
                ) {
                    Box(Modifier.size(Dimens.CategoryTile).background(scheme.tertiaryContainer, badge), contentAlignment = Alignment.Center) {
                        Text(
                            name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = scheme.onTertiaryContainer,
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(bytesText(site.bytes), style = MaterialTheme.typography.titleSmallEmphasized)
                        }
                        Text(
                            pluralStringResource(R.plurals.stats_site_files, site.files, site.files),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                        DownloadProgressBar(progress = (site.bytes.toFloat() / max).coerceAtLeast(MIN_BAR), modifier = Modifier.padding(top = Spacing.xs))
                    }
                }
            }
        }
    }
}

internal const val STATS_TAG = "stats"
private val ChartHeight = 168.dp
private val HeroBadge = 72.dp
private val BarGap = 6.dp

/** On a tablet a bar as wide as its column would be a ball. */
private val MaxBar = 44.dp
private val EmptyBar = 4.dp
private val BarShape = RoundedCornerShape(percent = 50)
private const val MIN_BAR = 0.04f
private const val UNPICKED_ALPHA = 0.4f
