package com.tailrace.app.ui.details

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.components.DownloadWavyBar
import com.tailrace.app.ui.components.FileTile
import com.tailrace.app.ui.components.FittingButtonRow
import com.tailrace.app.ui.components.InfoBanner
import com.tailrace.app.ui.components.SpeedPanel
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.amountText
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.components.durationText
import com.tailrace.app.ui.components.errorText
import com.tailrace.app.ui.components.rememberHaptics
import com.tailrace.app.ui.components.shortStatus
import com.tailrace.app.ui.components.thumbnail
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.util.Formatters

/** The file's name, kind and size in one row: the progress below is the main thing. */
@Composable
internal fun DetailsHero(download: Download, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
        FileTile(download.category, download.thumbnail(), size = Dimens.CategoryTileLarge, iconSize = Dimens.IconLarge)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
            SelectionContainer {
                Text(
                    download.fileName,
                    style = MaterialTheme.typography.titleMediumEmphasized.copy(lineBreak = LineBreak.Heading),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            val torrent = download.torrent
            val size = download.totalBytes?.let { bytesText(it) }
            val parts = if (torrent != null) {
                val files = torrent.files.size.takeIf { torrent.hasMetadata && it > 0 }
                listOfNotNull(stringResource(R.string.torrent_kind), size, files?.let { pluralStringResource(R.plurals.torrent_file_count, it, it) })
            } else {
                listOfNotNull(size, download.host)
            }
            Text(
                // Each kept together (first-strong isolates), so a right-to-left line doesn't mix a number with the site after it.
                parts.joinToString(" · ") { "\u2068$it\u2069" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ProgressCard(download: Download) {
    // While the finished file is checked, the card shows the check's progress.
    val verifying = download.status == DownloadStatus.VERIFYING
    val processing = download.status == DownloadStatus.PROCESSING
    val progress = if (verifying) download.hashProgress ?: 0f else if (processing) null else download.progress
    val percent = progress?.let { Formatters.percent(it) }
    val percentLabel = percent?.let { pluralStringResource(R.plurals.percent_downloaded, it, it) }
    val transferring = download.status == DownloadStatus.DOWNLOADING
    TailraceCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Text(
                percent?.let { stringResource(R.string.percent, it) } ?: bytesText(download.downloadedBytes),
                style = MaterialTheme.typography.displayLargeEmphasized,
                color = MaterialTheme.colorScheme.primary,
            )
            // The time left while bytes are moving; otherwise what the download is doing instead.
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text(
                    download.etaSeconds?.takeIf { transferring }?.let { stringResource(R.string.details_time_left, durationText(it)) } ?: shortStatus(download),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    textAlign = TextAlign.End,
                )
                if (download.totalBytes != null) {
                    Text(
                        amountText(download),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        DownloadWavyBar(
            progress = progress,
            moving = download.status == DownloadStatus.DOWNLOADING,
            modifier = Modifier.semantics { percentLabel?.let { contentDescription = it } },
        )
        if (download.status.isProblem) {
            InfoBanner(
                icon = R.drawable.ic_error,
                text = errorText(download.error),
                colors = MaterialTheme.extendedColors.fail,
                detail = download.errorDetail,
            )
        }
        if (transferring) SpeedPanel(download.bytesPerSecond, download.recentSpeeds)
    }
}

@Composable
internal fun FinishedCard(download: Download, onOpen: () -> Unit, onShareFile: () -> Unit, onDelete: () -> Unit) {
    TailraceCard {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(
                bytesText(download.totalBytes ?: download.downloadedBytes),
                style = MaterialTheme.typography.displaySmallEmphasized,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.alignByBaseline(),
            )
            Box(Modifier.weight(1f))
            download.completedAt?.let {
                Text(
                    dateTimeText(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        StatusPill(stringResource(R.string.finished))
        FittingButtonRow(weights = listOf(2f, 1f), spacing = Spacing.s) {
            Button(
                onClick = onOpen,
                modifier = Modifier.heightIn(min = Dimens.MainButton),
            ) {
                Icon(painterResource(R.drawable.ic_open_in_new), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    stringResource(R.string.action_open),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(start = Spacing.s),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            // The share button here only repeated the one in the toolbar; this is where Delete belongs.
            Button(
                onClick = onDelete,
                modifier = Modifier.heightIn(min = Dimens.MainButton),
                shape = ShapeTokens.CancelButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                contentPadding = PaddingValues(horizontal = Spacing.m),
            ) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    stringResource(R.string.action_delete),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(start = Spacing.s),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        if (download.fileLocation != null) {
            FilledTonalButton(
                onClick = onShareFile,
                modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.TonalButton),
            ) {
                Icon(painterResource(R.drawable.ic_share), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    stringResource(R.string.action_share_file),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    modifier = Modifier.padding(start = Spacing.s),
                )
            }
        }
    }
}

@Composable
internal fun Actions(download: Download, onEvent: (DetailsEvent) -> Unit) {
    // Pause and Cancel make no sense once the transfer is over.
    if (!download.status.canCancel) return
    val haptics = rememberHaptics()
    FittingButtonRow(weights = listOf(2f, 1f), spacing = Spacing.s) {
        val primary = when (download.status) {
            DownloadStatus.PAUSED -> Triple(R.string.resume, R.drawable.ic_play_arrow, DetailsEvent.Resume)
            DownloadStatus.SCHEDULED -> Triple(R.string.start_now, R.drawable.ic_play_arrow, DetailsEvent.Resume)
            DownloadStatus.FAILED -> Triple(R.string.action_retry, R.drawable.ic_refresh, DetailsEvent.Retry)
            else -> Triple(R.string.pause, R.drawable.ic_pause, DetailsEvent.Pause)
        }
        Button(
            onClick = {
                when (primary.third) {
                    DetailsEvent.Pause -> haptics.paused()
                    DetailsEvent.Resume -> haptics.resumed()
                    else -> Unit
                }
                onEvent(primary.third)
            },
            modifier = Modifier.heightIn(min = Dimens.BigButton),
        ) {
            AnimatedContent(targetState = primary.first to primary.second, label = "primaryAction") { (text, icon) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(icon), contentDescription = null)
                    Text(
                        stringResource(text),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.padding(start = Spacing.s + Spacing.xs / 2),
                    )
                }
            }
        }
        Button(
            onClick = { onEvent(DetailsEvent.Cancel) },
            modifier = Modifier.heightIn(min = Dimens.BigButton),
            shape = ShapeTokens.CancelButton,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
            // A third of the row is narrow: tighter padding keeps "Cancel" whole.
            contentPadding = PaddingValues(horizontal = Spacing.m),
        ) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
            Text(
                stringResource(R.string.action_cancel),
                style = MaterialTheme.typography.titleMediumEmphasized,
                modifier = Modifier.padding(start = Spacing.xs + Spacing.xs / 2),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
