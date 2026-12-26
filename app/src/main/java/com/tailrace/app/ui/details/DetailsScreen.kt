package com.tailrace.app.ui.details

import com.tailrace.app.ui.newdownload.OptionRow
import com.tailrace.app.ui.components.AppSnackbar
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.components.amountText
import com.tailrace.app.ui.components.FileTile
import com.tailrace.app.ui.components.SpeedPanel
import com.tailrace.app.ui.components.thumbnail
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.clickable
import com.tailrace.app.ui.components.DownloadWavyBar
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.copyText

import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.CancelDownloadDialog
import com.tailrace.app.ui.components.DeleteDownloadDialog
import com.tailrace.app.ui.components.shortStatus
import androidx.compose.ui.text.style.LineBreak
import com.tailrace.app.ui.components.FittingButtonRow
import androidx.compose.foundation.layout.heightIn
import com.tailrace.app.ui.components.rememberHaptics
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.ui.changelink.ChangeLinkSheet
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.InfoBanner
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.SegmentedConnectionBar
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.components.durationText
import com.tailrace.app.ui.components.errorText
import com.tailrace.app.ui.components.rememberConsentLauncher
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.util.ClipboardLinks
import com.tailrace.app.util.Formatters
import kotlinx.coroutines.launch

@Composable
fun DetailsRoute(
    id: Long,
    onBack: () -> Unit,
    /** False in the detail pane beside the list, where there is nothing to go back to. */
    showBack: Boolean = true,
    /** Beside the list: when the download is removed, clear the pane instead of saying it's gone. */
    closeWhenMissing: Boolean = false,
    /** Deleted, but the file stayed on the device (shown by the screen underneath). */
    onFileLeftOnDevice: (String) -> Unit = {},
    viewModel: DetailsViewModel = hiltViewModel<DetailsViewModel, DetailsViewModel.Factory>(
        // One ViewModel per download: a pane that switches items must not reuse another's state.
        key = "details-$id",
        creationCallback = { it.create(id) },
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) { onDispose { viewModel.onScreenLeft() } }
    if (closeWhenMissing) {
        LaunchedEffect(state) { if (state == DetailsUiState.NotFound) onBack() }
    }
    val askConsent = rememberConsentLauncher { viewModel.onEvent(DetailsEvent.DeleteAfterConsent) }
    var message by remember { mutableStateOf<DetailsMessage?>(null) }
    var fileToOpen by remember { mutableStateOf<DetailsEffect.OpenFile?>(null) }
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                DetailsEffect.Closed -> onBack()
                is DetailsEffect.ClosedFileLeft -> {
                    onFileLeftOnDevice(effect.fileName)
                    onBack()
                }
                is DetailsEffect.RequestConsent -> askConsent(effect.request)
                is DetailsEffect.Message -> message = DetailsMessage(effect.text)
                is DetailsEffect.OpenFile -> fileToOpen = effect
            }
        }
    }
    DetailsScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
        showBack = showBack,
        message = message,
        onMessageShown = { message = null },
        fileToOpen = fileToOpen,
        onFileOpened = { fileToOpen = null },
    )
    val ready = state as? DetailsUiState.Ready
    val webLink = ready?.webLink
    if (ready != null && webLink != null) {
        val context = androidx.compose.ui.platform.LocalContext.current
        AddWebLinkSheet(
            state = webLink,
            files = ready.download.torrent?.files.orEmpty(),
            onLinkChange = { viewModel.onEvent(DetailsEvent.WebLinkChanged(it)) },
            onFile = { viewModel.onEvent(DetailsEvent.WebLinkFile(it)) },
            onPaste = { com.tailrace.app.util.ClipboardLinks.readText(context)?.let { viewModel.onEvent(DetailsEvent.WebLinkChanged(it.trim())) } },
            onAdd = { viewModel.onEvent(DetailsEvent.AddWebLink) },
            onDismiss = { viewModel.onEvent(DetailsEvent.DismissWebLink) },
        )
    }
    val sheet = ready?.changeLink
    if (ready != null && sheet != null) {
        ChangeLinkSheet(
            download = ready.download,
            state = sheet,
            onNewLinkChange = { viewModel.onEvent(DetailsEvent.NewLinkChanged(it)) },
            onDismiss = { viewModel.onEvent(DetailsEvent.DismissChangeLink) },
            onApply = { viewModel.onEvent(DetailsEvent.ApplyChangeLink(it)) },
        )
    }
}

