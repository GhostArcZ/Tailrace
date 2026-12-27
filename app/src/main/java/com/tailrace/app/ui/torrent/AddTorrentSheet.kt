package com.tailrace.app.ui.torrent

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.engine.android.AllFilesAccess
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.CookieShape
import com.tailrace.app.ui.components.DownloadButtons
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.InfoBanner
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.errorText
import com.tailrace.app.ui.components.rememberFolderPicker
import com.tailrace.app.ui.components.rememberHaptics
import com.tailrace.app.ui.details.TorrentFileList
import com.tailrace.app.ui.details.rememberTorrentFileList
import com.tailrace.app.ui.details.torrentFiles
import com.tailrace.app.ui.details.torrentFilesCard
import com.tailrace.app.ui.newdownload.ExactAlarmDialog
import com.tailrace.app.ui.newdownload.OptionRow
import com.tailrace.app.ui.newdownload.StartTimeDialog
import com.tailrace.app.ui.newdownload.canScheduleExactAlarms
import com.tailrace.app.ui.newdownload.openExactAlarmSettings
import com.tailrace.app.ui.newdownload.rememberStartPermissionGate
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.util.folderPath
import java.time.Instant

/**
 * Adds a torrent from [link] (a magnet link, or the content URI of a `.torrent` file): its files to
 * tick, where to save it, and whether to fetch it in order.
 */
@Composable
fun AddTorrentSheet(
    link: String,
    onDismiss: () -> Unit,
    onStarted: (Long) -> Unit,
    onLater: (() -> Unit)? = null,
    viewModel: AddTorrentViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = androidx.activity.compose.LocalActivity.current
    LaunchedEffect(link) { viewModel.open(link) }
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.close() }
    }
    val haptics = rememberHaptics()
    LaunchedEffect(viewModel) {
        viewModel.starts.collect {
            haptics.started()
            onStarted(it)
        }
    }
    val pickFolder = rememberFolderPicker { viewModel.onEvent(AddTorrentEvent.Folder(it)) }
    val context = LocalContext.current
    val withPermissions = rememberStartPermissionGate(
        folder = state.folder,
        notificationPromptShown = state.notificationPromptShown,
        onNotificationPromptShown = { viewModel.onEvent(AddTorrentEvent.NotificationPromptShown) },
    )
    var showTimePicker by rememberSaveable { mutableStateOf(false) }
    var exactAlarmFor by remember { mutableStateOf<Instant?>(null) }
    // Back from Android's All files access page: the folder may be writable now.
    LifecycleResumeEffect(Unit) {
        viewModel.onEvent(AddTorrentEvent.CheckFolder)
        onPauseOrDispose { }
    }
    AdaptiveSheet(onDismissRequest = onDismiss) {
        AddTorrentContent(
            state = state,
            onEvent = { event ->
                if (event is AddTorrentEvent.Start) {
                    withPermissions { viewModel.onEvent(event) }
                } else {
                    viewModel.onEvent(event)
                }
            },
            onPickFolder = pickFolder,
            onLater = onLater ?: { showTimePicker = true },
        )
    }
    if (showTimePicker) {
        StartTimeDialog(
            onDismiss = { showTimePicker = false },
            onConfirm = { startAt ->
                showTimePicker = false
                if (canScheduleExactAlarms(context)) {
                    withPermissions { viewModel.onEvent(AddTorrentEvent.Start(startAt)) }
                } else {
                    exactAlarmFor = startAt
                }
            },
        )
    }
    exactAlarmFor?.let { startAt ->
        ExactAlarmDialog(
            onAllow = {
                exactAlarmFor = null
                withPermissions { viewModel.onEvent(AddTorrentEvent.Start(startAt)) }
                openExactAlarmSettings(context)
            },
            onNotNow = {
                exactAlarmFor = null
                withPermissions { viewModel.onEvent(AddTorrentEvent.Start(startAt)) }
            },
            onDismiss = { exactAlarmFor = null },
        )
    }
}

