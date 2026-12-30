package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.TorrentLive
import com.tailrace.app.domain.model.TorrentTracker
import com.tailrace.app.domain.model.TrackerState
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.FittingButtonRow
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.durationText
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition

@Composable
internal fun TrackersTab(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit, actions: TorrentTabActions) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val trackers = live?.trackers.orEmpty()
    TailraceCard {
        CardHeader(icon = R.drawable.ic_lan, title = stringResource(R.string.torrent_peer_sources))
        InsetColumn {
            SourceRow(GroupPosition.First, "DHT", stringResource(R.string.torrent_source_dht), live?.dht == true, live?.isPrivate == true)
            SourceRow(GroupPosition.Middle, "PeX", stringResource(R.string.torrent_source_pex), live?.pex == true, live?.isPrivate == true)
            SourceRow(GroupPosition.Last, "LSD", stringResource(R.string.torrent_source_lsd), live?.lsd == true, live?.isPrivate == true)
        }
    }
    TailraceCard {
        CardHeader(icon = R.drawable.ic_torrent, title = stringResource(R.string.torrent_trackers_title)) {
            StatusPill(pluralStringResource(R.plurals.torrent_trackers, trackers.size, trackers.size))
        }
        if (trackers.isEmpty()) {
            Text(stringResource(R.string.torrent_no_trackers), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            InsetColumn {
                trackers.forEachIndexed { i, tracker ->
                    TrackerRow(
                        tracker = tracker,
                        position = groupPosition(i, trackers.size),
                        onCopy = { actions.onCopy(tracker.url, R.string.link_copied) },
                        onEdit = { editing = tracker.url },
                        onRemove = { onEvent(DetailsEvent.RemoveTracker(tracker.url)) },
                    )
                }
            }
        }
        FittingButtonRow(weights = listOf(1f, 1f), spacing = Spacing.s) {
            TonalAction(R.drawable.ic_add, stringResource(R.string.torrent_add_trackers)) { adding = true }
            TonalAction(R.drawable.ic_refresh, stringResource(R.string.torrent_reannounce), enabled = live?.running == true) { onEvent(DetailsEvent.Reannounce) }
        }
    }
    if (adding) {
        TextInputDialog(
            title = stringResource(R.string.torrent_add_trackers),
            label = stringResource(R.string.torrent_trackers_field),
            hint = stringResource(R.string.torrent_trackers_hint),
            initial = "",
            singleLine = false,
            confirm = stringResource(R.string.action_add),
            onConfirm = { text ->
                adding = false
                onEvent(DetailsEvent.AddTrackers(text.lines().map { it.trim() }.filter { it.isNotEmpty() }))
            },
            onDismiss = { adding = false },
        )
    }
    editing?.let { old ->
        TextInputDialog(
            title = stringResource(R.string.torrent_edit_tracker),
            label = stringResource(R.string.torrent_tracker_field),
            initial = old,
            confirm = stringResource(R.string.action_save),
            onConfirm = { text ->
                editing = null
                if (text.isNotBlank() && text.trim() != old) onEvent(DetailsEvent.RemoveTracker(old, replacement = text.trim()))
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun SourceRow(position: GroupPosition, name: String, body: String, on: Boolean, private: Boolean) {
    InsetItem(position = position) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyLargeEmphasized)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StatusPill(
                stringResource(
                    when {
                        private -> R.string.torrent_source_private
                        on -> R.string.torrent_source_on
                        else -> R.string.torrent_source_off
                    },
                ),
            )
        }
    }
}

@Composable
private fun TrackerRow(tracker: TorrentTracker, position: GroupPosition, onCopy: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        InsetItem(position = position, onClick = { menu = true }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    tracker.url,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                val (stateText, color) = when (tracker.state) {
                    TrackerState.WORKING -> stringResource(R.string.tracker_working) to MaterialTheme.extendedColors.pass.onContainer
                    TrackerState.UPDATING -> stringResource(R.string.tracker_updating) to MaterialTheme.colorScheme.onSurfaceVariant
                    TrackerState.ERROR -> (tracker.message?.takeIf { it.isNotBlank() } ?: stringResource(R.string.tracker_error)) to MaterialTheme.colorScheme.error
                    TrackerState.NOT_CONTACTED -> stringResource(R.string.tracker_not_contacted) to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(stateText, style = MaterialTheme.typography.bodySmallEmphasized, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val counts = buildList {
                    tracker.seeds?.let { add(pluralStringResource(R.plurals.tracker_seeds, it, it)) }
                    tracker.leechers?.let { add(pluralStringResource(R.plurals.tracker_leechers, it, it)) }
                    tracker.downloaded?.let { add(pluralStringResource(R.plurals.tracker_downloaded, it, it)) }
                    tracker.nextAnnounceSeconds?.takeIf { it > 0 && tracker.state != TrackerState.UPDATING }?.let { add(stringResource(R.string.tracker_next, durationText(it))) }
                    add(stringResource(R.string.tracker_tier, tracker.tier + 1))
                }
                Text(counts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_link_copy)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null) },
                onClick = { menu = false; onCopy() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.torrent_edit_tracker)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
                onClick = { menu = false; onEdit() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.torrent_remove_tracker)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}
