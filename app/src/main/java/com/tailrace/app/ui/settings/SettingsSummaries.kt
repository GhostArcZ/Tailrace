package com.tailrace.app.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import com.tailrace.app.data.backup.AutoBackupState
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.Organize
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.ThemeMode
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.components.speedUnitText
import com.tailrace.app.ui.components.timeText
import com.tailrace.app.ui.theme.supportsDynamicColor
import com.tailrace.app.util.folderPath

@Composable
internal fun summary(vararg parts: String?): String = parts.filterNotNull().joinToString(" · ")

@Composable
internal fun savingSummary(s: AppSettings) = summary(
    folderText(folderPath(s.defaultFolder)),
    stringResource(
        when (s.organize) {
            Organize.OFF -> R.string.summary_not_sorted
            Organize.BY_TYPE -> R.string.summary_sorted_type
            Organize.BY_SITE -> R.string.summary_sorted_site
        },
    ),
)

@Composable
internal fun speedSummary(s: AppSettings) = summary(
    stringResource(R.string.summary_at_once, numberText(s.maxSimultaneous)),
    pluralStringResource(R.plurals.connections_count, s.defaultConnections, s.defaultConnections),
    if (s.speedLimit > 0) "${SpeedInput.text(s.speedLimitValue)} ${speedUnitText(s.speedLimitUnit)}" else stringResource(R.string.summary_no_limit),
)

@Composable
internal fun whenSummary(s: AppSettings): String {
    val hours = s.downloadHours?.takeUnless { it.allDay }
    return summary(
        if (hours == null) stringResource(R.string.summary_any_time) else stringResource(R.string.summary_hours, timeText(hours.startTime), timeText(hours.endTime)),
        stringResource(if (s.wifiOnlyByDefault) R.string.wifi_only else R.string.summary_any_network),
        when {
            s.chargingOnly -> stringResource(R.string.settings_charging_only)
            s.minBatteryPercent > 0 -> stringResource(R.string.summary_battery_above, stringResource(R.string.percent, s.minBatteryPercent))
            else -> stringResource(R.string.summary_any_battery)
        },
    )
}

@Composable
internal fun browserSummary(s: AppSettings) =
    summary(searchEngineName(s.searchEngine), stringResource(if (s.adBlock) R.string.summary_ads_blocked else R.string.summary_ads_not_blocked))

@Composable
internal fun torrentsSummary(s: AppSettings) = summary(
    when (s.seedGoal) {
        SeedGoal.OFF -> stringResource(R.string.summary_no_sharing)
        SeedGoal.ALWAYS -> stringResource(R.string.summary_sharing_always)
        SeedGoal.RATIO_1, SeedGoal.RATIO_2 -> stringResource(R.string.summary_sharing_until, seedGoalText(s.seedGoal))
    },
    if (s.torrentVpnOnly) stringResource(R.string.settings_vpn_only) else null,
)

@Composable
internal fun lookSummary(s: AppSettings) = summary(
    if (s.useWallpaperColors && supportsDynamicColor) stringResource(R.string.summary_wallpaper_colors) else null,
    stringResource(
        when (s.themeMode) {
            ThemeMode.SYSTEM -> R.string.summary_theme_system
            ThemeMode.LIGHT -> R.string.summary_theme_light
            ThemeMode.DARK -> R.string.summary_theme_dark
        },
    ),
    chosenLanguageName() ?: stringResource(R.string.summary_phone_language),
)

@Composable
internal fun dataSummary(s: AppSettings, backup: AutoBackupState) = summary(
    stringResource(
        when {
            !backup.on -> R.string.summary_no_backup
            backup.failing -> R.string.summary_backup_failing
            else -> R.string.summary_backup_on
        },
    ),
    if (s.statsEnabled) stringResource(R.string.stats_title) else null,
)
