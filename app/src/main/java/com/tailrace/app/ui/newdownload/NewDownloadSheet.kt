package com.tailrace.app.ui.newdownload

import androidx.compose.foundation.layout.FlowRow
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.folderText
import java.util.UUID
import com.tailrace.app.ui.components.rememberFolderPicker
import com.tailrace.app.ui.components.DownloadButtons
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import com.tailrace.app.ui.components.rememberHaptics
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.DuplicateKind
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.Links
import com.tailrace.app.engine.hash.HashInput
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.CategoryTile
import com.tailrace.app.ui.components.TailraceFilterChip
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.HashEditor
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.clockText
import com.tailrace.app.ui.components.copyText
import com.tailrace.app.ui.components.labelRes
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.shape
import com.tailrace.app.util.ClipboardLinks
import com.tailrace.app.util.FileActions
import com.tailrace.app.util.folderPath
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

@Composable
fun NewDownloadSheet(
    initialLink: String?,
    /** Set when the link comes from the Browser tab. */
    browserSession: BrowserSession? = null,
    /** The link was asked to be downloaded already (the copied link's button): starts by itself once it is checked. */
    startWhenReady: Boolean = false,
    /** Another number each time the sheet is asked for. */
    asked: Int = 0,
    onDismiss: () -> Unit,
    onStarted: (Long) -> Unit,
    /** The user chose to look at the download this one would repeat. */
    onShowExisting: (Long) -> Unit = {},
    /** Several links were pasted or shared: they go to the sheet for several at once. */
    onSeveralLinks: (List<String>, BrowserSession?) -> Unit = { _, _ -> },
    /** A magnet link, or a `.torrent` file picked here (its content URI): the Add torrent sheet takes it. */
    onTorrent: (String) -> Unit = {},
    /** The list of the page's videos was asked for, from a video picked in the Browser. */
    onOtherVideos: () -> Unit = {},
    /** The link is a web page and the user chose to look at it in the Browser (in a private tab, when it came from one). */
    onOpenInBrowser: (link: String, private: Boolean) -> Unit = { _, _ -> },
    viewModel: NewDownloadViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Checked once when the sheet opens; only the clip's description is read here.
    val clipboard = remember { ClipboardLinks.holds(context) }
    var showTimePicker by rememberSaveable { mutableStateOf(false) }
    var showNotificationPrompt by rememberSaveable { mutableStateOf(false) }
    var exactAlarmFor by remember(viewModel) { mutableStateOf(viewModel.pendingExactAlarmFor) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val next = viewModel.pendingEvent
        viewModel.pendingEvent = null
        next?.let(viewModel::onEvent)
    }

    // Android 8–10 only: writing into the public Download folder needs WRITE_EXTERNAL_STORAGE.
    // Without it, files are still saved, in Tailrace's own storage.
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val next = viewModel.pendingEvent
        viewModel.pendingEvent = null
        next?.let(viewModel::onEvent)
    }

    /** Asks for notifications once, at the first download, after a short explanation. */
    fun submit(event: NewDownloadEvent) {
        val needsStorage = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q && !state.folder.startsWith("content://") &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        if (needsStorage) {
            viewModel.pendingEvent = event
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val needsPrompt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !state.notificationPromptShown &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPrompt) {
            viewModel.pendingEvent = event
            showNotificationPrompt = true
        } else {
            viewModel.onEvent(event)
        }
    }

    // Fresh form on every open, and again if a new link is shared while the sheet is open, but
    // not when the activity is recreated (rotation, folding, font size): the ViewModel still
    // knows this opening by its id and keeps the form. After the process was killed it doesn't,
    // and starts fresh with the settings' defaults.
    // Asked for again ([asked]) while it is open, with the same link too, it starts afresh.
    val opening = rememberSaveable(asked) { UUID.randomUUID().toString() }
    val activity = androidx.activity.compose.LocalActivity.current
    androidx.compose.runtime.DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.close() }
    }
    // The sheet only starts sliding in once the form is set up: filled in while it moved, the
    // window changed under its own animation (defaults, the link, the file card) and it stuttered.
    var formReady by remember { mutableStateOf(viewModel.isOpenFor(opening, initialLink, browserSession)) }
    LaunchedEffect(opening, initialLink, browserSession) {
        viewModel.open(opening, initialLink, browserSession, startWhenReady)
        formReady = true
    }
    val haptics = rememberHaptics()
    val currentSubmit by androidx.compose.runtime.rememberUpdatedState(::submit)
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is NewDownloadEffect.Started -> {
                    haptics.started()
                    onStarted(effect.id)
                }
                NewDownloadEffect.StartNow -> currentSubmit(NewDownloadEvent.DownloadNow)
                is NewDownloadEffect.ShowExisting -> onShowExisting(effect.id)
                is NewDownloadEffect.OpenFile -> {
                    val file = effect.download
                    // Moved or deleted since, no app for it, or an app itself (see FileActionsUi): its details say more.
                    if (FileActions.isApk(file.fileName, file.mimeType) || FileActions.open(context, file.fileLocation, file.fileName, file.mimeType) != FileActions.Result.DONE) onShowExisting(file.id)
                }
                is NewDownloadEffect.SeveralLinks -> onSeveralLinks(effect.links, effect.session)
                is NewDownloadEffect.Torrent -> onTorrent(effect.link)
            }
        }
    }
    val clipScope = androidx.compose.runtime.rememberCoroutineScope()
    val systemClipboard = androidx.compose.ui.platform.LocalClipboard.current
    val pickFolder = rememberFolderPicker { folder -> viewModel.onEvent(NewDownloadEvent.FolderChanged(folder)) }
    val pickTorrent = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { onTorrent(it.toString()) } }

    val freeBytes by androidx.compose.runtime.produceState<Long?>(null, state.folder) {
        value = if (state.folder.startsWith("content://")) null else withContext(Dispatchers.IO) { runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrNull() }
    }

    if (formReady) AdaptiveSheet(onDismissRequest = onDismiss) {
        NewDownloadContent(
            state = state,
            onEvent = viewModel::onEvent,
            showPasteChip = clipboard != ClipboardLinks.Holds.NOTHING && state.link.isEmpty(),
            pasteChipLabel = if (clipboard == ClipboardLinks.Holds.TEXT) R.string.paste_copied_text else R.string.paste_link,
            onPasteLink = { ClipboardLinks.readText(context)?.let(viewModel::paste) },
            onPasteHash = {
                ClipboardLinks.readText(context)?.let { viewModel.onEvent(NewDownloadEvent.HashChanged(it, pasted = true)) }
            },
            onPickFolder = pickFolder,
            onLater = { showTimePicker = true },
            onDownloadNow = { submit(NewDownloadEvent.DownloadNow) },
            freeBytes = freeBytes,
            onOtherVideos = onOtherVideos,
            onOpenInBrowser = { Links.normalize(state.link)?.let { onOpenInBrowser(it, browserSession?.privateSession != null) } },
            onCopyLink = { clipScope.launch { systemClipboard.copyText(state.link, null, null) } },
            onOpenTorrentFile = { runCatching { pickTorrent.launch(arrayOf("application/x-bittorrent", "application/octet-stream")) } },
        )
    }

    state.duplicate?.let { prompt -> DuplicateDialog(prompt, viewModel::onEvent) }

    if (showTimePicker) {
        StartTimeDialog(
            onDismiss = { showTimePicker = false },
            onConfirm = { startAt ->
                showTimePicker = false
                if (canScheduleExactAlarms(context)) {
                    submit(NewDownloadEvent.Schedule(startAt))
                } else {
                    exactAlarmFor = startAt
                    viewModel.pendingExactAlarmFor = startAt
                }
            },
        )
    }

    exactAlarmFor?.let { startAt ->
        ExactAlarmDialog(
            onAllow = {
                exactAlarmFor = null
                viewModel.pendingExactAlarmFor = null
                submit(NewDownloadEvent.Schedule(startAt))
                // Once allowed, the system tells BootReceiver, which moves it to an exact alarm.
                openExactAlarmSettings(context)
            },
            onNotNow = {
                exactAlarmFor = null
                viewModel.pendingExactAlarmFor = null
                submit(NewDownloadEvent.Schedule(startAt))
            },
            onDismiss = {
                exactAlarmFor = null
                viewModel.pendingExactAlarmFor = null
            },
        )
    }

    if (showNotificationPrompt) {
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(painterResource(R.drawable.ic_download), contentDescription = null) },
            title = { Text(stringResource(R.string.notif_permission_title)) },
            text = { Text(stringResource(R.string.notif_permission_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showNotificationPrompt = false
                    viewModel.onEvent(NewDownloadEvent.NotificationPromptShown)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }) { Text(stringResource(R.string.notif_permission_allow)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showNotificationPrompt = false
                    viewModel.onEvent(NewDownloadEvent.NotificationPromptShown)
                    val next = viewModel.pendingEvent
                    viewModel.pendingEvent = null
                    next?.let(viewModel::onEvent)
                }) { Text(stringResource(R.string.not_now)) }
            },
        )
    }
}

