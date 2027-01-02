package com.tailrace.app.ui.newdownload

import android.os.Environment
import android.os.StatFs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.DuplicateKind
import com.tailrace.app.domain.model.Links
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.CollectEffects
import com.tailrace.app.ui.components.copyText
import com.tailrace.app.ui.components.rememberFolderPicker
import com.tailrace.app.ui.components.rememberHaptics
import com.tailrace.app.ui.components.rememberPaste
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
    val withPermissions = rememberStartPermissionGate(
        folder = state.folder,
        notificationPromptShown = state.notificationPromptShown,
        onNotificationPromptShown = { viewModel.onEvent(NewDownloadEvent.NotificationPromptShown) },
    )
    val submit = { event: NewDownloadEvent -> withPermissions { viewModel.onEvent(event) } }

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
    val currentSubmit by androidx.compose.runtime.rememberUpdatedState(submit)
    CollectEffects(viewModel.effects) { effect ->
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
    val clipScope = androidx.compose.runtime.rememberCoroutineScope()
    val systemClipboard = androidx.compose.ui.platform.LocalClipboard.current
    val pickFolder = rememberFolderPicker { folder -> viewModel.onEvent(NewDownloadEvent.FolderChanged(folder)) }
    val pickTorrent = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { onTorrent(it.toString()) } }

    val freeBytes by androidx.compose.runtime.produceState<Long?>(null, state.folder) {
        value = if (state.folder.startsWith("content://")) null else withContext(Dispatchers.IO) { runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrNull() }
    }

    val pasteLink = rememberPaste(viewModel::paste)
    val pasteHash = rememberPaste { viewModel.onEvent(NewDownloadEvent.HashChanged(it, pasted = true)) }
    if (formReady) AdaptiveSheet(onDismissRequest = onDismiss) {
        NewDownloadContent(
            state = state,
            onEvent = viewModel::onEvent,
            showPasteChip = clipboard != ClipboardLinks.Holds.NOTHING && state.link.isEmpty(),
            pasteChipLabel = if (clipboard == ClipboardLinks.Holds.TEXT) R.string.paste_copied_text else R.string.paste_link,
            onPasteLink = pasteLink,
            onPasteHash = pasteHash,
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

    StartLaterDialogs(open = showTimePicker, onDismiss = { showTimePicker = false }, onConfirm = { startAt, then ->
        withPermissions {
            viewModel.onEvent(NewDownloadEvent.Schedule(startAt))
            then()
        }
    })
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
