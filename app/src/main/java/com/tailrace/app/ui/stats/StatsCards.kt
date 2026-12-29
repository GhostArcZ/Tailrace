package com.tailrace.app.ui.stats

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.ExpressiveShapes
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.inLanguage
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import java.time.format.DateTimeFormatter

/** The total, large, as the Downloads screen's card shows what is downloading now. */
@Composable
internal fun SummaryCard(stats: Statistics, modifier: Modifier = Modifier) {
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
internal fun AdsBlockedCard(count: Long, modifier: Modifier = Modifier) {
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
internal fun StandoutTiles(stats: Statistics, modifier: Modifier = Modifier) {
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

/** The sites most came from: a lettered badge, the amount, and a bar of its share of the largest. */
@Composable
internal fun SiteList(sites: List<SiteBytes>, modifier: Modifier = Modifier) {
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

private val HeroBadge = 72.dp
