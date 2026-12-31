package com.tailrace.app.ui.newdownload

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.engine.stream.StreamQuality
import com.tailrace.app.ui.components.CollectEffects
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.R
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.CategoryTile
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.TailraceFilterChip
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.rememberFolderPicker
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.util.folderPath

/**
 * Several links at once: each one with what checking it found and a tick, then one set of options
 * for all of them, and a button that starts the ticked ones.
 */
@Composable
fun BatchDownloadSheet(
    links: List<String>,
    browserSession: BrowserSession? = null,
    onDismiss: () -> Unit,
    onStarted: (Int) -> Unit,
    viewModel: BatchDownloadViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = androidx.activity.compose.LocalActivity.current
    androidx.compose.runtime.DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.close() }
    }
    var ready by remember { mutableStateOf(viewModel.isOpenFor(links, browserSession)) }
    LaunchedEffect(links, browserSession) {
        viewModel.open(links, browserSession)
        ready = true
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is BatchEffect.Started -> onStarted(effect.count)
        }
    }
    val pickFolder = rememberFolderPicker(viewModel::setFolder)
    val withPermissions = rememberStartPermissionGate(
        folder = state.folder,
        notificationPromptShown = state.notificationPromptShown,
        onNotificationPromptShown = viewModel::markNotificationPromptShown,
    )
    // Closed with some links left over: the ones that did start are still announced.
    val dismiss = { if (state.started > 0) onStarted(state.started) else onDismiss() }
    if (ready) AdaptiveSheet(onDismissRequest = dismiss) {
        BatchContent(
            state = state,
            onToggle = viewModel::toggle,
            onPickFolder = pickFolder,
            onConnections = viewModel::setConnections,
            onWifiOnly = viewModel::setWifiOnly,
            onMaxHeight = viewModel::setMaxHeight,
            onStart = { withPermissions(viewModel::submit) },
            onRecheck = viewModel::recheckFailed,
            onDone = dismiss,
        )
    }
}

@Composable
internal fun BatchContent(
    state: BatchUiState,
    onToggle: (String) -> Unit,
    onPickFolder: () -> Unit,
    onConnections: (Int) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onStart: () -> Unit,
    onRecheck: () -> Unit = {},
    onDone: () -> Unit = {},
    onMaxHeight: (Int?) -> Unit = {},
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier = Modifier.fillMaxWidth().testTag(BATCH_SHEET_TAG)) {
        // Only the rows on screen are made: a pasted list can be hundreds of links.
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            contentPadding = PaddingValues(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap),
        ) {
            item(contentType = "title") { Column(Modifier.padding(start = Spacing.xs, bottom = BlockGap)) {
                Text(
                    if (state.started > 0) {
                        pluralStringResource(R.plurals.batch_not_started, state.items.size, state.items.size)
                    } else {
                        pluralStringResource(R.plurals.batch_title, state.items.size, state.items.size)
                    },
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    when {
                        state.checking > 0 -> pluralStringResource(R.plurals.batch_checking, state.checking, state.checking)
                        state.started > 0 -> pluralStringResource(R.plurals.batch_started, state.started, state.started)
                        else -> pluralStringResource(R.plurals.batch_ready, state.toStart.size, state.toStart.size)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                )
            } }

            itemsIndexed(state.items, key = { _, item -> item.url }, contentType = { _, _ -> "link" }) { index, item ->
                GroupedItem(position = groupPosition(index, state.items.size)) {
                    val quality = (item.probe as? ProbeState.Stream)?.let { state.qualityOf(it.info) }
                    BatchRow(item, quality, onToggle = { onToggle(item.url) })
                }
            }

            if (state.failed > 0) {
                item(contentType = "recheck") {
                    Box(Modifier.fillMaxWidth().padding(top = BlockGap), contentAlignment = Alignment.CenterEnd) {
                        TextButton(onClick = onRecheck) {
                            Text(pluralStringResource(R.plurals.batch_recheck, state.failed, state.failed))
                        }
                    }
                }
            }

            item(contentType = "options") { GroupedColumn(Modifier.padding(top = BlockGap)) {
                GroupedItem(position = GroupPosition.First, onClick = onPickFolder) {
                    OptionRow(icon = R.drawable.ic_folder) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.save_to), style = MaterialTheme.typography.bodyLarge)
                            Text(folderText(folderPath(state.folder)), style = MaterialTheme.typography.bodySmall, color = muted)
                        }
                        Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, tint = muted)
                    }
                }
                if (state.heights.size > 1) {
                    GroupedItem(position = GroupPosition.Middle) { QualityChoice(state, onMaxHeight) }
                }
                // Torrents alone have no server to open connections to.
                if (!state.items.all { it.isTorrent }) GroupedItem(position = GroupPosition.Middle) {
                    Column(
                        modifier = Modifier.padding(horizontal = Spacing.l, vertical = RowPadding),
                        verticalArrangement = Arrangement.spacedBy(Spacing.s + Spacing.xs / 2),
                    ) {
                        Text(stringResource(R.string.connections), style = MaterialTheme.typography.bodyLarge)
                        ConnectedChoiceGroup(
                            options = AppSettings.ConnectionChoices,
                            selected = state.connections,
                            onSelect = onConnections,
                            label = { numberText(it) },
                        )
                        Text(stringResource(R.string.batch_connections_hint), style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                }
                GroupedItem(position = GroupPosition.Last) {
                    OptionRow(
                        icon = R.drawable.ic_wifi,
                        modifier = Modifier.toggleable(value = state.wifiOnly, role = Role.Switch, onValueChange = onWifiOnly),
                    ) {
                        Text(stringResource(R.string.wifi_only), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        CheckSwitch(checked = state.wifiOnly, onCheckedChange = null)
                    }
                }
            } }
        }

        // Nothing left that could start: the button closes the sheet instead of sitting there switched off.
        val done = state.started > 0 && state.checking == 0 && state.items.none { it.usable }
        Button(
            onClick = if (done) onDone else onStart,
            enabled = done || state.canStart,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.s, bottom = Spacing.xxl)
                .heightIn(min = Dimens.ActionButton),
            shapes = ButtonDefaults.shapes(),
        ) {
            if (done) {
                Text(stringResource(R.string.batch_done))
            } else {
                Icon(painterResource(R.drawable.ic_download), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    pluralStringResource(R.plurals.batch_start, state.toStart.size, state.toStart.size),
                    modifier = Modifier.padding(start = Spacing.s),
                )
            }
        }
    }
}