/** Asks what to do when the link, or the file name, is already one of the downloads. */
@Composable
private fun DuplicateDialog(prompt: DuplicatePrompt, onEvent: (NewDownloadEvent) -> Unit) {
    val existing = prompt.duplicate.download
    val (title, body) = when {
        prompt.duplicate.kind == DuplicateKind.SAME_NAME ->
            R.string.duplicate_name_title to R.string.duplicate_name_body
        existing.status == DownloadStatus.COMPLETED -> R.string.duplicate_done_title to R.string.duplicate_done_body
        else -> R.string.duplicate_pending_title to R.string.duplicate_pending_body
    }
    AlertDialog(
        onDismissRequest = { onEvent(NewDownloadEvent.DuplicateDismiss) },
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body, existing.fileName)) },
        confirmButton = {
            Row {
                if (prompt.canReplace) {
                    TextButton(onClick = { onEvent(NewDownloadEvent.DuplicateReplace) }) { Text(stringResource(R.string.duplicate_replace)) }
                }
                TextButton(onClick = { onEvent(NewDownloadEvent.DuplicateShow) }) { Text(stringResource(R.string.duplicate_show)) }
            }
        },
        dismissButton = {
            TextButton(onClick = { onEvent(NewDownloadEvent.DuplicateKeepBoth) }) { Text(stringResource(R.string.duplicate_keep_both)) }
        },
    )
}