@Composable
fun AddTorrentContent(
    state: AddTorrentUiState,
    onEvent: (AddTorrentEvent) -> Unit,
    onPickFolder: () -> Unit,
    modifier: Modifier = Modifier,
    onLater: (() -> Unit)? = null,
) {
    val meta = state.meta
    val files = rememberTorrentFileList(state.files, meta?.let { m -> m.name.takeIf { m.rootIsFolder } }, meta?.infoHash.orEmpty())
    val scroll = rememberLazyListState()
    Column(modifier = modifier.fillMaxWidth()) {
        // A list, not a column: a torrent may have thousands of files, and only those on screen are made.
        LazyColumn(
            state = scroll,
            contentPadding = PaddingValues(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.m),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .torrentFilesCard(scroll, Spacing.xl),
        ) {
            item(key = "title") {
                Text(
                    text = stringResource(R.string.torrent_add_title),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    modifier = Modifier
                        .padding(horizontal = Spacing.xs)
                        .semantics { heading() },
                )
            }
            item(key = "header") { TorrentHeader(state, Modifier.padding(vertical = SectionGap)) }
            if (meta == null) item(key = "phase") { WaitingForFiles(state) } else fileList(files, onEvent)
            item(key = "options") {
                Column(Modifier.animateItem(null, MaterialTheme.motionScheme.defaultSpatialSpec(), null)) {
                    AnimatedVisibility(visible = state.alreadyAdded) {
                        InfoBanner(icon = R.drawable.ic_torrent, text = stringResource(R.string.torrent_already_added), colors = MaterialTheme.extendedColors.warn, modifier = Modifier.padding(top = SectionGap))
                    }
                    AnimatedVisibility(visible = state.waitsForVpn) {
                        InfoBanner(icon = R.drawable.ic_vpn_lock, text = stringResource(R.string.torrent_vpn_waiting), colors = MaterialTheme.extendedColors.warn, modifier = Modifier.padding(top = SectionGap))
                    }
                    Options(state, onEvent, onPickFolder, Modifier.padding(top = SectionGap))
                    AnimatedVisibility(visible = state.copiedToFolder && AllFilesAccess.applies) {
                        val context = LocalContext.current
                        InfoBanner(
                            icon = R.drawable.ic_folder,
                            text = stringResource(R.string.torrent_folder_copied),
                            detail = stringResource(R.string.torrent_folder_copied_allow),
                            modifier = Modifier.padding(top = SectionGap).clickable(role = Role.Button) {
                                AllFilesAccess.settingsIntent(context)?.let { runCatching { context.startActivity(it) } }
                            },
                        )
                    }
                }
            }
        }
        DownloadButtons(enabled = state.canStart, onDownload = { onEvent(AddTorrentEvent.Start()) }, onLater = onLater)
    }
}

/** The space between the sheet's parts. */
private val SectionGap = Spacing.m + Spacing.xs / 2

/** Until the file list is here: asking the peers for it, or why there is none. */
@Composable
private fun WaitingForFiles(state: AddTorrentUiState) {
    AnimatedContent(
        targetState = state.phase,
        contentKey = { it::class },
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "phase",
    ) { phase ->
        when (phase) {
            is TorrentPhase.Loading -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.extendedColors.card, MaterialTheme.shapes.large)
                        .padding(Spacing.l),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    AppLoadingIndicator(Modifier.size(Dimens.CategoryTile))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(if (phase.waitingForVpn) R.string.torrent_files_wait_vpn else R.string.torrent_getting_files),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (phase.peers > 0) {
                            Text(
                                pluralStringResource(R.plurals.torrent_peers, phase.peers, phase.peers),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (state.magnet != null) {
                    Text(
                        stringResource(R.string.torrent_start_now_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Spacing.s),
                    )
                }
            }
            is TorrentPhase.Failed -> InfoBanner(
                icon = R.drawable.ic_error,
                text = errorText(phase.error),
                detail = phase.detail,
                colors = MaterialTheme.extendedColors.fail,
            )
            is TorrentPhase.Ready -> Unit // Its files have the list to themselves.
        }
    }
}