/** Unique wrapper per snackbar message so repeated identical string IDs still trigger LaunchedEffect. */
class DetailsMessage(val text: Int)

@Composable
fun DetailsScreen(
    state: DetailsUiState,
    onEvent: (DetailsEvent) -> Unit,
    onBack: () -> Unit,
    showBack: Boolean = true,
    /** A message from the ViewModel to show once (a string resource). */
    message: DetailsMessage? = null,
    onMessageShown: () -> Unit = {},
    /** A file the ViewModel found to open, once. */
    fileToOpen: DetailsEffect.OpenFile? = null,
    onFileOpened: () -> Unit = {},
    /** The torrent tab shown first (design captures). */
    initialTorrentTab: TorrentTab = TorrentTab.STATUS,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val download = (state as? DetailsUiState.Ready)?.download
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var editingLimit by rememberSaveable { mutableStateOf(false) }
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    val files = rememberFileActions(snackbarHostState)
    LaunchedEffect(message) {
        val shown = message ?: return@LaunchedEffect
        // Cleared once shown: clearing it first would end this effect, and the snackbar with it.
        snackbarHostState.showSnackbar(resources.getString(shown.text))
        onMessageShown()
    }
    LaunchedEffect(fileToOpen) {
        val open = fileToOpen ?: return@LaunchedEffect
        files.open(open.location, open.name, null, download?.url)
        onFileOpened()
    }
    var editingUploadLimit by rememberSaveable { mutableStateOf(false) }
    val pickMoveFolder = com.tailrace.app.ui.components.rememberFolderPicker { onEvent(DetailsEvent.MoveTo(it)) }
    val saveTorrent = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/x-bittorrent"),
    ) { uri -> uri?.let { onEvent(DetailsEvent.SaveTorrentFile(it.toString())) } }

    fun copy(text: String, message: Int) {
        scope.launch { clipboard.copyText(text, snackbarHostState, resources.getString(message)) }
    }

    /**
     * A torrent's file, opened as it is, finished or not: the app that opens it copes with parts
     * not fetched yet. Whole and in its place, at once; else where libtorrent writes it.
     */
    fun openTorrentFile(file: TorrentFile, url: String) {
        val location = file.location
        if (location != null && file.isDone) files.open(location, file.name, null, url) else onEvent(DetailsEvent.OpenTorrentFile(file.index, file.name))
    }

    // Cancel and Delete throw away data: both ask first.
    val guardedEvent: (DetailsEvent) -> Unit = { event ->
        when (event) {
            DetailsEvent.Cancel -> confirmCancel = true
            DetailsEvent.Delete -> confirmDelete = true
            else -> onEvent(event)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) { AppSnackbar(it) } },
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    if (showBack) {
                        IconButton(onClick = onBack) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back))
                        }
                    }
                },
                actions = {
                    if (download != null) {
                        if (!download.isPageMade) IconButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, download.url)
                            runCatching { context.startActivity(Intent.createChooser(send, null)) }
                        }) {
                            Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share_link))
                        }
                        OverflowMenu(
                            download = download,
                            onCopyLink = { copy(download.url, R.string.link_copied) },
                            onOpenFolder = { files.openFolder(download.folder) },
                            onSpeedLimit = { editingLimit = true },
                            onStartNext = { onEvent(DetailsEvent.StartNext) },
                            onRecheck = { onEvent(DetailsEvent.Recheck) },
                            onDelete = { confirmDelete = true },
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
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
                DetailsUiState.Loading -> {
                    val loading = stringResource(R.string.loading)
                    AppLoadingIndicator(modifier = Modifier.padding(Spacing.xxl * 2).semantics { contentDescription = loading })
                }
                DetailsUiState.NotFound -> EmptyState(
                    icon = R.drawable.ic_error,
                    title = stringResource(R.string.empty_filtered_title),
                    body = stringResource(R.string.details_not_found),
                ) { TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) } }
                is DetailsUiState.Ready -> if (state.download.isTorrent) {
                    val currentDownload by androidx.compose.runtime.rememberUpdatedState(state.download)
                    val tabActions = remember(files, saveTorrent, context) {
                        TorrentTabActions(
                            onOpenFile = {
                                val d = currentDownload
                                files.open(d.fileLocation, d.fileName, d.mimeType, d.url)
                            },
                            onOpenTorrentFile = { file -> openTorrentFile(file, currentDownload.url) },
                            onCopy = { text, said -> copy(text, said) },
                            onDownloadLimit = { editingLimit = true },
                            onUploadLimit = { editingUploadLimit = true },
                            onMove = pickMoveFolder,
                            // A device may have no app to pick a place with.
                            onSaveTorrent = { runCatching { saveTorrent.launch("${currentDownload.fileName}.torrent") } },
                            onShareMagnet = { magnet ->
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, magnet)
                                runCatching { context.startActivity(Intent.createChooser(send, null)) }
                            },
                        )
                    }
                    TorrentTabsContent(
                        download = state.download,
                        live = state.torrentLive,
                        onEvent = guardedEvent,
                        initialTab = initialTorrentTab,
                        actions = tabActions,
                    )
                } else DetailsContent(
                    download = state.download,
                    onEvent = guardedEvent,
                    onCopyLink = { copy(it, R.string.link_copied) },
                    onOpenFile = { files.open(state.download.fileLocation, state.download.fileName, state.download.mimeType, state.download.url) },
                    onShareFile = { files.share(state.download.fileLocation, state.download.fileName, state.download.mimeType) },
                    onOpenFolder = { files.openFolder(state.download.folder) },
                    onCopyHash = { copy(it, R.string.hash_copied) },
                    onPasteHash = {
                        ClipboardLinks.readText(context)?.let { onEvent(DetailsEvent.HashChanged(it, pasted = true)) }
                    },
                )
            }
        }
    }

    if (confirmCancel && download != null) {
        CancelDownloadDialog(
            download = download,
            onConfirm = {
                confirmCancel = false
                onEvent(DetailsEvent.Cancel)
            },
            onDismiss = { confirmCancel = false },
        )
    }

    if (editingUploadLimit && download != null) {
        SpeedLimitDialog(
            currentBytesPerSecond = state.torrentLive?.uploadLimit ?: 0,
            isUpload = true,
            onSave = {
                editingUploadLimit = false
                onEvent(DetailsEvent.UploadLimit(it))
            },
            onDismiss = { editingUploadLimit = false },
        )
    }

    if (editingLimit && download != null) {
        SpeedLimitDialog(
            currentBytesPerSecond = download.speedLimit,
            onSave = {
                editingLimit = false
                onEvent(DetailsEvent.SpeedLimit(it))
            },
            onDismiss = { editingLimit = false },
        )
    }
    if (confirmDelete && download != null) {
        // A saved file gets the tick box to keep it; a quarantined or unfinished one has nothing saved to keep.
        DeleteDownloadDialog(
            fileName = download.fileName,
            savedFile = download.fileLocation != null,
            quarantined = download.status == DownloadStatus.QUARANTINED,
            onConfirm = { deleteFile ->
                confirmDelete = false
                onEvent(DetailsEvent.ConfirmDelete(deleteFile = deleteFile))
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun OverflowMenu(
    download: Download,
    onCopyLink: () -> Unit,
    onOpenFolder: () -> Unit,
    onSpeedLimit: () -> Unit,
    onStartNext: () -> Unit,
    onRecheck: () -> Unit = {},
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (!download.isPageMade) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.copy_link)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null) },
                    onClick = {
                        open = false
                        onCopyLink()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.open_folder)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_folder_open), contentDescription = null) },
                enabled = download.fileLocation != null,
                onClick = {
                    open = false
                    onOpenFolder()
                },
            )
            // Waiting its turn: it can go first.
            if (download.status == DownloadStatus.QUEUED || download.status.isWaitingForCondition) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.queue_start_next)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_skip_next), contentDescription = null) },
                    onClick = {
                        open = false
                        onStartNext()
                    },
                )
            }
            // Only while there is something left to download.
            if (download.status != DownloadStatus.COMPLETED) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.speed_limit_this)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_speed), contentDescription = null) },
                    onClick = {
                        open = false
                        onSpeedLimit()
                    },
                )
            }
            // A torrent's files checked against its hashes again (what is damaged is fetched again).
            if (download.torrent?.hasMetadata == true && download.torrent.checking == null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.torrent_recheck)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_verified_user), contentDescription = null) },
                    onClick = {
                        open = false
                        onRecheck()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_delete)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
                onClick = {
                    open = false
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun DetailsContent(
    download: Download,
    onEvent: (DetailsEvent) -> Unit,
    onCopyLink: (String) -> Unit,
    onOpenFile: () -> Unit,
    onShareFile: () -> Unit,
    onOpenFolder: () -> Unit,
    onCopyHash: (String) -> Unit,
    onPasteHash: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = Dimens.MaxContentWidth)
            // The app draws edge to edge, so the window doesn't shrink for the keyboard: shrink
            // the scroll viewport instead, so a focused field can be scrolled above it.
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Dimens.ScreenGutter)
            .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        DetailsHero(download, modifier = Modifier.padding(horizontal = Spacing.xs))
        AnimatedContent(
            targetState = download.status == DownloadStatus.COMPLETED,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "progress",
        ) { finished ->
            if (finished) FinishedCard(download, onOpenFile, onShareFile, onDelete = { onEvent(DetailsEvent.Delete) }) else ProgressCard(download)
        }
        Actions(download, onEvent)
        DetailRows(download, onEvent, onCopyLink, onOpenFolder, onCopyHash, onPasteHash)
    }
}

