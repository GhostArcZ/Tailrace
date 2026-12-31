package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.TorrentLive
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.FittingButtonRow
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.settings.seedGoalText
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition

@Composable
internal fun InfoTab(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit, actions: TorrentTabActions) {
    val torrent = download.torrent ?: return
    TorrentInfoCard(
        download = download,
        onCopy = { actions.onCopy(it, R.string.hash_copied) },
        onCopyMagnet = { actions.onCopy(it, R.string.torrent_magnet_copied) },
        onRecheck = { onEvent(DetailsEvent.Recheck) },
        onSequential = { onEvent(DetailsEvent.Sequential(it)) },
        onFirstLast = { onEvent(DetailsEvent.FirstLastFirst(it)) },
        showOrder = false,
    )
    OptionsCard(download, live, onEvent, actions)
    // What the torrent file says of itself, and where it is.
    val rows = buildList<Pair<Int, String>> {
        add(R.string.torrent_info_name to download.fileName)
        download.totalBytes?.let { add(R.string.torrent_info_size to bytesText(it)) }
        if (torrent.hasMetadata) add(R.string.torrent_info_files to numberText(torrent.files.size))
        if (torrent.pieceCount > 0) add(R.string.torrent_pieces to "${numberText(torrent.pieceCount)} × ${bytesText(torrent.pieceSize)}")
        live?.createdBy?.takeIf { it.isNotBlank() }?.let { add(R.string.torrent_info_created_by to it) }
        live?.createdAt?.let { add(R.string.torrent_info_created_on to dateTimeText(it)) }
        live?.comment?.takeIf { it.isNotBlank() }?.let { add(R.string.torrent_info_comment to it) }
        if (live?.isPrivate == true) add(R.string.torrent_info_private to stringResource(R.string.yes))
    }
    val placeRows = buildList<Pair<Int, String>> {
        add(R.string.saved_to to folderText(live?.savePath ?: download.savedTo))
        add(R.string.torrent_info_added to dateTimeText(download.createdAt))
        download.completedAt?.let { add(R.string.torrent_info_finished to dateTimeText(it)) }
    }
    InfoGroup(rows)
    InfoGroup(placeRows)
}

@Composable
private fun InfoGroup(rows: List<Pair<Int, String>>) {
    if (rows.isEmpty()) return
    GroupedColumn {
        rows.forEachIndexed { i, (label, value) -> InfoRow(groupPosition(i, rows.size), stringResource(label), value) }
    }
}

/** This torrent's own settings: order, limits, how long it shares, and moving or saving it. */
@Composable
private fun OptionsCard(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit, actions: TorrentTabActions) {
    val torrent = download.torrent ?: return
    val finished = download.status == DownloadStatus.COMPLETED || download.status == DownloadStatus.SEEDING
    TailraceCard {
        CardHeader(icon = R.drawable.ic_tune, title = stringResource(R.string.torrent_options))
        if (!finished) {
            OptionSwitch(R.drawable.ic_reorder, stringResource(R.string.torrent_sequential), stringResource(R.string.torrent_sequential_body), torrent.sequential) {
                onEvent(DetailsEvent.Sequential(it))
            }
            OptionSwitch(R.drawable.ic_first_last, stringResource(R.string.torrent_first_last), stringResource(R.string.torrent_first_last_body), torrent.firstLastFirst) {
                onEvent(DetailsEvent.FirstLastFirst(it))
            }
        }
        InsetColumn {
            LimitRow(GroupPosition.First, R.drawable.ic_download, stringResource(R.string.torrent_download_limit), download.speedLimit, actions.onDownloadLimit)
            LimitRow(GroupPosition.Middle, R.drawable.ic_upload, stringResource(R.string.torrent_upload_limit), live?.uploadLimit ?: 0, actions.onUploadLimit)
            SeedGoalRow(GroupPosition.Last, live?.seedGoal) { onEvent(DetailsEvent.SeedGoalChanged(it)) }
        }
        FittingButtonRow(weights = listOf(1f, 1f), spacing = Spacing.s) {
            TonalAction(R.drawable.ic_folder_open, stringResource(R.string.torrent_move), enabled = torrent.hasMetadata, onClick = actions.onMove)
            TonalAction(R.drawable.ic_description, stringResource(R.string.torrent_save_file), enabled = torrent.hasMetadata, onClick = actions.onSaveTorrent)
        }
        torrent.magnet?.let { magnet ->
            TonalAction(R.drawable.ic_share, stringResource(R.string.torrent_share_magnet), modifier = Modifier.fillMaxWidth()) { actions.onShareMagnet(magnet) }
        }
    }
}

@Composable
internal fun OptionSwitch(icon: Int, title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        CheckSwitch(checked = checked, onCheckedChange = null)
    }
}

/** How long this torrent shares once finished: as Settings says, or its own; picked from a menu. */
@Composable
private fun SeedGoalRow(position: GroupPosition, goal: SeedGoal?, onPick: (SeedGoal?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        InsetItem(position = position, onClick = { menu = true }) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.l),
            ) {
                Icon(painterResource(R.drawable.ic_swap_vert), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.torrent_own_seed_goal), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(
                    if (goal == null) stringResource(R.string.seed_default) else seedGoalText(goal),
                    style = MaterialTheme.typography.bodyMediumEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            (listOf<SeedGoal?>(null) + SeedGoal.entries).forEach { option ->
                DropdownMenuItem(
                    text = { Text(if (option == null) stringResource(R.string.seed_default_long) else seedGoalText(option)) },
                    trailingIcon = { if (option == goal) Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
                    onClick = {
                        menu = false
                        onPick(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun LimitRow(position: GroupPosition, icon: Int, label: String, bytesPerSecond: Long, onClick: () -> Unit) {
    InsetItem(position = position, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                if (bytesPerSecond > 0) speedText(bytesPerSecond) else stringResource(R.string.upload_limit_none),
                style = MaterialTheme.typography.bodyMediumEmphasized,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