/** The torrent's sign, its name, and where it came from or what it holds. */
@Composable
private fun TorrentHeader(state: AddTorrentUiState, modifier: Modifier = Modifier) {
    val meta = state.meta
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.extendedColors.card, MaterialTheme.shapes.large)
            .padding(Spacing.l),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Box(
            modifier = Modifier
                .size(Dimens.CategoryTile + Spacing.s)
                .background(MaterialTheme.colorScheme.primaryContainer, CookieShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_torrent), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(
                state.name.ifBlank { stringResource(R.string.torrent_magnet) },
                style = MaterialTheme.typography.titleMediumEmphasized.copy(lineBreak = LineBreak.Heading),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            val line = when {
                meta != null -> listOfNotNull(
                    bytesText(meta.totalBytes),
                    pluralStringResource(R.plurals.torrent_file_count, meta.files.size, meta.files.size),
                    meta.trackers.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.torrent_trackers, it, it) },
                ).joinToString(" · ")
                !state.fromFile.isNullOrEmpty() -> stringResource(R.string.torrent_file_source, state.fromFile)
                else -> stringResource(R.string.torrent_magnet)
            }
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The files as the downloading screen shows them: the ones at the top, then folders that open,
 * each file and folder with a box to tick and its priority; All and None. A torrent of one file
 * has nothing to pick from.
 */
private fun LazyListScope.fileList(files: TorrentFileList, onEvent: (AddTorrentEvent) -> Unit) = torrentFiles(
    list = files,
    editable = true,
    onPriority = { file, priority -> onEvent(AddTorrentEvent.Priority(listOf(file.index), priority)) },
    onFolderPriority = { all, priority -> onEvent(AddTorrentEvent.Priority(all.map { it.index }, priority)) },
    onOpenFile = null,
    onAddWebLink = null,
    ticks = files.files.size > 1,
) {
    if (files.files.size == 1) return@torrentFiles
    TextButton(onClick = { onEvent(AddTorrentEvent.SelectAll) }) { Text(stringResource(R.string.torrent_select_all)) }
    TextButton(onClick = { onEvent(AddTorrentEvent.SelectNone) }) { Text(stringResource(R.string.torrent_select_none)) }
}

@Composable
private fun Options(state: AddTorrentUiState, onEvent: (AddTorrentEvent) -> Unit, onPickFolder: () -> Unit, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    GroupedColumn(modifier) {
        GroupedItem(position = GroupPosition.First, onClick = onPickFolder) {
            OptionRow(icon = R.drawable.ic_folder) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.save_to), style = MaterialTheme.typography.bodyLarge)
                    Text(folderText(folderPath(state.folder)), style = MaterialTheme.typography.bodySmall, color = muted)
                }
                Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, tint = muted)
            }
        }
        if (state.alreadyThere) {
            GroupedItem(position = GroupPosition.Middle) {
                OptionRow(
                    icon = R.drawable.ic_folder_open,
                    modifier = Modifier.toggleable(value = state.useExisting, role = Role.Switch, onValueChange = { onEvent(AddTorrentEvent.UseExisting(it)) }),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.torrent_use_existing), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(if (state.useExisting) R.string.torrent_use_existing_on else R.string.torrent_use_existing_off),
                            style = MaterialTheme.typography.bodySmall,
                            color = muted,
                        )
                    }
                    CheckSwitch(checked = state.useExisting, onCheckedChange = null)
                }
            }
        }
        GroupedItem(position = GroupPosition.Middle) {
            OptionRow(
                icon = R.drawable.ic_reorder,
                modifier = Modifier.toggleable(value = state.sequential, role = Role.Switch, onValueChange = { onEvent(AddTorrentEvent.Sequential(it)) }),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.torrent_sequential), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.torrent_sequential_body), style = MaterialTheme.typography.bodySmall, color = muted)
                }
                CheckSwitch(checked = state.sequential, onCheckedChange = null)
            }
        }
        GroupedItem(position = GroupPosition.Middle) {
            OptionRow(
                icon = R.drawable.ic_first_last,
                modifier = Modifier.toggleable(value = state.firstLastFirst, role = Role.Switch, onValueChange = { onEvent(AddTorrentEvent.FirstLastFirst(it)) }),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.torrent_first_last), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.torrent_first_last_body), style = MaterialTheme.typography.bodySmall, color = muted)
                }
                CheckSwitch(checked = state.firstLastFirst, onCheckedChange = null)
            }
        }
        GroupedItem(position = GroupPosition.Last) {
            OptionRow(
                icon = R.drawable.ic_wifi,
                modifier = Modifier.toggleable(value = state.wifiOnly, role = Role.Switch, onValueChange = { onEvent(AddTorrentEvent.WifiOnly(it)) }),
            ) {
                Text(stringResource(R.string.wifi_only), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                CheckSwitch(checked = state.wifiOnly, onCheckedChange = null)
            }
        }
    }
}