@Composable
fun NewDownloadContent(
    state: NewDownloadUiState,
    onEvent: (NewDownloadEvent) -> Unit,
    showPasteChip: Boolean,
    onPasteLink: () -> Unit,
    onPasteHash: () -> Unit,
    onPickFolder: () -> Unit,
    onLater: () -> Unit,
    modifier: Modifier = Modifier,
    onDownloadNow: () -> Unit = { onEvent(NewDownloadEvent.DownloadNow) },
    onOpenTorrentFile: () -> Unit = {},
    onOtherVideos: () -> Unit = {},
    onOpenInBrowser: () -> Unit = {},
    onCopyLink: () -> Unit = {},
    @androidx.annotation.StringRes pasteChipLabel: Int = R.string.paste_link,
    freeBytes: Long? = null,
) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.m + Spacing.xs / 2),
        ) {
            val linkError = when (state.probe) {
                ProbeState.InvalidUrl -> stringResource(R.string.link_error_invalid)
                ProbeState.Unreachable -> stringResource(R.string.link_error_unreachable)
                is ProbeState.HttpError -> when (state.probe.code) {
                    in ACCESS_ERRORS -> stringResource(R.string.link_error_access, state.probe.code)
                    HTTP_NOT_FOUND -> stringResource(R.string.link_error_not_found)
                    else -> stringResource(R.string.link_error_http, state.probe.code)
                }
                is ProbeState.StreamRefused -> stringResource(
                    when (state.probe.reason) {
                        StreamRefusal.LIVE -> R.string.link_error_stream_live
                        StreamRefusal.PROTECTED -> R.string.link_error_stream_protected
                        StreamRefusal.UNSUPPORTED -> R.string.link_error_stream_unsupported
                    },
                )
                else -> if (state.pastedNoLink) stringResource(R.string.paste_no_link) else null
            }
            if (state.video != null) {
                VideoForm(state, linkError, onEvent, onRename = { renaming = true }, onOtherVideos)
                Options(state, onEvent, onPickFolder, onPasteHash, freeBytes, onCopyLink)
                return@Column
            }
            Text(
                text = stringResource(R.string.new_download_title),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier
                    .padding(horizontal = Spacing.xs)
                    .semantics { heading() },
            )
            val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
            LabeledField(
                value = state.link,
                onValueChange = { onEvent(NewDownloadEvent.LinkChanged(it)) },
                label = stringResource(R.string.link_label),
                placeholder = stringResource(R.string.link_placeholder),
                leadingIcon = R.drawable.ic_link,
                isError = linkError != null,
                supportingText = linkError,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
                onKeyboardAction = {
                    keyboard?.hide()
                    if (state.canStart) onDownloadNow()
                },
                trailing = if (state.link.isNotEmpty()) {
                    {
                        IconButton(onClick = { onEvent(NewDownloadEvent.ClearLink) }) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_link))
                        }
                    }
                } else {
                    null
                },
            )
            // The server may only have been busy, or the phone without a network for a moment.
            AnimatedVisibility(visible = state.canRetry) {
                androidx.compose.material3.FilledTonalButton(onClick = { onEvent(NewDownloadEvent.Retry) }) { Text(stringResource(R.string.action_retry)) }
            }
            // Paste a copied link, or start from a .torrent file instead of a link.
            AnimatedVisibility(visible = state.link.isEmpty()) {
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    if (showPasteChip) {
                        AssistChip(
                            onClick = onPasteLink,
                            label = { Text(stringResource(pasteChipLabel)) },
                            leadingIcon = {
                                Icon(
                                    painterResource(R.drawable.ic_content_paste),
                                    contentDescription = null,
                                    modifier = Modifier.size(AssistChipDefaults.IconSize),
                                )
                            },
                            shape = ShapeTokens.Chip,
                            modifier = Modifier.heightIn(min = Dimens.Chip),
                        )
                    }
                    AssistChip(
                        onClick = onOpenTorrentFile,
                        label = { Text(stringResource(R.string.torrent_open_file)) },
                        leadingIcon = {
                            Icon(
                                painterResource(R.drawable.ic_torrent),
                                contentDescription = null,
                                modifier = Modifier.size(AssistChipDefaults.IconSize),
                            )
                        },
                        shape = ShapeTokens.Chip,
                        modifier = Modifier.heightIn(min = Dimens.Chip),
                    )
                }
            }

            AnimatedContent(
                targetState = state.probe,
                contentKey = { it::class },
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                // Checking the link and the file card it turns into are the same height, so the sheet
                // doesn't change size while it opens or when the answer comes.
                modifier = Modifier.heightIn(min = if (state.probe is ProbeState.Probing || state.probe is ProbeState.Ready || state.probe is ProbeState.Stream) PreviewHeight else 0.dp),
                label = "probe",
            ) { probe ->
                when (probe) {
                    ProbeState.Probing -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = PreviewHeight)
                            .padding(vertical = Spacing.s),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                    ) {
                        AppLoadingIndicator(modifier = Modifier.size(Dimens.CategoryTile))
                        Text(
                            stringResource(R.string.checking_link),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is ProbeState.Ready -> PreviewCard(
                        result = probe.result,
                        fileName = state.fileName,
                        onRename = { renaming = true },
                    )
                    is ProbeState.Stream -> StreamPreview(
                        info = probe.info,
                        state = state,
                        onQuality = { onEvent(NewDownloadEvent.QualityChanged(it)) },
                        onRename = { renaming = true },
                    )
                    else -> Box(Modifier.fillMaxWidth())
                }
            }

            AnimatedVisibility(visible = state.isWebPage) { WebPageNotice(onOpenInBrowser) }

            Options(state = state, onEvent = onEvent, onPickFolder = onPickFolder, onPasteHash = onPasteHash, freeBytes = freeBytes)
        }

        // Kept visible at the bottom even when Verify checksum or stream qualities expand the form.
        DownloadButtons(enabled = state.canStart, onDownload = onDownloadNow, onLater = onLater)
    }

    if (renaming) {
        RenameDialog(
            current = state.fileName,
            onDismiss = { renaming = false },
            onConfirm = {
                renaming = false
                onEvent(NewDownloadEvent.Rename(it))
            },
        )
    }
}

