package com.tailrace.app.ui.components

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.data.repository.BatchDeleteEffect
import com.tailrace.app.data.repository.BatchDeleteState
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import kotlinx.coroutines.launch

/** Something to do with the checked rows, beside deleting them. */
class SelectionAction(val label: Int, val icon: Int, val onClick: () -> Unit)

/**
 * Replaces a screen's title while selecting: close, how many are checked, select all, delete.
 * Pinned above the list so it stays reachable however far the list is scrolled.
 */
@Composable
fun SelectionBar(
    count: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onToggleAll: () -> Unit,
    onDelete: () -> Unit,
    /** Sends the checked files to another app; null where there is nothing to share (downloads). */
    onShare: (() -> Unit)? = null,
    /** What the checked rows can do besides: one is a button of its own, several share a menu, so the bar fits a narrow phone. */
    actions: List<SelectionAction> = emptyList(),
) {
    val selectAllLabel = stringResource(R.string.select_all)
    val allState = when {
        allSelected -> ToggleableState.On
        count == 0 -> ToggleableState.Off
        else -> ToggleableState.Indeterminate
    }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .heightIn(min = Dimens.SelectionBar)
                .padding(horizontal = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.selection_close))
            }
            Text(
                text = pluralStringResource(R.plurals.selection_count, count, count),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = Spacing.s)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            // "All" with its checkbox, as one target: some checked shows as a dash.
            Row(
                modifier = Modifier
                    .clip(ShapeTokens.Full)
                    .triStateToggleable(state = allState, role = Role.Checkbox, onClick = onToggleAll)
                    .semantics { contentDescription = selectAllLabel }
                    .heightIn(min = Dimens.MinTouchTarget)
                    .padding(start = Spacing.xs, end = Spacing.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TriStateCheckbox(state = allState, onClick = null)
                Text(
                    stringResource(R.string.select_all_short),
                    modifier = Modifier
                        .padding(start = Spacing.xs)
                        .clearAndSetSemantics { },
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
            if (onShare != null) {
                IconButton(onClick = onShare, enabled = count > 0) {
                    Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share_selected))
                }
            }
            if (actions.size == 1) {
                val action = actions.single()
                IconButton(onClick = action.onClick) { Icon(painterResource(action.icon), stringResource(action.label)) }
            } else if (actions.size > 1) {
                SelectionMenu(actions)
            }
            IconButton(onClick = onDelete, enabled = count > 0) {
                Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_selected))
            }
        }
    }
}

@Composable
private fun SelectionMenu(actions: List<SelectionAction>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.selection_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(action.label)) },
                    leadingIcon = { Icon(painterResource(action.icon), contentDescription = null) },
                    onClick = {
                        open = false
                        action.onClick()
                    },
                )
            }
        }
    }
}

/** A checkbox with its label, the whole row ticking it: the tick boxes in the delete questions and in Clear data. */
@Composable
fun LabeledCheckbox(checked: Boolean, onCheckedChange: (Boolean) -> Unit, label: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ShapeTokens.Tile)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = Spacing.s))
    }
}

/**
 * "Delete download?" for one download, from its swipe, its details or the Files list. The download
 * and its saved file are deleted; with [savedFile] there is a tick box to keep the file, and
 * [onConfirm] is told whether the file goes too. A download with no saved file (unfinished, or held
 * after a checksum mismatch) has nothing to keep: its data is deleted.
 */
