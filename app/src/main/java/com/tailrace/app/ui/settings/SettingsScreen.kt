package com.tailrace.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.AppSnackbar
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.copyText
import com.tailrace.app.ui.components.rememberFolderPicker
import com.tailrace.app.ui.components.showNow
import com.tailrace.app.ui.theme.Spacing
import kotlinx.coroutines.flow.collectLatest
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
    val resources by rememberUpdatedState(LocalResources.current)
    LaunchedEffect(viewModel) {
        viewModel.messages.collectLatest { message ->
            snackbarHostState.showNow(
                when (message) {
                    SettingsMessage.Exported -> resources.getString(R.string.backup_exported)
                    SettingsMessage.ExportFailed -> resources.getString(R.string.backup_export_failed)
                    is SettingsMessage.Imported -> resources.getQuantityString(R.plurals.backup_imported, message.downloads, message.downloads, message.bookmarks)
                    SettingsMessage.ImportFailed -> resources.getString(R.string.backup_import_failed)
                },
            )
        }
    }
    var exportAsked by rememberSaveable { mutableStateOf(false) }
    // Kept if the app is stopped while the file is picked, unlike the password itself.
    var exportLocked by rememberSaveable { mutableStateOf(false) }
    val exportTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) viewModel.export(uri, exportLocked) else viewModel.setExportPassword(null) }
    val importFrom = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::import) }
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
                runCatching { exportTo.launch("tailrace-backup-${java.time.LocalDate.now()}.json") }
                    // No app to pick a place with: the password isn't kept for nothing.
                    .onFailure { viewModel.setExportPassword(null) }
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