/** A streaming video: its card (name, length, about how big) and, when it comes in several, the qualities to pick from. */
@Composable
private fun StreamPreview(info: StreamInfo, state: NewDownloadUiState, onQuality: (Int) -> Unit, onRename: () -> Unit) {
    val quality = info.qualities[state.qualityIndex.coerceIn(0, info.qualities.lastIndex)]
    val category = if (info.audioOnly) FileCategory.AUDIO else FileCategory.VIDEO
    val size = info.shownBytes(quality)
    val meta = listOfNotNull(
        stringResource(if (info.audioOnly) R.string.preview_stream_audio else R.string.preview_stream),
        clockText(info.durationSec.toLong()),
        // With only one there are no tiles to say it.
        quality.label.takeIf { info.qualities.size == 1 && it.isNotBlank() },
        quality.codec.takeIf { info.qualities.size == 1 },
        size?.let { stringResource(R.string.preview_about_size, bytesText(it)) },
    ).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.extendedColors.card, GroupPosition.Single.shape())
                .padding(RowPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RowPadding),
        ) {
            CategoryTile(category, size = Dimens.CategoryTileLarge, iconSize = Dimens.IconLarge)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
                Text(state.fileName, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRename) {
                Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.action_rename), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        QualityPicker(state.options, state.option, playing = null, onQuality)
    }
}

