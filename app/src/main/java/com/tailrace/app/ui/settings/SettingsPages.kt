package com.tailrace.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.R
import com.tailrace.app.data.backup.AutoBackupState
import com.tailrace.app.data.settings.LastHours
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.Organize
import com.tailrace.app.domain.model.ProxyCheck
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.domain.model.ThemeMode
import com.tailrace.app.engine.android.AllFilesAccess
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.components.speedUnitText
import com.tailrace.app.ui.components.timeText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.ui.theme.supportsDynamicColor
import com.tailrace.app.util.folderPath
import kotlinx.coroutines.delay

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

/** A setting the search finds, by its title or by what is said about it; [page] null: the proxy's sheet. */
internal data class FoundSetting(@param:StringRes val title: Int, @param:StringRes val body: Int?, val page: SettingsPage?)

/** Every setting there is to find. One that only shows while another is on isn't listed: that other one is. */
internal val SearchableSettings: List<FoundSetting> = buildList {
    fun page(page: SettingsPage, vararg settings: Pair<Int, Int?>) = settings.forEach { (title, body) -> add(FoundSetting(title, body, page)) }
    page(
        SettingsPage.SAVING,
        R.string.settings_default_folder to null,
        R.string.settings_organize to R.string.settings_organize_body,
        R.string.settings_open_when_done to R.string.settings_open_when_done_body,
        R.string.settings_extract_zips to R.string.settings_extract_zips_body,
        R.string.settings_auto_verify to R.string.settings_auto_verify_body,
    )
    page(
        SettingsPage.SPEED,
        R.string.settings_max_simultaneous to null,
        R.string.settings_default_connections to null,
        R.string.settings_speed_format to R.string.settings_speed_format_body,
        R.string.settings_speed_limit to R.string.settings_speed_limit_off_body,
    )
    page(
        SettingsPage.WHEN,
        R.string.settings_download_hours to R.string.settings_download_hours_off_body,
        R.string.settings_wifi_only to R.string.settings_wifi_only_body,
        R.string.settings_charging_only to R.string.settings_charging_only_body,
        R.string.settings_min_battery to R.string.settings_min_battery_body,
        R.string.settings_start_shared to R.string.settings_start_shared_body,
    )
    page(
        SettingsPage.BROWSER,
        R.string.settings_video_quality to R.string.settings_video_quality_body,
        R.string.settings_adblock to R.string.settings_adblock_body,
        R.string.settings_adblock_server to null,
        R.string.settings_search_engine to null,
    )
    if (AllFilesAccess.applies) page(SettingsPage.TORRENTS, R.string.settings_all_files to R.string.settings_all_files_off)
    page(
        SettingsPage.TORRENTS,
        R.string.settings_vpn_only to R.string.settings_vpn_only_body,
        R.string.settings_seed to R.string.settings_seed_body,
        R.string.settings_upload_limit to R.string.settings_upload_limit_body,
        R.string.settings_encryption to R.string.settings_encryption_body,
    )
    add(FoundSetting(R.string.settings_proxy, R.string.proxy_off_body, page = null))
    page(
        SettingsPage.LOOK,
        R.string.settings_wallpaper_colors to R.string.settings_wallpaper_colors_body,
        R.string.settings_theme to null,
        R.string.settings_language to null,
    )
    page(
        SettingsPage.DATA,
        R.string.stats_title to R.string.settings_stats_body,
        R.string.backup_export to R.string.backup_export_body,
        R.string.auto_backup to null,
        R.string.backup_import to R.string.backup_import_body,
    )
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

/** The first screen: the search box and the groups with what is chosen in them, so many checks need no tap. */
@Composable
internal fun SettingsHome(
    state: SettingsUiState.Ready,
    appInfo: AppInfo,
    onOpenPage: (SettingsPage, sought: Int?) -> Unit,
    onEvent: (SettingsEvent) -> Unit,
    onCopyDetails: () -> Unit,
    checkProxy: suspend (ProxySettings) -> ProxyCheck,
) {
    val query = rememberTextFieldState()
    var editingProxy by rememberSaveable { mutableStateOf(false) }
    val gutter = Modifier.padding(horizontal = Dimens.ScreenGutter)
    SettingsSearchField(query, gutter.padding(top = Spacing.s, bottom = Spacing.l))
    val asked = query.text.toString().trim()
    BackHandler(enabled = query.text.isNotEmpty()) { query.clearText() }
    if (asked.isNotEmpty()) {
        SearchResults(asked, gutter) { found -> if (found.page == null) editingProxy = true else onOpenPage(found.page, SearchableSettings.indexOf(found)) }
    } else {
        Column(gutter, verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
            GroupedColumn {
                PageItem(SettingsPage.SAVING, savingSummary(state.settings), GroupPosition.First, onOpenPage)
                PageItem(SettingsPage.SPEED, speedSummary(state.settings), GroupPosition.Middle, onOpenPage)
                PageItem(SettingsPage.WHEN, whenSummary(state.settings), GroupPosition.Last, onOpenPage)
            }
            GroupedColumn {
                PageItem(SettingsPage.BROWSER, browserSummary(state.settings), GroupPosition.First, onOpenPage)
                PageItem(SettingsPage.TORRENTS, torrentsSummary(state.settings), GroupPosition.Middle, onOpenPage)
                GroupedItem(GroupPosition.Last, onClick = { editingProxy = true }) {
                    LinkSetting(R.drawable.ic_proxy, stringResource(R.string.settings_proxy), proxySummary(state.settings.proxy))
                }
            }
            GroupedColumn {
                PageItem(SettingsPage.LOOK, lookSummary(state.settings), GroupPosition.First, onOpenPage)
                PageItem(SettingsPage.DATA, dataSummary(state.settings, state.autoBackup), GroupPosition.Last, onOpenPage)
            }
        }
        AboutSection(appInfo, onCopyDetails)
    }
    if (editingProxy) {
        ProxySheet(
            current = state.settings.proxy,
            onSave = {
                editingProxy = false
                onEvent(SettingsEvent.Proxy(it))
            },
            onDismiss = { editingProxy = false },
            test = checkProxy,
        )
    }
}

@Composable
private fun PageItem(page: SettingsPage, summary: String, position: GroupPosition, onOpenPage: (SettingsPage, sought: Int?) -> Unit) {
    GroupedItem(position, onClick = { onOpenPage(page, null) }) {
        LinkSetting(page.icon, stringResource(page.title), summary)
    }
}

@Composable
private fun SettingsSearchField(query: TextFieldState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    TextField(
        state = query,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.settings_search), maxLines = 1) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
        trailingIcon = if (query.text.isNotEmpty()) {
            { IconButton(onClick = { query.clearText() }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.settings_search_clear)) } }
        } else {
            null
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = scheme.surfaceContainerHigh,
            unfocusedContainerColor = scheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun SearchResults(asked: String, modifier: Modifier, onOpen: (FoundSetting) -> Unit) {
    // Each word on its own, so "wifi only" and "only wi-fi" both find it; hyphens and accents aside.
    val words = asked.split(' ').map(::searchable).filter { it.isNotEmpty() }
    val found = SearchableSettings.filter { setting ->
        val text = searchable(
            listOfNotNull(stringResource(setting.title), setting.body?.let { stringResource(it) }, setting.page?.let { stringResource(it.title) }).joinToString(" "),
        )
        words.isNotEmpty() && words.all { it in text }
    }
    if (found.isEmpty()) {
        Text(
            stringResource(R.string.settings_search_none, asked),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(Spacing.l),
        )
        return
    }
    GroupedColumn(modifier) {
        found.forEachIndexed { index, setting ->
            GroupedItem(groupPosition(index, found.size), onClick = { onOpen(setting) }) {
                LinkSetting(setting.page?.icon ?: R.drawable.ic_proxy, stringResource(setting.title), setting.page?.let { stringResource(it.title) })
            }
        }
    }
}

/** [text] as the search compares it: no capitals, accents, hyphens or spaces between words that belong together. */
internal fun searchable(text: String): String =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).lowercase().filter { it.isLetterOrDigit() || it == ' ' }

