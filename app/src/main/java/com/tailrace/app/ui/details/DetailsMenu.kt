package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus

@Composable
internal fun OverflowMenu(
    download: Download,
    onCopyLink: () -> Unit,
    onOpenFolder: () -> Unit,
    onSpeedLimit: () -> Unit,
    onStartNext: () -> Unit,
    onRecheck: () -> Unit = {},
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (!download.isPageMade) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.copy_link)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null) },
                    onClick = {
                        open = false
                        onCopyLink()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.open_folder)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_folder_open), contentDescription = null) },
                enabled = download.fileLocation != null,
                onClick = {
                    open = false
                    onOpenFolder()
                },
            )
            // Waiting its turn: it can go first.
            if (download.status == DownloadStatus.QUEUED || download.status.isWaitingForCondition) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.queue_start_next)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_skip_next), contentDescription = null) },
                    onClick = {
                        open = false
                        onStartNext()
                    },
                )
            }
            // Only while there is something left to download.
            if (download.status != DownloadStatus.COMPLETED) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.speed_limit_this)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_speed), contentDescription = null) },
                    onClick = {
                        open = false
                        onSpeedLimit()
                    },
                )
            }
            // A torrent's files checked against its hashes again (what is damaged is fetched again).
            if (download.torrent?.hasMetadata == true && download.torrent.checking == null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.torrent_recheck)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_verified_user), contentDescription = null) },
                    onClick = {
                        open = false
                        onRecheck()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_delete)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
                onClick = {
                    open = false
                    onDelete()
                },
            )
        }
    }
}