/** A video picked in the Browser: what it is, the qualities it comes in, and the way to the page's other videos. */
@Composable
private fun VideoForm(state: NewDownloadUiState, error: String?, onEvent: (NewDownloadEvent) -> Unit, onRename: () -> Unit, onOtherVideos: () -> Unit) {
    VideoHead(state, onRename)
    state.existing?.let { ExistingVideo(it, onOpen = { onEvent(NewDownloadEvent.OpenExisting) }) }
    if (error != null) VideoError(error, onRetry = { onEvent(NewDownloadEvent.Retry) })
    if (state.probe is ProbeState.Probing) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m), modifier = Modifier.heightIn(min = Dimens.QualityTile)) {
            AppLoadingIndicator(modifier = Modifier.size(Dimens.CategoryTile))
            Text(stringResource(R.string.checking_video), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    QualityPicker(state.options, state.option, state.playing) { onEvent(NewDownloadEvent.QualityChanged(it)) }
    if (state.others > 0) {
        GroupedItem(position = GroupPosition.Single, onClick = onOtherVideos) {
            OptionRow(icon = R.drawable.ic_videocam) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.other_videos), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        pluralStringResource(R.plurals.other_videos_count, state.others, state.others),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PreviewCard(result: ProbeResult, fileName: String, onRename: () -> Unit) {
    val meta = listOfNotNull(
        stringResource(result.category.labelRes()),
        result.totalBytes?.let { bytesText(it) } ?: stringResource(R.string.size_unknown),
        stringResource(if (result.resumable) R.string.preview_resumable else R.string.preview_not_resumable),
    ).joinToString(" · ")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.extendedColors.card, GroupPosition.Single.shape())
            .padding(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowPadding),
    ) {
        CategoryTile(result.category, size = Dimens.CategoryTileLarge, iconSize = Dimens.IconLarge)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
            Text(fileName, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onRename) {
            Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.action_rename), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The link is a page: what to do to get the file or the video on it. Downloading still saves the page itself. */
@Composable
private fun WebPageNotice(onOpenInBrowser: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer, GroupPosition.Single.shape())
            .padding(RowPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Text(
            stringResource(R.string.link_web_page),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Button(onClick = onOpenInBrowser) {
            Icon(painterResource(R.drawable.ic_public), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.open_in_browser))
        }
    }
}

/**
 * Where the file goes, and everything else folded away under More options: the row says what is set,
 * so it only needs opening to change something.
 */
@Composable
private fun Options(
    state: NewDownloadUiState,
    onEvent: (NewDownloadEvent) -> Unit,
    onPickFolder: () -> Unit,
    onPasteHash: () -> Unit,
    /** Free space where the file goes; null when it isn't known (a card, or a folder of another app). */
    freeBytes: Long?,
    onCopyLink: () -> Unit = {},
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var opened by rememberSaveable { mutableStateOf(false) }
    // A checksum that can't be right holds the download back: it must be in sight.
    val open = opened || !state.hashUsable
    val needed = state.bytes
    // A checksum published beside the file, not yet used: one tap puts it in.
    val offer = state.foundChecksum?.takeIf { !(state.verifyExpanded && state.expectedHash.isNotBlank()) }
    // A video fetches at most 8 pieces at once: a higher choice shows as 8.
    val connections = if (state.isStream) state.connections.coerceAtMost(AppSettings.MAX_STREAM_CONNECTIONS) else state.connections
    val subtitles = (state.probe as? ProbeState.Stream)?.info?.subtitles.orEmpty()
    GroupedColumn {
        GroupedItem(position = GroupPosition.First, onClick = onPickFolder) {
            OptionRow(icon = R.drawable.ic_folder) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.save_to), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        listOfNotNull(
                            folderText(folderPath(state.folder)),
                            freeBytes?.let { stringResource(R.string.save_to_free, bytesText(it)) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (freeBytes != null && (needed ?: 0) > freeBytes) MaterialTheme.colorScheme.error else muted,
                    )
                }
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = muted)
            }
        }
        GroupedItem(position = if (open) GroupPosition.Middle else GroupPosition.Last) {
            val stateText = stringResource(if (open) R.string.more_options_shown else R.string.more_options_hidden)
            OptionRow(
                icon = R.drawable.ic_tune,
                modifier = Modifier
                    .clickable(role = Role.Button) { opened = !open }
                    .semantics { stateDescription = stateText },
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.more_options), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        listOfNotNull(
                            pluralStringResource(R.plurals.connections_count, connections, connections),
                            stringResource(if (state.wifiOnly) R.string.wifi_only else R.string.summary_any_network),
                            offer?.let { stringResource(R.string.verify_found, it.algorithm.label) },
                            subtitles.getOrNull(state.subtitleIndex)?.let { stringResource(R.string.subtitles_set, it.label.ifBlank { it.language ?: stringResource(R.string.subtitles) }) }
                                ?: stringResource(R.string.subtitles_offered).takeIf { subtitles.isNotEmpty() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                }
                Icon(painterResource(if (open) R.drawable.ic_expand_less else R.drawable.ic_expand_more), contentDescription = null, tint = muted)
            }
        }
        AnimatedVisibility(visible = open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            GroupedColumn {
                // The link, which the video's name and picture stand for: here to look at and to copy.
                if (state.video != null) GroupedItem(position = GroupPosition.Middle) {
                    OptionRow(icon = R.drawable.ic_link, modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.copy_link), onClick = onCopyLink)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.link_label), style = MaterialTheme.typography.bodyLarge)
                            Text(state.link, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null, tint = muted)
                    }
                }
                // A stream's subtitles: none, or one language, saved beside the video.
                if (subtitles.isNotEmpty()) GroupedItem(position = GroupPosition.Middle) {
                    Column(
                        modifier = Modifier.padding(horizontal = Spacing.l, vertical = RowPadding),
                        verticalArrangement = Arrangement.spacedBy(Spacing.s),
                    ) {
                        Text(stringResource(R.string.subtitles), style = MaterialTheme.typography.bodyLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            TailraceFilterChip(
                                selected = state.subtitleIndex < 0,
                                onClick = { onEvent(NewDownloadEvent.SubtitleChanged(-1)) },
                                label = stringResource(R.string.subtitles_none),
                            )
                            subtitles.forEachIndexed { i, track ->
                                TailraceFilterChip(
                                    selected = state.subtitleIndex == i,
                                    onClick = { onEvent(NewDownloadEvent.SubtitleChanged(i)) },
                                    label = track.label.ifBlank { stringResource(R.string.subtitles) },
                                )
                            }
                        }
                    }
                }
                GroupedItem(position = GroupPosition.Middle) {
                    Column(
                        modifier = Modifier.padding(horizontal = Spacing.l, vertical = RowPadding),
                        verticalArrangement = Arrangement.spacedBy(Spacing.s + Spacing.xs / 2),
                    ) {
                        Text(stringResource(R.string.connections), style = MaterialTheme.typography.bodyLarge)
                        ConnectedChoiceGroup(
                            options = AppSettings.ConnectionChoices,
                            selected = connections,
                            onSelect = { onEvent(NewDownloadEvent.ConnectionsChanged(it)) },
                            label = { numberText(it) },
                            // A server without resume support can only be read over one connection; a video, over at most 8.
                            enabled = {
                                when {
                                    it == 1 -> true
                                    state.isStream -> it <= AppSettings.MAX_STREAM_CONNECTIONS
                                    else -> (state.probe as? ProbeState.Ready)?.result?.resumable != false
                                }
                            },
                        )
                    }
                }
                // A stream is repackaged from many pieces: there is no file on the server to check a hash against.
                if (!state.isStream) GroupedItem(position = GroupPosition.Middle) {
                    Column {
                        // Only the header row toggles expansion so tapping empty space inside HashEditor never collapses it.
                        OptionRow(
                            icon = R.drawable.ic_verified_user,
                            modifier = Modifier.clickable {
                                onEvent(if (offer != null) NewDownloadEvent.UseFoundChecksum else NewDownloadEvent.ToggleVerify)
                            },
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.verify_checksum), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    if (offer != null) stringResource(R.string.verify_found, offer.algorithm.label) else stringResource(R.string.verify_checksum_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (offer != null) MaterialTheme.colorScheme.primary else muted,
                                )
                            }
                            if (offer != null) {
                                Text(
                                    stringResource(R.string.verify_use),
                                    style = MaterialTheme.typography.labelLargeEmphasized,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else if (!state.verifyExpanded) {
                                Text(
                                    stringResource(R.string.action_add),
                                    style = MaterialTheme.typography.labelLargeEmphasized,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.action_remove), tint = muted)
                            }
                        }
                        AnimatedVisibility(
                            visible = state.verifyExpanded,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically(),
                        ) {
                            val hashError = when (val check = state.hashCheck) {
                                HashInput.Check.NotHex -> stringResource(R.string.hash_error_not_hex)
                                is HashInput.Check.WrongLength ->
                                    pluralStringResource(R.plurals.hash_error_length, check.expected, state.hashAlgorithm.label, check.expected, check.actual)
                                else -> null
                            }
                            HashEditor(
                                algorithm = state.hashAlgorithm,
                                onAlgorithmChange = { onEvent(NewDownloadEvent.AlgorithmChanged(it)) },
                                expectedHash = state.expectedHash,
                                onExpectedHashChange = { onEvent(NewDownloadEvent.HashChanged(it)) },
                                onPaste = onPasteHash,
                                hashError = hashError,
                                modifier = Modifier.padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l),
                            )
                        }
                    }
                }
                GroupedItem(position = GroupPosition.Last) {
                    OptionRow(
                        icon = R.drawable.ic_wifi,
                        modifier = Modifier.toggleable(
                            value = state.wifiOnly,
                            role = Role.Switch,
                            onValueChange = { onEvent(NewDownloadEvent.WifiOnlyChanged(it)) },
                        ),
                    ) {
                        Text(stringResource(R.string.wifi_only), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        CheckSwitch(checked = state.wifiOnly, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

@Composable
internal fun OptionRow(
    icon: Int,
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l, vertical = RowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_file)) },
        text = {
            LabeledField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.file_name_label),
                keyboardType = KeyboardType.Text,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
internal fun StartTimeDialog(onDismiss: () -> Unit, onConfirm: (Instant) -> Unit) {
    val now = remember { ZonedDateTime.now() }
    val pickerState = rememberTimePickerState(initialHour = (now.hour + 1) % HOURS_PER_DAY, initialMinute = 0)
    TimePickerDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pick_start_time)) },
        confirmButton = {
            TextButton(onClick = { onConfirm(nextOccurrence(pickerState.hour, pickerState.minute)) }) {
                Text(stringResource(R.string.schedule))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) {
        TimePicker(state = pickerState)
    }
}