/** What there is to know and change besides the progress: a row each, opened with a tap. */
@Composable
private fun DetailRows(
    download: Download,
    onEvent: (DetailsEvent) -> Unit,
    onCopyLink: (String) -> Unit,
    onOpenFolder: () -> Unit,
    onCopyHash: (String) -> Unit,
    onPasteHash: () -> Unit,
) {
    val finished = download.status == DownloadStatus.COMPLETED
    GroupedColumn {
        DetailRow(
            position = GroupPosition.First,
            icon = if (download.isPageMade) R.drawable.ic_public else R.drawable.ic_link,
            title = stringResource(R.string.details_link),
            summary = when {
                download.isPageMade -> stringResource(R.string.details_page_made)
                finished -> download.host
                else -> "${download.host} · ${stringResource(if (download.resumable) R.string.details_can_resume else R.string.details_cannot_resume)}"
            },
        ) { SourceLink(download, onChangeLink = { onEvent(DetailsEvent.OpenChangeLink) }, onCopyLink = onCopyLink) }
        GroupedItem(GroupPosition.Middle, onClick = onOpenFolder.takeIf { download.fileLocation != null }) {
            OptionRow(R.drawable.ic_folder) {
                RowText(stringResource(R.string.saved_to), folderText(download.savedTo), Modifier.weight(1f))
                if (download.fileLocation != null) {
                    Icon(painterResource(R.drawable.ic_open_in_new), stringResource(R.string.open_folder), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        // A stream is put together from many pieces: there is no published checksum to compare it with.
        if (!download.isStream) {
            val hash = download.hashCheck ?: HashCheck()
            val mismatch = hash.state == VerifyState.MISMATCH
            DetailRow(
                position = GroupPosition.Middle,
                icon = R.drawable.ic_verified_user,
                title = stringResource(R.string.details_check),
                summary = when {
                    mismatch -> stringResource(R.string.mismatch_title)
                    hash.state == VerifyState.VERIFIED -> stringResource(R.string.verified)
                    hash.state == VerifyState.VERIFYING -> stringResource(R.string.status_short_verifying)
                    !hash.expected.isNullOrBlank() -> stringResource(R.string.details_check_added, hash.algorithm.label)
                    hash.computed != null -> stringResource(R.string.details_check_done, hash.algorithm.label)
                    else -> stringResource(R.string.details_check_none)
                },
                problem = mismatch,
                // What went wrong, and what to do about it, is never behind a tap.
                startsOpen = mismatch,
            ) { VerifyFile(download, onEvent, onCopyHash, onPasteHash) }
        }
        val started = stringResource(R.string.details_started, dateTimeText(download.startedAt ?: download.createdAt))
        if (finished) {
            GroupedItem(GroupPosition.Last) {
                OptionRow(R.drawable.ic_schedule) {
                    RowText(stringResource(R.string.started), dateTimeText(download.startedAt ?: download.createdAt), Modifier.weight(1f))
                }
            }
        } else {
            DetailRow(
                position = GroupPosition.Last,
                icon = R.drawable.ic_lan,
                title = stringResource(R.string.connections),
                summary = listOfNotNull(
                    stringResource(R.string.summary_at_once, numberText(download.connections)),
                    started,
                    if (download.speedLimit > 0) stringResource(R.string.settings_speed_limit) + " " + speedText(download.speedLimit) else null,
                ).joinToString(" · "),
                // Before it starts there are no connections to look at.
                expandable = download.segments.isNotEmpty(),
            ) { SegmentedConnectionBar(download.segments) }
        }
    }
}

/** A row with a title and what is so now, that opens downwards for the rest. */
@Composable
private fun DetailRow(
    position: GroupPosition,
    icon: Int,
    title: String,
    summary: String,
    problem: Boolean = false,
    startsOpen: Boolean = false,
    expandable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Starts over when it becomes a problem while the screen is open, so it opens then too.
    var opened by rememberSaveable(startsOpen) { mutableStateOf(startsOpen) }
    val open = opened && expandable
    GroupedItem(position) {
        Column {
            val stateText = stringResource(if (open) R.string.more_options_shown else R.string.more_options_hidden)
            OptionRow(
                icon,
                modifier = if (expandable) {
                    Modifier.clickable(role = Role.Button) { opened = !opened }.semantics { stateDescription = stateText }
                } else {
                    Modifier
                },
            ) {
                RowText(title, summary, Modifier.weight(1f), if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (expandable) {
                    Icon(
                        painterResource(if (open) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            AnimatedVisibility(visible = open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun RowText(title: String, summary: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(summary, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

/** The file's name, kind and size in one row: the progress below is the main thing. */
@Composable
internal fun DetailsHero(download: Download, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
        FileTile(download.category, download.thumbnail(), size = Dimens.CategoryTileLarge, iconSize = Dimens.IconLarge)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
            SelectionContainer {
                Text(
                    download.fileName,
                    style = MaterialTheme.typography.titleMediumEmphasized.copy(lineBreak = LineBreak.Heading),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            val torrent = download.torrent
            val size = download.totalBytes?.let { bytesText(it) }
            val parts = if (torrent != null) {
                val files = torrent.files.size.takeIf { torrent.hasMetadata && it > 0 }
                listOfNotNull(stringResource(R.string.torrent_kind), size, files?.let { pluralStringResource(R.plurals.torrent_file_count, it, it) })
            } else {
                listOfNotNull(size, download.host)
            }
            Text(
                // Each kept together (first-strong isolates), so a right-to-left line doesn't mix a number with the site after it.
                parts.joinToString(" · ") { "\u2068$it\u2069" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProgressCard(download: Download) {
    // While the finished file is checked, the card shows the check's progress.
    val verifying = download.status == DownloadStatus.VERIFYING
    val processing = download.status == DownloadStatus.PROCESSING
    val progress = if (verifying) download.hashProgress ?: 0f else if (processing) null else download.progress
    val percent = progress?.let { Formatters.percent(it) }
    val percentLabel = percent?.let { pluralStringResource(R.plurals.percent_downloaded, it, it) }
    val transferring = download.status == DownloadStatus.DOWNLOADING
    TailraceCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Text(
                percent?.let { stringResource(R.string.percent, it) } ?: bytesText(download.downloadedBytes),
                style = MaterialTheme.typography.displayLargeEmphasized,
                color = MaterialTheme.colorScheme.primary,
            )
            // The time left while bytes are moving; otherwise what the download is doing instead.
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text(
                    download.etaSeconds?.takeIf { transferring }?.let { stringResource(R.string.details_time_left, durationText(it)) } ?: shortStatus(download),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    textAlign = TextAlign.End,
                )
                if (download.totalBytes != null) {
                    Text(
                        amountText(download),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        DownloadWavyBar(
            progress = progress,
            moving = download.status == DownloadStatus.DOWNLOADING,
            modifier = Modifier.semantics { percentLabel?.let { contentDescription = it } },
        )
        if (download.status.isProblem) {
            InfoBanner(
                icon = R.drawable.ic_error,
                text = errorText(download.error),
                colors = MaterialTheme.extendedColors.fail,
                detail = download.errorDetail,
            )
        }
        if (transferring) SpeedPanel(download.bytesPerSecond, download.recentSpeeds)
    }
}

@Composable
private fun FinishedCard(download: Download, onOpen: () -> Unit, onShareFile: () -> Unit, onDelete: () -> Unit) {
    TailraceCard {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(
                bytesText(download.totalBytes ?: download.downloadedBytes),
                style = MaterialTheme.typography.displaySmallEmphasized,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.alignByBaseline(),
            )
            Box(Modifier.weight(1f))
            download.completedAt?.let {
                Text(
                    dateTimeText(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        StatusPill(stringResource(R.string.finished))
        FittingButtonRow(weights = listOf(2f, 1f), spacing = Spacing.s) {
            Button(
                onClick = onOpen,
                modifier = Modifier.heightIn(min = Dimens.MainButton),
            ) {
                Icon(painterResource(R.drawable.ic_open_in_new), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    stringResource(R.string.action_open),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(start = Spacing.s),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            // The share button here only repeated the one in the toolbar; this is where Delete belongs.
            Button(
                onClick = onDelete,
                modifier = Modifier.heightIn(min = Dimens.MainButton),
                shape = ShapeTokens.CancelButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                contentPadding = PaddingValues(horizontal = Spacing.m),
            ) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    stringResource(R.string.action_delete),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(start = Spacing.s),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        if (download.fileLocation != null) {
            FilledTonalButton(
                onClick = onShareFile,
                modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.TonalButton),
            ) {
                Icon(painterResource(R.drawable.ic_share), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    stringResource(R.string.action_share_file),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    modifier = Modifier.padding(start = Spacing.s),
                )
            }
        }
    }
}

@Composable
private fun Actions(download: Download, onEvent: (DetailsEvent) -> Unit) {
    // Pause and Cancel make no sense once the transfer is over.
    if (!download.status.canCancel) return
    val haptics = rememberHaptics()
    FittingButtonRow(weights = listOf(2f, 1f), spacing = Spacing.s) {
        val primary = when (download.status) {
            DownloadStatus.PAUSED -> Triple(R.string.resume, R.drawable.ic_play_arrow, DetailsEvent.Resume)
            DownloadStatus.SCHEDULED -> Triple(R.string.start_now, R.drawable.ic_play_arrow, DetailsEvent.Resume)
            DownloadStatus.FAILED -> Triple(R.string.action_retry, R.drawable.ic_refresh, DetailsEvent.Retry)
            else -> Triple(R.string.pause, R.drawable.ic_pause, DetailsEvent.Pause)
        }
        Button(
            onClick = {
                when (primary.third) {
                    DetailsEvent.Pause -> haptics.paused()
                    DetailsEvent.Resume -> haptics.resumed()
                    else -> Unit
                }
                onEvent(primary.third)
            },
            modifier = Modifier.heightIn(min = Dimens.BigButton),
        ) {
            AnimatedContent(targetState = primary.first to primary.second, label = "primaryAction") { (text, icon) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(icon), contentDescription = null)
                    Text(
                        stringResource(text),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.padding(start = Spacing.s + Spacing.xs / 2),
                    )
                }
            }
        }
        Button(
            onClick = { onEvent(DetailsEvent.Cancel) },
            modifier = Modifier.heightIn(min = Dimens.BigButton),
            shape = ShapeTokens.CancelButton,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
            // A third of the row is narrow: tighter padding keeps "Cancel" whole.
            contentPadding = PaddingValues(horizontal = Spacing.m),
        ) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
            Text(
                stringResource(R.string.action_cancel),
                style = MaterialTheme.typography.titleMediumEmphasized,
                modifier = Modifier.padding(start = Spacing.xs + Spacing.xs / 2),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
internal fun InfoRow(position: GroupPosition, label: String, value: String) {
    GroupedItem(position = position) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.l, vertical = Spacing.m + Spacing.xs / 2)
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                style = MaterialTheme.typography.bodyMediumEmphasized,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

// region Previews

@ScreenPreviews
@Composable
private fun DetailsPreview() {
    PreviewTheme {
        DetailsScreen(
            state = DetailsUiState.Ready(SampleData.downloads().first(), changeLink = null),
            onEvent = {},
            onBack = {},
        )
    }
}

@Preview(name = "Failed", widthDp = 390, heightDp = 1290, showBackground = true)
@Composable
private fun DetailsFailedPreview() {
    PreviewTheme {
        DetailsScreen(
            state = DetailsUiState.Ready(SampleData.downloads().first { it.status == DownloadStatus.FAILED }, changeLink = null),
            onEvent = {},
            onBack = {},
        )
    }
}

@Preview(name = "Finished", widthDp = 390, heightDp = 1100, showBackground = true)
@Composable
private fun DetailsFinishedPreview() {
    PreviewTheme {
        DetailsScreen(
            state = DetailsUiState.Ready(SampleData.downloads().first { it.status == DownloadStatus.COMPLETED }, changeLink = null),
            onEvent = {},
            onBack = {},
        )
    }
}

@Preview(name = "Finished, verified", widthDp = 390, heightDp = 1100, showBackground = true)
@Composable
private fun DetailsVerifiedPreview() {
    val done = SampleData.downloads().first { it.status == DownloadStatus.COMPLETED }
    val hash = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
    PreviewTheme {
        DetailsScreen(
            state = DetailsUiState.Ready(
                done.copy(hashCheck = HashCheck(expected = hash, computed = hash, state = VerifyState.VERIFIED)),
                changeLink = null,
            ),
            onEvent = {},
            onBack = {},
        )
    }
}

@Preview(name = "Quarantined, mismatch", widthDp = 390, heightDp = 1200, showBackground = true)
@Composable
private fun DetailsQuarantinedPreview() {
    val done = SampleData.downloads().first { it.status == DownloadStatus.COMPLETED }
    PreviewTheme {
        DetailsScreen(
            state = DetailsUiState.Ready(
                done.copy(
                    status = DownloadStatus.QUARANTINED,
                    hashCheck = HashCheck(
                        expected = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
                        computed = "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae",
                        state = VerifyState.MISMATCH,
                    ),
                ),
                changeLink = null,
            ),
            onEvent = {},
            onBack = {},
        )
    }
}

@Preview(name = "Not found", widthDp = 390, heightDp = 600, showBackground = true)
@Composable
private fun DetailsNotFoundPreview() {
    PreviewTheme { DetailsScreen(state = DetailsUiState.NotFound, onEvent = {}, onBack = {}) }
}

// endregion