@Composable
fun DeleteDownloadDialog(
    fileName: String,
    savedFile: Boolean,
    onConfirm: (deleteFile: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    quarantined: Boolean = false,
) {
    var keepFile by rememberSaveable(fileName) { mutableStateOf(false) }
    val body = when {
        savedFile && keepFile -> R.string.delete_entry_body
        savedFile -> R.string.delete_file_body
        quarantined -> R.string.delete_quarantined_body
        else -> R.string.delete_download_body
    }
    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
        title = { Text(stringResource(R.string.delete_download_title)) },
        text = {
            Column {
                Text(stringResource(body, fileName))
                if (savedFile) {
                    LabeledCheckbox(
                        checked = keepFile,
                        onCheckedChange = { keepFile = it },
                        label = stringResource(R.string.keep_file_on_device),
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(!savedFile || !keepFile) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.action_delete)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * "Delete 3 downloads?": how many saved files go, how many unfinished ones stop; no undo. With
 * saved files it has the tick box to keep them: [onConfirm] is told whether to delete those files
 * too (by default they are deleted: ticked, they stay on the device).
 */
@Composable
fun DeleteSelectedDialog(savedFiles: Int, unfinished: Int, onConfirm: (deleteFiles: Boolean) -> Unit, onDismiss: () -> Unit) {
    val total = savedFiles + unfinished
    var keepFiles by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
        title = { Text(pluralStringResource(R.plurals.delete_selected_title, total, total)) },
        text = {
            Column {
                Text(
                    buildList {
                        if (savedFiles > 0) {
                            val files = if (keepFiles) R.plurals.delete_selected_files_kept else R.plurals.delete_selected_files
                            add(pluralStringResource(files, savedFiles, savedFiles))
                        }
                        if (unfinished > 0) add(pluralStringResource(R.plurals.delete_selected_unfinished, unfinished, unfinished))
                        add(stringResource(R.string.delete_selected_final))
                    }.joinToString(" "),
                )
                if (savedFiles > 0) {
                    LabeledCheckbox(
                        checked = keepFiles,
                        onCheckedChange = { keepFiles = it },
                        label = pluralStringResource(R.plurals.keep_files_on_device, savedFiles),
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                // With no saved file there is nothing to keep: unfinished data always goes.
                onClick = { onConfirm(!keepFiles || savedFiles == 0) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.action_delete)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Shows the result of a batch delete, or first asks the system's "Allow Tailrace to delete…?"
 * for files the app no longer owns. [onConsentGiven] continues the delete after approval.
 */
@Composable
fun rememberBatchDeleteHandler(
    snackbar: SnackbarHostState,
    files: FileActionsUi,
    onConsentGiven: (BatchDeleteState) -> Unit,
): (BatchDeleteEffect) -> Unit {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val consentGiven by rememberUpdatedState(onConsentGiven)
    var awaiting by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = BatchDeleteStateSaver) {
        mutableStateOf<BatchDeleteState?>(null)
    }

    fun report(deleted: Int, total: Int, left: Int, kept: Boolean = false) {
        val message = if (deleted == total) {
            // Files kept on purpose: the downloads were removed, not deleted.
            resources.getQuantityString(if (kept) R.plurals.removed_downloads else R.plurals.deleted_downloads, deleted, deleted)
        } else {
            resources.getQuantityString(R.plurals.deleted_some, total, deleted, total)
        }
        if (left > 0) {
            files.reportLeftOnDevice("$message. ${resources.getQuantityString(R.plurals.files_left, left, left)}")
            return
        }
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val pending = awaiting ?: return@rememberLauncherForActivityResult
        awaiting = null
        if (result.resultCode == Activity.RESULT_OK) {
            consentGiven(pending)
        } else {
            report(pending.deletedSoFar, pending.total, pending.leftSoFar)
        }
    }
    return remember(launcher, snackbar, files) {
        { effect ->
            when (effect) {
                is BatchDeleteEffect.Deleted -> report(effect.deleted, effect.total, effect.filesLeftOnDevice, effect.filesKept)
                is BatchDeleteEffect.RequestConsent -> {
                    awaiting = effect.remaining
                    launcher.launch(IntentSenderRequest.Builder(effect.request).build())
                }
            }
        }
    }
}

private val BatchDeleteStateSaver = androidx.compose.runtime.saveable.listSaver<BatchDeleteState?, Any>(
    save = { state ->
        if (state == null) {
            emptyList()
        } else {
            listOf(state.ids.toLongArray(), state.total, state.deletedSoFar, state.leftSoFar, state.deleteFiles)
        }
    },
    restore = { list ->
        if (list.size < 5) {
            null
        } else {
            BatchDeleteState(
                ids = (list[0] as LongArray).toList(),
                total = list[1] as Int,
                deletedSoFar = list[2] as Int,
                leftSoFar = list[3] as Int,
                deleteFiles = list[4] as Boolean,
            )
        }
    },
)
