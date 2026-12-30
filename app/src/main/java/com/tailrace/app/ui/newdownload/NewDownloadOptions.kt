package com.tailrace.app.ui.newdownload

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.engine.hash.HashInput
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.HashEditor
import com.tailrace.app.ui.components.TailraceFilterChip
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.util.folderPath

/**
 * Where the file goes, and everything else folded away under More options: the row says what is set,
 * so it only needs opening to change something.
 */
@Composable
internal fun Options(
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

internal val RowPadding = Spacing.m + Spacing.xs / 2