/** The next time the clock shows hour:minute: today if still ahead, otherwise tomorrow. */
internal fun nextOccurrence(hour: Int, minute: Int, now: ZonedDateTime = ZonedDateTime.now()): Instant {
    val today = now.with(LocalTime.of(hour, minute))
    return (if (today.isAfter(now)) today else today.plusDays(1)).toInstant()
}

internal val RowPadding = Spacing.m + Spacing.xs / 2

/** The height of the file card (its tile and padding), which checking the link takes the room of too. */
private val PreviewHeight = Dimens.CategoryTileLarge + RowPadding * 2
private const val HOURS_PER_DAY = 24
internal val ACCESS_ERRORS = setOf(401, 403, 410)
internal const val HTTP_NOT_FOUND = 404

// region Previews

private val previewReady = NewDownloadUiState(
    link = "https://cdn.example.com/media/mountain-trail-4k.mp4",
    probe = ProbeState.Ready(
        ProbeResult(
            finalUrl = "https://cdn.example.com/media/mountain-trail-4k.mp4",
            fileName = "mountain-trail-4k.mp4",
            category = FileCategory.VIDEO,
            mimeType = "video/mp4",
            totalBytes = 1_218_000_000,
            resumable = true,
            etag = null,
            lastModified = null,
        ),
    ),
    fileName = "mountain-trail-4k.mp4",
    folder = "Movies/Downloads",
    connections = 8,
    wifiOnly = true,
)

