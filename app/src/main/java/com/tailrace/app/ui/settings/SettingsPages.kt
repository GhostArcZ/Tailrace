package com.tailrace.app.ui.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import com.tailrace.app.data.backup.AutoBackupState
import com.tailrace.app.data.settings.LastHours
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.Organize
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.domain.model.ThemeMode
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.supportsDynamicColor
import com.tailrace.app.util.folderPath

/** The groups Settings is split into: each is a page of its own. The proxy is a sheet, so it has none. */
enum class SettingsPage(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    SAVING(R.string.settings_page_saving, R.drawable.ic_folder),
    SPEED(R.string.settings_page_speed, R.drawable.ic_speed),
    WHEN(R.string.settings_page_when, R.drawable.ic_schedule),
    BROWSER(R.string.settings_section_browser, R.drawable.ic_public),
    TORRENTS(R.string.settings_section_torrents, R.drawable.ic_torrent),
    LOOK(R.string.settings_page_look, R.drawable.ic_palette),
    DATA(R.string.settings_page_data, R.drawable.ic_inventory_2),
}

/** The scrolling column every Settings page is laid out in. */
@Composable
internal fun SettingsColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = Dimens.MaxContentWidth)
            // The keyboard takes its height off the scrolling area (the window doesn't resize for it), so a
            // field being typed in can be scrolled above it instead of staying under it.
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + Spacing.xxl),
        content = content,
    )
}

@Composable
internal fun SettingsPageContent(
    page: SettingsPage,
    state: SettingsUiState.Ready,
    onEvent: (SettingsEvent) -> Unit,
    onPickFolder: () -> Unit,
    backups: BackupActions,
    onOpenStats: () -> Unit,
    checkServer: suspend (String) -> Boolean,
) {
    val settings = state.settings
    when (page) {
        SettingsPage.SAVING -> SavingPage(settings, onEvent, onPickFolder)
        SettingsPage.SPEED -> SpeedPage(settings, state.lastHours, onEvent)
        SettingsPage.WHEN -> WhenPage(settings, state.lastHours, onEvent)
        SettingsPage.BROWSER -> BrowserPage(settings, onEvent, checkServer)
        SettingsPage.TORRENTS -> TorrentSettings(settings, state.vpn, onEvent)
        SettingsPage.LOOK -> LookPage(settings, onEvent)
        SettingsPage.DATA -> DataPage(settings, state.autoBackup, onEvent, backups, onOpenStats)
    }
}

@Composable
private fun SavingPage(settings: AppSettings, onEvent: (SettingsEvent) -> Unit, onPickFolder: () -> Unit) {
    GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
        GroupedItem(GroupPosition.First, onClick = onPickFolder) {
            LinkSetting(
                icon = R.drawable.ic_folder,
                title = stringResource(R.string.settings_default_folder),
                body = folderText(folderPath(settings.defaultFolder)).let {
                    if (settings.defaultFolderLost) stringResource(R.string.settings_folder_lost, it) else it
                },
                action = if (settings.defaultFolder != AppSettings.DEFAULT_FOLDER) {
                    {
                        TextButton(onClick = { onEvent(SettingsEvent.DefaultFolder(AppSettings.DEFAULT_FOLDER)) }) {
                            Text(stringResource(R.string.settings_reset_folder))
                        }
                    }
                } else {
                    null
                },
            )
        }
        GroupedItem(GroupPosition.Middle) {
            ChoiceSetting(R.drawable.ic_folder_open, stringResource(R.string.settings_organize), body = stringResource(R.string.settings_organize_body)) {
                ConnectedChoiceGroup(
                    options = Organize.entries,
                    selected = settings.organize,
                    onSelect = { onEvent(SettingsEvent.Organize(it)) },
                    label = {
                        stringResource(
                            when (it) {
                                Organize.OFF -> R.string.settings_organize_off
                                Organize.BY_TYPE -> R.string.settings_organize_type
                                Organize.BY_SITE -> R.string.settings_organize_site
                            },
                        )
                    },
                )
            }
        }
        GroupedItem(GroupPosition.Middle) {
            SwitchSetting(
                icon = R.drawable.ic_open_in_new,
                title = stringResource(R.string.settings_open_when_done),
                body = stringResource(R.string.settings_open_when_done_body),
                checked = settings.openWhenDone,
                onCheckedChange = { onEvent(SettingsEvent.OpenWhenDone(it)) },
            )
        }
        GroupedItem(GroupPosition.Middle) {
            SwitchSetting(
                icon = R.drawable.ic_inventory_2,
                title = stringResource(R.string.settings_extract_zips),
                body = stringResource(R.string.settings_extract_zips_body),
                checked = settings.extractZips,
                onCheckedChange = { onEvent(SettingsEvent.ExtractZips(it)) },
            )
        }
        GroupedItem(GroupPosition.Last) {
            SwitchSetting(
                icon = R.drawable.ic_verified_user,
                title = stringResource(R.string.settings_auto_verify),
                body = stringResource(R.string.settings_auto_verify_body),
                checked = settings.autoVerifyByDefault,
                onCheckedChange = { onEvent(SettingsEvent.AutoVerify(it)) },
            )
        }
    }
}