// region What each group's row says

@Composable
private fun summary(vararg parts: String?): String = parts.filterNotNull().joinToString(" · ")

@Composable
private fun savingSummary(s: AppSettings) = summary(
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
private fun speedSummary(s: AppSettings) = summary(
    stringResource(R.string.summary_at_once, numberText(s.maxSimultaneous)),
    pluralStringResource(R.plurals.connections_count, s.defaultConnections, s.defaultConnections),
    if (s.speedLimit > 0) "${SpeedInput.text(s.speedLimitValue)} ${speedUnitText(s.speedLimitUnit)}" else stringResource(R.string.summary_no_limit),
)

@Composable
private fun whenSummary(s: AppSettings): String {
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
private fun browserSummary(s: AppSettings) =
    summary(searchEngineName(s.searchEngine), stringResource(if (s.adBlock) R.string.summary_ads_blocked else R.string.summary_ads_not_blocked))

@Composable
private fun torrentsSummary(s: AppSettings) = summary(
    when (s.seedGoal) {
        SeedGoal.OFF -> stringResource(R.string.summary_no_sharing)
        SeedGoal.ALWAYS -> stringResource(R.string.summary_sharing_always)
        SeedGoal.RATIO_1, SeedGoal.RATIO_2 -> stringResource(R.string.summary_sharing_until, seedGoalText(s.seedGoal))
    },
    if (s.torrentVpnOnly) stringResource(R.string.settings_vpn_only) else null,
)

@Composable
private fun lookSummary(s: AppSettings) = summary(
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
private fun dataSummary(s: AppSettings, backup: AutoBackupState) = summary(
    stringResource(
        when {
            !backup.on -> R.string.summary_no_backup
            backup.failing -> R.string.summary_backup_failing
            else -> R.string.summary_backup_on
        },
    ),
    if (s.statsEnabled) stringResource(R.string.stats_title) else null,
)

// endregion

/** The title of the setting the search found, on the page it opened; null otherwise. */
internal val LocalSoughtSetting = compositionLocalOf<String?> { null }

/** Scrolls the row of the setting that was searched for into view, and lights it up for a moment. */
internal fun Modifier.litWhenSought(title: String): Modifier = composed {
    if (LocalSoughtSetting.current != title) return@composed this
    val inView = remember { BringIntoViewRequester() }
    val light = remember { Animatable(0f) }
    // Once: not again when coming back to the page or turning the phone.
    var shown by rememberSaveable { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme.primary
    LaunchedEffect(Unit) {
        if (shown) return@LaunchedEffect
        inView.bringIntoView()
        light.animateTo(SOUGHT_ALPHA, tween(SOUGHT_FADE_MS))
        delay(SOUGHT_STAY_MS)
        light.animateTo(0f, tween(SOUGHT_FADE_MS))
        shown = true
    }
    bringIntoViewRequester(inView).drawBehind { drawRect(color, alpha = light.value) }
}

private const val SOUGHT_ALPHA = 0.16f
private const val SOUGHT_FADE_MS = 300
private const val SOUGHT_STAY_MS = 1_200L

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