/** One quality for all the videos: the best, or the best up to a height some of them come in. */
@Composable
private fun QualityChoice(state: BatchUiState, onMaxHeight: (Int?) -> Unit) {
    Column(
        modifier = Modifier.padding(vertical = RowPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.s + Spacing.xs / 2),
    ) {
        Text(stringResource(R.string.batch_quality), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = Spacing.l))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.l),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            TailraceFilterChip(selected = state.maxHeight == null, onClick = { onMaxHeight(null) }, label = stringResource(R.string.batch_quality_best))
            state.heights.forEach { height ->
                TailraceFilterChip(selected = state.maxHeight == height, onClick = { onMaxHeight(height) }, label = StreamCodecs.heightLabel(height, null))
            }
        }
        Text(
            stringResource(R.string.batch_quality_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.l),
        )
    }
}

@Composable
private fun BatchRow(item: BatchItem, quality: StreamQuality?, onToggle: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = item.checked, enabled = item.usable, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(start = Spacing.s, end = Spacing.l, top = Spacing.s, bottom = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Checkbox(checked = item.checked && item.usable, onCheckedChange = null, enabled = item.usable)
        Box(Modifier.size(Dimens.CategoryTileSmall), contentAlignment = Alignment.Center) {
            when (val probe = item.probe) {
                ProbeState.Probing -> AppLoadingIndicator(Modifier.size(Dimens.CategoryTileSmall))
                is ProbeState.Ready -> CategoryTile(probe.result.category, size = Dimens.CategoryTileSmall)
                is ProbeState.Stream -> CategoryTile(if (probe.info.audioOnly) FileCategory.AUDIO else FileCategory.VIDEO, size = Dimens.CategoryTileSmall)
                is ProbeState.Torrent -> CategoryTile(
                    probe.meta?.files?.maxByOrNull { it.sizeBytes }?.let { FileCategory.of(null, it.name) } ?: FileCategory.OTHER,
                    size = Dimens.CategoryTileSmall,
                    badge = R.drawable.ic_torrent,
                )
                else -> Icon(painterResource(R.drawable.ic_error), contentDescription = null, tint = MaterialTheme.colorScheme.error)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                item.fileName.ifEmpty { item.url },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                batchDetail(item, quality),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.usable && !item.notAdded || item.torrentAlreadyAdded || item.probe is ProbeState.Probing) muted else MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** "780 MB" / "Stream · 1080p · about 1.2 GB" / why it can't be downloaded; "Already in your downloads" first when it is. */
@Composable
private fun batchDetail(item: BatchItem, quality: StreamQuality?): String {
    val what = when (val probe = item.probe) {
        ProbeState.Probing, ProbeState.Idle -> stringResource(R.string.browser_video_checking)
        is ProbeState.Ready -> probe.result.totalBytes?.let { bytesText(it) } ?: stringResource(R.string.batch_size_unknown)
        is ProbeState.Stream -> listOfNotNull(
            stringResource(R.string.batch_stream),
            quality?.label?.takeIf { it.isNotBlank() },
            quality?.let(probe.info::shownBytes)?.let { stringResource(R.string.preview_about_size, bytesText(it)) },
        ).joinToString(" · ")
        is ProbeState.Torrent -> listOf(
            stringResource(R.string.torrent_kind),
            probe.meta?.let { bytesText(it.totalBytes) + " · " + pluralStringResource(R.plurals.torrent_file_count, it.files.size, it.files.size) }
                ?: stringResource(R.string.batch_torrent_later),
        ).joinToString(" · ")
        ProbeState.InvalidUrl -> stringResource(R.string.link_error_invalid)
        ProbeState.Unreachable -> stringResource(R.string.link_error_unreachable)
        is ProbeState.HttpError -> when (probe.code) {
            in ACCESS_ERRORS -> stringResource(R.string.link_error_access, probe.code)
            HTTP_NOT_FOUND -> stringResource(R.string.link_error_not_found)
            else -> stringResource(R.string.link_error_http, probe.code)
        }
        is ProbeState.StreamRefused -> stringResource(
            when (probe.reason) {
                StreamRefusal.LIVE -> R.string.link_error_stream_live
                StreamRefusal.PROTECTED -> R.string.link_error_stream_protected
                StreamRefusal.UNSUPPORTED -> R.string.link_error_stream_unsupported
            },
        )
    }
    return when {
        item.notAdded && item.usable -> stringResource(R.string.batch_not_added)
        item.torrentAlreadyAdded -> stringResource(R.string.batch_duplicate)
        item.duplicate -> stringResource(R.string.batch_duplicate) + " · " + what
        else -> what
    }
}

/** Between the parts of the sheet, over the gap between rows. */
private val BlockGap = Spacing.m

internal const val BATCH_SHEET_TAG = "batchSheet"
