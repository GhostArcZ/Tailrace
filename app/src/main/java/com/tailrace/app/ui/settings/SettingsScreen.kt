package com.tailrace.app.ui.settings

import androidx.compose.ui.unit.dp
import com.tailrace.app.ui.components.AppSnackbar
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.components.copyText
import com.tailrace.app.ui.components.folderText

import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import com.tailrace.app.domain.model.Organize
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.ui.components.speedUnitText
import com.tailrace.app.ui.components.AppLoadingIndicator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.flow.drop
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.domain.model.SpeedUnit
import com.tailrace.app.domain.model.TimeWindow
import com.tailrace.app.data.backup.AutoBackupState
import com.tailrace.app.data.settings.LastHours
import com.tailrace.app.domain.model.ThemeMode
import com.tailrace.app.ui.components.rememberFolderPicker
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.supportsDynamicColor
import kotlinx.coroutines.launch

@Composable
fun SettingsRoute(
    onBack: () -> Unit,
    onOpenStats: () -> Unit = {},
    /** The group shown; null: the first screen, with all of them. */
    page: SettingsPage? = null,
    /** The title of a setting found by searching: scrolled to and lit up. */
    sought: String? = null,
    onOpenPage: (SettingsPage, sought: Int?) -> Unit = { _, _ -> },
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbarHostState.showSnackbar(it) } }
    var exportAsked by rememberSaveable { mutableStateOf(false) }
    // Kept if the app is stopped while the file is picked, unlike the password itself.
    var exportLocked by rememberSaveable { mutableStateOf(false) }
    val exportTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) viewModel.export(uri, exportLocked) else viewModel.setExportPassword(null) }
    val importFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::import) }
    val backupName = "tailrace-backup-${java.time.LocalDate.now()}.json"
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pickFolder = rememberFolderPicker { folder -> viewModel.onEvent(SettingsEvent.DefaultFolder(folder)) }
    val pickBackupFolder = rememberFolderPicker { viewModel.backUpTo(it) }
    val lockedImport by viewModel.lockedImport.collectAsStateWithLifecycle()
    val appInfo = remember { AppInfo.current() }
    SettingsScreen(
        state = state,
        appInfo = appInfo,
        onEvent = viewModel::onEvent,
        onBack = onBack,
        onPickFolder = pickFolder,
        snackbarHostState = snackbarHostState,
        backups = BackupActions(
            onExport = { exportAsked = true },
            onImport = { runCatching { importFrom.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) } },
            onPickFolder = pickBackupFolder,
            onTurnOff = { viewModel.stopBackups() },
            onPassword = { viewModel.setBackupPassword(it) },
        ),
        onOpenStats = onOpenStats,
        checkServer = viewModel::serverWorks,
        checkProxy = viewModel::checkProxy,
        page = page,
        sought = sought,
        onOpenPage = onOpenPage,
    )
    if (exportAsked) {
        BackupPasswordSheet(
            body = stringResource(R.string.backup_password_body),
            onChoose = { password ->
                exportAsked = false
                exportLocked = password != null
                viewModel.setExportPassword(password)
                runCatching { exportTo.launch(backupName) }
            },
            onDismiss = { exportAsked = false },
        )
    }
    lockedImport?.let { UnlockBackupDialog(it.wrong, it.checking, viewModel::unlock, viewModel::cancelImport) }
}

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    appInfo: AppInfo,
    onEvent: (SettingsEvent) -> Unit,
    onBack: () -> Unit,
    onPickFolder: () -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    backups: BackupActions = BackupActions(),
    onOpenStats: () -> Unit = {},
    checkServer: suspend (String) -> Boolean = { true },
    checkProxy: suspend (com.tailrace.app.domain.model.ProxySettings) -> com.tailrace.app.domain.model.ProxyCheck = { com.tailrace.app.domain.model.ProxyCheck.Works(0) },
    page: SettingsPage? = null,
    sought: String? = null,
    onOpenPage: (SettingsPage, sought: Int?) -> Unit = { _, _ -> },
) {
    val clipboard = LocalClipboard.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val copyDetails: () -> Unit = {
        scope.launch { clipboard.copyText(appInfo.details(), snackbarHostState, resources.getString(R.string.settings_about_copied)) }
    }
    // The large title shrinks into the bar as the list scrolls up, and comes back at the top.
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) { AppSnackbar(it) } },
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    // The bar keeps no distance of its own to the first card under a title of two lines.
                    var lines by remember { mutableIntStateOf(1) }
                    Text(
                        stringResource(page?.title ?: R.string.settings_title),
                        onTextLayout = { lines = it.lineCount },
                        modifier = Modifier.padding(bottom = if (lines > 1) Spacing.l else 0.dp).semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back))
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
            contentAlignment = Alignment.TopCenter,
        ) {
            when (state) {
                SettingsUiState.Loading -> {
                    val loading = stringResource(R.string.loading)
                    AppLoadingIndicator(Modifier.padding(Spacing.xxl * 2).semantics { contentDescription = loading })
                }
                is SettingsUiState.Ready -> CompositionLocalProvider(LocalSoughtSetting provides sought) {
                    SettingsColumn {
                        if (page == null) {
                            SettingsHome(state, appInfo, onOpenPage, onEvent, copyDetails, checkProxy)
                        } else {
                            SettingsPageContent(page, state, onEvent, onPickFolder, backups, onOpenStats, checkServer)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The speed limit: a switch that says in words what is in force; while it is on, the number and
 * its unit show below. Turning it off folds them away but keeps the number for next time.
 */
@Composable
internal fun SpeedLimitSetting(settings: AppSettings, lastHours: TimeWindow, onEvent: (SettingsEvent) -> Unit) {
    val on = settings.speedLimitOn
    val unit = settings.speedLimitUnit
    // What is typed is kept here, so "2." isn't reformatted under the cursor.
    // A new format brings the number in its own unit with it (8 Mbps is 1 MB/s): the field starts over from it.
    val text = key(settings.speedFormat) { rememberTextFieldState(SpeedInput.text(settings.speedLimitValue)) }
    val sent = remember(text) { SentValues() }
    val currentOnEvent by rememberUpdatedState(onEvent)
    LaunchedEffect(text) {
        // Every accepted keystroke is the limit at once; the first value is the saved one.
        snapshotFlow { text.text.toString() }.drop(1).collect {
            val value = SpeedInput.value(it)
            sent.add(value)
            currentOnEvent(SettingsEvent.SpeedLimitValue(value))
        }
    }
    // Sync external changes (e.g. importing a backup) into the text field, but not the field's own
    // values coming back once saved: more may have been typed since.
    LaunchedEffect(settings.speedLimitValue, text) {
        if (!sent.comesBack(settings.speedLimitValue) && SpeedInput.value(text.text.toString()) != settings.speedLimitValue) {
            text.edit { replace(0, length, SpeedInput.text(settings.speedLimitValue)) }
        }
    }
    val unitLabel: @Composable (SpeedUnit) -> String = { speedUnitText(it) }
    val body = when {
        !on -> stringResource(R.string.settings_speed_limit_off_body)
        settings.speedLimit == 0L -> stringResource(R.string.settings_speed_limit_unset_body)
        else -> stringResource(R.string.settings_speed_limit_on_body, "${SpeedInput.text(settings.speedLimitValue)} ${unitLabel(unit)}")
    }
    Column {
        SwitchSetting(
            icon = R.drawable.ic_tune,
            title = stringResource(R.string.settings_speed_limit),
            body = body,
            checked = on,
            onCheckedChange = {
                // On with nothing typed would limit nothing.
                if (it && settings.speedLimitValue <= 0) onEvent(SettingsEvent.SpeedLimitValue(unit.firstLimit))
                onEvent(SettingsEvent.SpeedLimitOn(it))
            },
        )
        AnimatedVisibility(visible = on) {
            Column {
                Column(
                    modifier = Modifier.padding(horizontal = Spacing.l),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    LabeledField(
                        state = text,
                        inputTransformation = SpeedInput.Transformation,
                        label = stringResource(R.string.settings_speed_limit_field),
                        placeholder = "0",
                        keyboardType = KeyboardType.Decimal,
                        supportingText = stringResource(R.string.settings_speed_limit_hint),
                    )
                    ConnectedChoiceGroup(
                        options = SpeedUnit.entries.filter { it.format == settings.speedFormat },
                        selected = unit,
                        onSelect = { onEvent(SettingsEvent.SpeedLimitUnit(it)) },
                        label = unitLabel,
                    )
                }
                SpeedLimitHoursSetting(settings.speedLimitHours, lastHours) { onEvent(SettingsEvent.SpeedLimitHours(it)) }
            }
        }
    }
}

@Composable
internal fun SettingRow(icon: Int, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l, vertical = Spacing.l),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
internal fun ChoiceSetting(icon: Int, title: String, body: String? = null, control: @Composable () -> Unit) {
    Column(modifier = Modifier.padding(bottom = Spacing.l)) {
        SettingRow(icon = icon, modifier = Modifier.litWhenSought(title)) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (body != null) Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box(Modifier.padding(horizontal = Spacing.l)) { control() }
    }
}

/** A row that opens something: what it is and what is chosen now. [action] takes the arrow's place. */
@Composable
internal fun LinkSetting(icon: Int, title: String, body: String? = null, error: String? = null, action: (@Composable () -> Unit)? = null) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    SettingRow(icon = icon, modifier = Modifier.litWhenSought(title)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (body != null) Text(body, style = MaterialTheme.typography.bodySmall, color = muted)
            if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (action != null) action() else Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = muted)
    }
}

@Composable
internal fun SwitchSetting(
    icon: Int,
    title: String,
    body: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    SettingRow(
        icon = icon,
        modifier = Modifier.litWhenSought(title).toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        CheckSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun searchEngineName(engine: SearchEngine): String = stringResource(
    when (engine) {
        SearchEngine.DUCKDUCKGO -> R.string.search_engine_duckduckgo
        SearchEngine.GOOGLE -> R.string.search_engine_google
        SearchEngine.BRAVE -> R.string.search_engine_brave
        SearchEngine.STARTPAGE -> R.string.search_engine_startpage
        SearchEngine.QWANT -> R.string.search_engine_qwant
    },
)

@Composable
internal fun videoQualityName(quality: VideoQuality): String = when (quality) {
    VideoQuality.PLAYING -> stringResource(R.string.video_quality_playing)
    VideoQuality.BEST -> stringResource(R.string.video_quality_best)
    else -> stringResource(R.string.video_quality_up_to, StreamCodecs.heightLabel(quality.maxHeight!!, null))
}

/** One of a few [options], picked with a tap. */
@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    current: T,
    name: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    body: String? = null,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (body != null) Text(body, modifier = Modifier.padding(bottom = Spacing.s))
                options.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = option == current, role = Role.RadioButton) { onSelect(option) }
                            .padding(vertical = Spacing.m),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                    ) {
                        androidx.compose.material3.RadioButton(selected = option == current, onClick = null)
                        Text(name(option), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@ScreenPreviews
@Composable
private fun SettingsPreview() {
    PreviewTheme {
        SettingsScreen(state = SettingsUiState.Ready(AppSettings()), appInfo = PreviewAppInfo, onEvent = {}, onBack = {}, onPickFolder = {})
    }
}

@ScreenPreviews
@Composable
private fun SettingsPagePreview() {
    PreviewTheme {
        SettingsScreen(
            state = SettingsUiState.Ready(AppSettings()), appInfo = PreviewAppInfo, onEvent = {}, onBack = {}, onPickFolder = {},
            page = SettingsPage.SAVING,
        )
    }
}