@Composable
private fun SpeedPage(settings: AppSettings, lastHours: LastHours, onEvent: (SettingsEvent) -> Unit) {
    GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
        GroupedItem(GroupPosition.First) {
            ChoiceSetting(R.drawable.ic_download, stringResource(R.string.settings_max_simultaneous)) {
                ConnectedChoiceGroup(
                    options = AppSettings.SimultaneousChoices,
                    selected = settings.maxSimultaneous,
                    onSelect = { onEvent(SettingsEvent.MaxSimultaneous(it)) },
                    label = { numberText(it) },
                )
            }
        }
        GroupedItem(GroupPosition.Middle) {
            ChoiceSetting(R.drawable.ic_lan, stringResource(R.string.settings_default_connections)) {
                ConnectedChoiceGroup(
                    options = AppSettings.ConnectionChoices,
                    selected = settings.defaultConnections,
                    onSelect = { onEvent(SettingsEvent.DefaultConnections(it)) },
                    label = { numberText(it) },
                )
            }
        }
        GroupedItem(GroupPosition.Middle) {
            ChoiceSetting(R.drawable.ic_speed, stringResource(R.string.settings_speed_format), body = stringResource(R.string.settings_speed_format_body)) {
                ConnectedChoiceGroup(
                    options = SpeedFormat.entries,
                    selected = settings.speedFormat,
                    onSelect = { onEvent(SettingsEvent.SpeedFormat(it)) },
                    label = { stringResource(if (it == SpeedFormat.BYTES) R.string.speed_format_bytes else R.string.speed_format_bits) },
                )
            }
        }
        GroupedItem(GroupPosition.Last) { SpeedLimitSetting(settings, lastHours.speedLimit, onEvent) }
    }
}

@Composable
private fun WhenPage(settings: AppSettings, lastHours: LastHours, onEvent: (SettingsEvent) -> Unit) {
    GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
        GroupedItem(GroupPosition.First) {
            DownloadHoursSetting(settings.downloadHours, lastHours.downloads) { onEvent(SettingsEvent.DownloadHours(it)) }
        }
        GroupedItem(GroupPosition.Middle) {
            SwitchSetting(
                icon = R.drawable.ic_wifi,
                title = stringResource(R.string.settings_wifi_only),
                body = stringResource(R.string.settings_wifi_only_body),
                checked = settings.wifiOnlyByDefault,
                onCheckedChange = { onEvent(SettingsEvent.WifiOnly(it)) },
            )
        }
        GroupedItem(GroupPosition.Middle) {
            SwitchSetting(
                icon = R.drawable.ic_battery,
                title = stringResource(R.string.settings_charging_only),
                body = stringResource(R.string.settings_charging_only_body),
                checked = settings.chargingOnly,
                onCheckedChange = { onEvent(SettingsEvent.ChargingOnly(it)) },
            )
        }
        GroupedItem(GroupPosition.Middle) {
            // Charging only already covers a low battery: the level matters only without it.
            ChoiceSetting(R.drawable.ic_battery, stringResource(R.string.settings_min_battery), body = stringResource(R.string.settings_min_battery_body)) {
                ConnectedChoiceGroup(
                    options = AppSettings.BatteryChoices,
                    selected = settings.minBatteryPercent.takeIf { it in AppSettings.BatteryChoices } ?: 0,
                    onSelect = { onEvent(SettingsEvent.MinBattery(it)) },
                    label = { if (it == 0) stringResource(R.string.settings_min_battery_off) else stringResource(R.string.percent, it) },
                    enabled = { !settings.chargingOnly },
                )
            }
        }
        GroupedItem(GroupPosition.Last) {
            SwitchSetting(
                icon = R.drawable.ic_link,
                title = stringResource(R.string.settings_start_shared),
                body = stringResource(R.string.settings_start_shared_body),
                checked = settings.startSharedLinks,
                onCheckedChange = { onEvent(SettingsEvent.StartSharedLinks(it)) },
            )
        }
    }
}