@com.tailrace.app.ui.components.ScreenPreviews
@Composable
private fun NewDownloadPreview() {
    PreviewTheme {
        NewDownloadContent(previewReady, {}, showPasteChip = false, onPasteLink = {}, onPasteHash = {}, onPickFolder = {}, onLater = {})
    }
}

@Preview(name = "Probing", widthDp = 390, heightDp = 700, showBackground = true)
@Composable
private fun NewDownloadProbingPreview() {
    PreviewTheme {
        NewDownloadContent(
            NewDownloadUiState(link = "https://example.com/big.iso", probe = ProbeState.Probing, folder = "Download/Tailrace"),
            {},
            showPasteChip = false,
            onPasteLink = {},
            onPasteHash = {},
            onPickFolder = {},
            onLater = {},
        )
    }
}

@Preview(name = "Empty with paste chip, verify open", widthDp = 390, heightDp = 1000, showBackground = true)
@Composable
private fun NewDownloadEmptyPreview() {
    PreviewTheme {
        NewDownloadContent(
            NewDownloadUiState(folder = "Download/Tailrace", verifyExpanded = true),
            {},
            showPasteChip = true,
            onPasteLink = {},
            onPasteHash = {},
            onPickFolder = {},
            onLater = {},
        )
    }
}

@Preview(name = "Web page", widthDp = 390, heightDp = 700, showBackground = true)
@Composable
private fun NewDownloadWebPagePreview() {
    PreviewTheme {
        NewDownloadContent(
            NewDownloadUiState(
                link = "https://example.com/videos/42",
                probe = ProbeState.Ready(ProbeResult("https://example.com/videos/42", "42.html", FileCategory.DOCUMENT, "text/html", null, false, null, null)),
                fileName = "42.html",
                folder = "Download/Tailrace",
            ),
            {},
            showPasteChip = false,
            onPasteLink = {},
            onPasteHash = {},
            onPickFolder = {},
            onLater = {},
        )
    }
}

@Preview(name = "Invalid link", widthDp = 390, heightDp = 700, showBackground = true)
@Composable
private fun NewDownloadErrorPreview() {
    PreviewTheme {
        NewDownloadContent(
            NewDownloadUiState(link = "cdn.example com/file", probe = ProbeState.InvalidUrl, folder = "Download/Tailrace"),
            {},
            showPasteChip = false,
            onPasteLink = {},
            onPasteHash = {},
            onPickFolder = {},
            onLater = {},
        )
    }
}

// endregion
