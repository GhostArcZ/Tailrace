package com.tailrace.app.ui.details

import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.ui.changelink.ChangeLinkSheet
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.AppSnackbar
import com.tailrace.app.ui.components.CancelDownloadDialog
import com.tailrace.app.ui.components.DeleteDownloadDialog
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.copyText
import com.tailrace.app.ui.components.rememberConsentLauncher
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.util.ClipboardLinks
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