@Composable
private fun BrowserPage(settings: AppSettings, onEvent: (SettingsEvent) -> Unit, checkServer: suspend (String) -> Boolean) {
    var pickingServer by rememberSaveable { mutableStateOf(false) }
    var pickingQuality by rememberSaveable { mutableStateOf(false) }
    GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
        GroupedItem(GroupPosition.First, onClick = { pickingQuality = true }) {
            LinkSetting(R.drawable.ic_videocam, stringResource(R.string.settings_video_quality), videoQualityName(settings.videoQuality))
        }
        if (pickingQuality) {
            ChoiceDialog(
                title = stringResource(R.string.settings_video_quality),
                body = stringResource(R.string.settings_video_quality_body),
                options = VideoQuality.entries,
                current = settings.videoQuality,
                name = { videoQualityName(it) },
                onSelect = {
                    pickingQuality = false
                    onEvent(SettingsEvent.VideoQualityChanged(it))
                },
                onDismiss = { pickingQuality = false },
            )
        }
        GroupedItem(GroupPosition.Middle) {
            SwitchSetting(
                icon = R.drawable.ic_block,
                title = stringResource(R.string.settings_adblock),
                body = stringResource(R.string.settings_adblock_body),
                checked = settings.adBlock,
                onCheckedChange = { onEvent(SettingsEvent.AdBlock(it)) },
            )
        }
        GroupedItem(GroupPosition.Middle, onClick = { pickingServer = true }) {
            LinkSetting(R.drawable.ic_public, stringResource(R.string.settings_adblock_server), adBlockServerName(settings.adBlockServer))
        }
        var pickingSearch by rememberSaveable { mutableStateOf(false) }
        GroupedItem(GroupPosition.Last, onClick = { pickingSearch = true }) {
            LinkSetting(R.drawable.ic_search, stringResource(R.string.settings_search_engine), searchEngineName(settings.searchEngine))
        }
        if (pickingSearch) {
            ChoiceDialog(
                title = stringResource(R.string.settings_search_engine),
                options = SearchEngine.entries,
                current = settings.searchEngine,
                name = { searchEngineName(it) },
                onSelect = {
                    pickingSearch = false
                    onEvent(SettingsEvent.SearchEngineChanged(it))
                },
                onDismiss = { pickingSearch = false },
            )
        }
    }
    if (pickingServer) {
        AdBlockServerDialog(
            current = settings.adBlockServer,
            check = checkServer,
            onSave = {
                pickingServer = false
                onEvent(SettingsEvent.AdBlockServer(it))
            },
            onDismiss = { pickingServer = false },
        )
    }
}

@Composable
private fun LookPage(settings: AppSettings, onEvent: (SettingsEvent) -> Unit) {
    GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
        GroupedItem(GroupPosition.First) {
            SwitchSetting(
                icon = R.drawable.ic_palette,
                title = stringResource(R.string.settings_wallpaper_colors),
                body = stringResource(
                    if (supportsDynamicColor) R.string.settings_wallpaper_colors_body else R.string.settings_wallpaper_colors_unavailable,
                ),
                checked = settings.useWallpaperColors && supportsDynamicColor,
                enabled = supportsDynamicColor,
                onCheckedChange = { onEvent(SettingsEvent.WallpaperColors(it)) },
            )
        }
        GroupedItem(GroupPosition.Middle) {
            ChoiceSetting(R.drawable.ic_dark_mode, stringResource(R.string.settings_theme)) {
                ConnectedChoiceGroup(
                    options = ThemeMode.entries,
                    selected = settings.themeMode,
                    onSelect = { onEvent(SettingsEvent.Theme(it)) },
                    label = {
                        stringResource(
                            when (it) {
                                ThemeMode.SYSTEM -> R.string.theme_system
                                ThemeMode.LIGHT -> R.string.theme_light
                                ThemeMode.DARK -> R.string.theme_dark
                            },
                        )
                    },
                )
            }
        }
        LanguageSetting()
    }
}

@Composable
private fun DataPage(settings: AppSettings, autoBackup: AutoBackupState, onEvent: (SettingsEvent) -> Unit, backups: BackupActions, onOpenStats: () -> Unit) {
    GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
        GroupedItem(GroupPosition.First) {
            SwitchSetting(
                icon = R.drawable.ic_speed,
                title = stringResource(R.string.stats_title),
                body = stringResource(R.string.settings_stats_body),
                checked = settings.statsEnabled,
                onCheckedChange = { onEvent(SettingsEvent.StatsEnabled(it)) },
            )
        }
        // Off by default: the page can only be opened once Statistics is turned on.
        if (settings.statsEnabled) {
            GroupedItem(GroupPosition.Middle, onClick = onOpenStats) {
                LinkSetting(R.drawable.ic_arrow_forward, stringResource(R.string.settings_stats_open))
            }
        }
        GroupedItem(GroupPosition.Middle, onClick = backups.onExport) {
            LinkSetting(R.drawable.ic_share, stringResource(R.string.backup_export), stringResource(R.string.backup_export_body), action = {})
        }
        AutoBackupRows(autoBackup, backups)
        GroupedItem(GroupPosition.Last, onClick = backups.onImport) {
            LinkSetting(R.drawable.ic_download, stringResource(R.string.backup_import), stringResource(R.string.backup_import_body), action = {})
        }
    }
}
