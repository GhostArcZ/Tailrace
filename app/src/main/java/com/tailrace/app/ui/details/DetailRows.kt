package com.tailrace.app.ui.details

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.SegmentedConnectionBar
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.newdownload.OptionRow
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing

/** What there is to know and change besides the progress: a row each, opened with a tap. */
@Composable
internal fun DetailRows(
    download: Download,
    onEvent: (DetailsEvent) -> Unit,
    onCopyLink: (String) -> Unit,
    onOpenFolder: () -> Unit,
    onCopyHash: (String) -> Unit,
    onPasteHash: () -> Unit,
) {
    val finished = download.status == DownloadStatus.COMPLETED
    GroupedColumn {
        DetailRow(
            position = GroupPosition.First,
            icon = if (download.isPageMade) R.drawable.ic_public else R.drawable.ic_link,
            title = stringResource(R.string.details_link),
            summary = when {
                download.isPageMade -> stringResource(R.string.details_page_made)
                finished -> download.host
                else -> "${download.host} · ${stringResource(if (download.resumable) R.string.details_can_resume else R.string.details_cannot_resume)}"
            },
        ) { SourceLink(download, onChangeLink = { onEvent(DetailsEvent.OpenChangeLink) }, onCopyLink = onCopyLink) }
        GroupedItem(GroupPosition.Middle, onClick = onOpenFolder.takeIf { download.fileLocation != null }) {
            OptionRow(R.drawable.ic_folder) {
                RowText(stringResource(R.string.saved_to), folderText(download.savedTo), Modifier.weight(1f))
                if (download.fileLocation != null) {
                    Icon(painterResource(R.drawable.ic_open_in_new), stringResource(R.string.open_folder), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        // A stream is put together from many pieces: there is no published checksum to compare it with.
        if (!download.isStream) {
            val hash = download.hashCheck ?: HashCheck()
            val mismatch = hash.state == VerifyState.MISMATCH
            DetailRow(
                position = GroupPosition.Middle,
                icon = R.drawable.ic_verified_user,
                title = stringResource(R.string.details_check),
                summary = when {
                    mismatch -> stringResource(R.string.mismatch_title)
                    hash.state == VerifyState.VERIFIED -> stringResource(R.string.verified)
                    hash.state == VerifyState.VERIFYING -> stringResource(R.string.status_short_verifying)
                    !hash.expected.isNullOrBlank() -> stringResource(R.string.details_check_added, hash.algorithm.label)
                    hash.computed != null -> stringResource(R.string.details_check_done, hash.algorithm.label)
                    else -> stringResource(R.string.details_check_none)
                },
                problem = mismatch,
                // What went wrong, and what to do about it, is never behind a tap.
                startsOpen = mismatch,
            ) { VerifyFile(download, onEvent, onCopyHash, onPasteHash) }
        }
        val started = stringResource(R.string.details_started, dateTimeText(download.startedAt ?: download.createdAt))
        if (finished) {
            GroupedItem(GroupPosition.Last) {
                OptionRow(R.drawable.ic_schedule) {
                    RowText(stringResource(R.string.started), dateTimeText(download.startedAt ?: download.createdAt), Modifier.weight(1f))
                }
            }
        } else {
            DetailRow(
                position = GroupPosition.Last,
                icon = R.drawable.ic_lan,
                title = stringResource(R.string.connections),
                summary = listOfNotNull(
                    stringResource(R.string.summary_at_once, numberText(download.connections)),
                    started,
                    if (download.speedLimit > 0) stringResource(R.string.settings_speed_limit) + " " + speedText(download.speedLimit) else null,
                ).joinToString(" · "),
                // Before it starts there are no connections to look at.
                expandable = download.segments.isNotEmpty(),
            ) { SegmentedConnectionBar(download.segments) }
        }
    }
}

/** A row with a title and what is so now, that opens downwards for the rest. */
@Composable
private fun DetailRow(
    position: GroupPosition,
    icon: Int,
    title: String,
    summary: String,
    problem: Boolean = false,
    startsOpen: Boolean = false,
    expandable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Starts over when it becomes a problem while the screen is open, so it opens then too.
    var opened by rememberSaveable(startsOpen) { mutableStateOf(startsOpen) }
    val open = opened && expandable
    GroupedItem(position) {
        Column {
            val stateText = stringResource(if (open) R.string.more_options_shown else R.string.more_options_hidden)
            OptionRow(
                icon,
                modifier = if (expandable) {
                    Modifier.clickable(role = Role.Button) { opened = !opened }.semantics { stateDescription = stateText }
                } else {
                    Modifier
                },
            ) {
                RowText(title, summary, Modifier.weight(1f), if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (expandable) {
                    Icon(
                        painterResource(if (open) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            AnimatedVisibility(visible = open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun RowText(title: String, summary: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(summary, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Composable
internal fun InfoRow(position: GroupPosition, label: String, value: String) {
    GroupedItem(position = position) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.l, vertical = Spacing.m + Spacing.xs / 2)
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                style = MaterialTheme.typography.bodyMediumEmphasized,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
