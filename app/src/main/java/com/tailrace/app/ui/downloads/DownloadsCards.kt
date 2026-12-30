package com.tailrace.app.ui.downloads

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.tailrace.app.R
import com.tailrace.app.ui.components.CookieShape
import com.tailrace.app.ui.components.LocalSpeedFormat
import com.tailrace.app.ui.components.SpeedGraph
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.durationText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.shape
import com.tailrace.app.util.Formatters

/** What all downloads do together: the speed, how many and how long still, Pause all, and the last minute along the bottom. */
@Composable
internal fun HeroCard(hero: HeroSummary, recentSpeeds: List<Long>, paused: Int, onPauseAll: (() -> Unit)?) {
    val extended = MaterialTheme.extendedColors
    val (speed, unit) = if (paused > 0) {
        stringResource(R.string.status_paused) to ""
    } else if (hero.moving) {
        Formatters.speedParts(hero.bytesPerSecond, currentLocale(), LocalSpeedFormat.current)
    } else {
        stringResource(R.string.hero_finishing) to ""
    }
    val active = pluralStringResource(R.plurals.hero_active, hero.activeCount, hero.activeCount)
    val detail = if (paused > 0) pluralStringResource(R.plurals.widget_paused, paused, paused) else hero.etaSeconds?.let { "$active · ${stringResource(R.string.about_time_left, durationText(it))}" } ?: active
    val label = stringResource(R.string.hero_label)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Dimens.ScreenGutter, end = Dimens.ScreenGutter, top = Spacing.s),
        shape = ShapeTokens.Card,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Box {
            if (hero.moving && paused == 0) {
                SpeedGraph(
                    recentSpeeds,
                    line = extended.heroIndicator.copy(alpha = HERO_LINE),
                    fill = extended.heroTrack,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(Dimens.HeroGraph),
                )
            }
            // The button goes under the words where they don't fit side by side (large text).
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.xl, end = Spacing.l, top = Spacing.m, bottom = if (hero.moving) Dimens.HeroGraph else Spacing.l),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier
                        .padding(end = Spacing.s)
                        .semantics(mergeDescendants = true) { contentDescription = listOf(label, "$speed $unit".trim(), detail).joinToString(". ") },
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        Text(speed, style = MaterialTheme.typography.displaySmallEmphasized, softWrap = false, modifier = Modifier.alignByBaseline())
                        if (unit.isNotEmpty()) Text(unit, style = MaterialTheme.typography.titleMedium, modifier = Modifier.alignByBaseline())
                    }
                    Text(detail, style = MaterialTheme.typography.bodyMedium)
                }
                if (onPauseAll != null) {
                    Button(onClick = onPauseAll, modifier = Modifier.heightIn(min = Dimens.TonalButton), contentPadding = PaddingValues(horizontal = Spacing.xl)) {
                        Icon(painterResource(R.drawable.ic_pause), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                        Text(stringResource(R.string.pause_all), style = MaterialTheme.typography.labelLargeEmphasized, modifier = Modifier.padding(start = Spacing.s))
                    }
                }
            }
        }
    }
}

/** Torrents wait for a VPN (Settings → Torrents → Only over a VPN): says so, with the way to turn one on. */
@Composable
internal fun VpnBanner(count: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.extendedColors.warn
    Column(
        modifier = modifier
            .padding(horizontal = Dimens.ScreenGutter, vertical = Spacing.s)
            .fillMaxWidth()
            .background(colors.container, ShapeTokens.Card)
            .padding(start = Spacing.l, top = Spacing.l, end = Spacing.s, bottom = Spacing.xs),
    ) {
        Row(
            modifier = Modifier.padding(end = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Box(
                modifier = Modifier
                    .size(Dimens.CategoryTile)
                    .background(colors.onContainer.copy(alpha = 0.12f), CookieShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_vpn_lock), contentDescription = null, tint = colors.onContainer)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(stringResource(R.string.vpn_banner_title), style = MaterialTheme.typography.titleSmallEmphasized, color = colors.onContainer)
                Text(
                    pluralStringResource(R.plurals.vpn_banner_body, count, count),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onContainer,
                )
            }
        }
        TextButton(
            onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
            modifier = Modifier.align(Alignment.End),
        ) {
            Text(stringResource(R.string.vpn_open_settings), style = MaterialTheme.typography.labelLargeEmphasized, color = colors.onContainer)
        }
    }
}

private const val HERO_LINE = 0.55f
