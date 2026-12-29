package com.tailrace.app.ui.newdownload

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.DuplicateKind
import com.tailrace.app.domain.model.Links
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.copyText
import com.tailrace.app.ui.components.rememberFolderPicker
import com.tailrace.app.ui.components.rememberHaptics
import com.tailrace.app.util.ClipboardLinks
import com.tailrace.app.util.FileActions
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

// region Previews

// endregion
