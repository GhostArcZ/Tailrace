package com.tailrace.app.ui.details

import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.Canvas
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.R
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.components.DownloadBarHeight
import com.tailrace.app.ui.components.FittingButtonRow
import com.tailrace.app.ui.components.rememberHaptics
import androidx.compose.animation.togetherWith
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.components.DownloadWavyBar
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.InfoBanner
import com.tailrace.app.ui.components.MonoBox
import com.tailrace.app.ui.components.StatTile
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.durationText
import com.tailrace.app.ui.components.errorText
import com.tailrace.app.ui.components.shortStatus
import com.tailrace.app.ui.components.SpeedPanel
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.settings.seedGoalText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.util.Formatters

// A torrent's Details: progress with the swarm, its files, the torrent itself, and sharing.

/**
 * A torrent's state at the top of its Status tab: one card for every state, so its two buttons
 * never move. Down to them it is the same, whatever the torrent does: its figure (how far it is,
 * its size once finished, its share ratio while sharing) with what goes with it, what it is doing,
 * a bar, then the buttons, always the same size in the same place; only what they say follows the
 * state (Pause, Resume, Start now or Retry; Cancel or Delete), cross-fading. What comes and goes
 * (a note, a problem, the live speeds) is below them.
 */
@Composable
internal fun TorrentStatusCard(download: Download, onEvent: (DetailsEvent) -> Unit) {
    val torrent = download.torrent ?: return
    val status = download.status
    // Saving its files again after sharing (a moment) reads as finished.
    val finished = status == DownloadStatus.COMPLETED || (status == DownloadStatus.PUBLISHING && download.isFinishedTorrent)
    val sharing = status == DownloadStatus.SEEDING
    val moving = status == DownloadStatus.DOWNLOADING
    val progress = download.progress
    val ratio = download.shareRatio
    // No goal (or none to reach: "off", while it shares for a moment) reads as "until paused".
    val goal = torrent.seedGoal.ratio?.takeIf { it > 0f }
    TailraceCard {
        // Its figure, one line, and what goes with it.
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(
                when {
                    sharing -> Formatters.ratio(ratio)
                    finished -> bytesText(download.totalBytes ?: download.downloadedBytes)
                    else -> progress?.let { stringResource(R.string.percent, Formatters.percent(it)) } ?: bytesText(download.downloadedBytes)
                },
                style = MaterialTheme.typography.displayMediumEmphasized,
                color = if (sharing) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            Box(Modifier.weight(1f))
            Text(
                when {
                    sharing -> stringResource(R.string.torrent_uploaded, bytesText(torrent.uploadedBytes))
                    finished -> download.completedAt?.let { dateTimeText(it) }.orEmpty()
                    !torrent.hasMetadata -> stringResource(R.string.status_getting_metadata)
                    else -> download.totalBytes?.let { stringResource(R.string.bytes_of_total, bytesText(download.downloadedBytes), bytesText(it)) }.orEmpty()
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alignByBaseline(),
            )
        }
        // What it is doing; sharing, also until when.
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(if (finished) stringResource(R.string.finished) else shortStatus(download))
            Box(Modifier.weight(1f))
            if (sharing && torrent.seedGoal != com.tailrace.app.domain.model.SeedGoal.OFF) StatusPill(seedGoalText(torrent.seedGoal))
        }
        // The bar, in a room of the same height whichever it is.
        Box(Modifier.fillMaxWidth().height(DownloadBarHeight), contentAlignment = Alignment.Center) {
            when {
                sharing -> DownloadProgressBar(
                    progress = if (goal != null) ratio / goal else 1f,
                    color = MaterialTheme.colorScheme.tertiary,
                    trackColor = MaterialTheme.colorScheme.tertiaryContainer,
                )
                finished -> DownloadProgressBar(progress = 1f)
                else -> DownloadWavyBar(progress?.takeIf { torrent.hasMetadata }, moving, animate = LocalPageShown.current)
            }
        }
        TorrentStatusButtons(download, finished, sharing, onEvent)
        // Below the buttons: what comes and goes, so it never moves them.
        when {
            finished -> Text(
                stringResource(R.string.start_sharing_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            sharing -> {
                Text(
                    if (goal != null) {
                        stringResource(R.string.torrent_sharing_until, Formatters.ratio(goal), Formatters.ratio(ratio))
                    } else {
                        stringResource(R.string.torrent_sharing_always, Formatters.ratio(ratio))
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TileRow(
                    first = { StatTile(stringResource(R.string.stat_upload), speedText(torrent.uploadBytesPerSecond), it) },
                    second = { StatTile(stringResource(R.string.stat_peers), pluralStringResource(R.plurals.peers_value, torrent.seeds, torrent.peers, torrent.seeds), it) },
                )
            }
            else -> {
                if (status.isProblem) {
                    InfoBanner(icon = R.drawable.ic_error, text = errorText(download.error), colors = MaterialTheme.extendedColors.fail, detail = download.errorDetail)
                }
                if (moving) SpeedPanel(download.bytesPerSecond, download.recentSpeeds)
                TileRow(
                    first = {
                        // The speed is on its graph: the time left takes its place.
                        StatTile(
                            label = stringResource(if (moving) R.string.stat_time_left else R.string.stat_status),
                            value = if (moving) download.etaSeconds?.let { s -> durationText(s) } ?: "—" else shortStatus(download),
                            modifier = it,
                        )
                    },
                    second = { StatTile(stringResource(R.string.stat_upload), speedText(torrent.uploadBytesPerSecond), it) },
                )
                StatTile(
                    stringResource(R.string.stat_peers),
                    pluralStringResource(R.plurals.peers_value, torrent.seeds, torrent.peers, torrent.seeds),
                    Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** What a torrent's two buttons do now: the label, the icon and the event (null: not now, shown dimmed). */
private data class StatusAction(val label: Int, val icon: Int, val event: DetailsEvent?)

/**
 * The two buttons, two-thirds and one-third of the row, the same in every state: the first
 * pauses or resumes (or starts now, or tries again), the second cancels a download or deletes a
 * finished one. A state that takes no action for a moment (its files being saved or checked)
 * dims them rather than taking them away.
 */
@Composable
private fun TorrentStatusButtons(download: Download, finished: Boolean, sharing: Boolean, onEvent: (DetailsEvent) -> Unit) {
    val status = download.status
    val haptics = rememberHaptics()
    val busy = status == DownloadStatus.PUBLISHING || status == DownloadStatus.VERIFYING ||
        status == DownloadStatus.PROCESSING || status == DownloadStatus.QUARANTINED
    val primary = when {
        finished -> StatusAction(R.string.resume, R.drawable.ic_play_arrow, DetailsEvent.StartSharing.takeIf { status == DownloadStatus.COMPLETED })
        sharing -> StatusAction(R.string.pause, R.drawable.ic_pause, DetailsEvent.StopSharing)
        status == DownloadStatus.PAUSED -> StatusAction(R.string.resume, R.drawable.ic_play_arrow, DetailsEvent.Resume)
        status == DownloadStatus.SCHEDULED -> StatusAction(R.string.start_now, R.drawable.ic_play_arrow, DetailsEvent.Resume)
        status == DownloadStatus.FAILED -> StatusAction(R.string.action_retry, R.drawable.ic_refresh, DetailsEvent.Retry)
        busy -> StatusAction(R.string.pause, R.drawable.ic_pause, null)
        else -> StatusAction(R.string.pause, R.drawable.ic_pause, DetailsEvent.Pause)
    }
    val secondary = if (finished || sharing) {
        StatusAction(R.string.action_delete, R.drawable.ic_delete, DetailsEvent.Delete)
    } else {
        StatusAction(R.string.action_cancel, R.drawable.ic_close, DetailsEvent.Cancel.takeIf { status.canCancel })
    }
    FittingButtonRow(weights = listOf(2f, 1f), spacing = Spacing.s) {
        Button(
            onClick = {
                when (primary.event) {
                    DetailsEvent.Pause, DetailsEvent.StopSharing -> haptics.paused()
                    DetailsEvent.Resume, DetailsEvent.StartSharing -> haptics.resumed()
                    else -> Unit
                }
                primary.event?.let(onEvent)
            },
            enabled = primary.event != null,
            modifier = Modifier.heightIn(min = Dimens.BigButton),
        ) {
            ButtonContent(primary, MaterialTheme.typography.titleMediumEmphasized)
        }
        Button(
            onClick = { secondary.event?.let(onEvent) },
            enabled = secondary.event != null,
            modifier = Modifier.heightIn(min = Dimens.BigButton),
            shape = ShapeTokens.CancelButton,
            // Red is for deleting; Cancel looks as it does for a file.
            colors = if (secondary.event == DetailsEvent.Delete) {
                ButtonDefaults.buttonColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
            } else {
                ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface)
            },
            // A third of the row is narrow: tighter padding keeps "Cancel" and "Delete" whole.
            contentPadding = PaddingValues(horizontal = Spacing.m),
        ) {
            ButtonContent(secondary, MaterialTheme.typography.titleMediumEmphasized)
        }
    }
}

/** A button's icon and label, cross-fading when they change (the button itself stays put). */
@Composable
private fun ButtonContent(action: StatusAction, style: androidx.compose.ui.text.TextStyle) {
    val fadeInSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val fadeOutSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    androidx.compose.animation.AnimatedContent(
        targetState = action.label to action.icon,
        transitionSpec = { fadeIn(fadeInSpec) togetherWith fadeOut(fadeOutSpec) },
        contentAlignment = Alignment.Center,
        label = "statusButton",
    ) { (label, icon) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
            Text(stringResource(label), style = style, modifier = Modifier.padding(start = Spacing.s), maxLines = 1, softWrap = false)
        }
    }
}

/**
 * Every piece of the torrent in order, as a grid of small cells (a cell is one piece, or a run of
 * them on a big torrent): filled when in, tinted by how much of it is, empty when still to come.
 * The last card of the screen: good to see, never what one looks for first.
 */
@Composable
internal fun PiecesMapCard(download: Download) {
    val torrent = download.torrent ?: return
    if (!torrent.hasMetadata || torrent.pieceCount == 0 || torrent.pieceBuckets.isEmpty()) return
    val done = MaterialTheme.colorScheme.primary
    val missing = MaterialTheme.colorScheme.secondaryContainer
    val summary = stringResource(
        R.string.torrent_pieces_summary,
        numberText(torrent.piecesDone),
        numberText(torrent.pieceCount),
        bytesText(torrent.pieceSize),
    )
    TailraceCard {
        CardHeader(icon = R.drawable.ic_grid_view, title = stringResource(R.string.torrent_pieces_title)) {
            StatusPill(stringResource(R.string.percent, Formatters.percent(torrent.piecesDone.toFloat() / torrent.pieceCount)))
        }
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        PiecesGrid(
            buckets = torrent.pieceBuckets,
            done = done,
            missing = missing,
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = summary },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.l), verticalAlignment = Alignment.CenterVertically) {
            Legend(done, stringResource(R.string.torrent_pieces_have))
            Legend(lerp(missing, done, 0.45f), stringResource(R.string.torrent_pieces_partly))
            Legend(missing, stringResource(R.string.torrent_pieces_missing))
        }
    }
}

/** [buckets] row by row, [MAP_COLUMNS] to a row, square cells with a small gap and round corners. */
@Composable
private fun PiecesGrid(buckets: List<Float>, done: Color, missing: Color, modifier: Modifier = Modifier) {
    if (buckets.isEmpty()) return
    val columns = MAP_COLUMNS
    val rows = (buckets.size + columns - 1) / columns
    BoxWithConstraints(modifier) {
        val gap = MapGap
        val cell = ((maxWidth - gap * (columns - 1)) / columns).coerceAtMost(MaxCellSize)
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(cell * rows + gap * (rows - 1)),
        ) {
            val c = cell.toPx()
            val g = gap.toPx()
            val radius = CornerRadius(c * 0.3f)
            buckets.forEachIndexed { i, fraction ->
                val x = (i % columns) * (c + g)
                val y = (i / columns) * (c + g)
                val color = when {
                    fraction >= 0.999f -> done
                    fraction <= 0f -> missing
                    else -> lerp(missing, done, 0.25f + 0.5f * fraction)
                }
                drawRoundRect(color = color, topLeft = Offset(x, y), size = Size(c, c), cornerRadius = radius)
            }
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2)) {
        Box(
            Modifier
                .size(LegendSize)
                .background(color, ShapeTokens.Inset),
        )
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val MAP_COLUMNS = 20
private val MapGap = 3.dp
private val MaxCellSize = 18.dp
private val LegendSize = 12.dp

@Composable
internal fun TileRow(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    // Same height for both tiles when one wraps.
    Row(modifier = Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        first(
            Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
        second(
            Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
    }
}

/**
 * The torrent itself: its info-hash (long press copies), its trackers, in-order downloading, and
 * its magnet link to share.
 */
@Composable
internal fun TorrentInfoCard(
    download: Download,
    onCopy: (String) -> Unit,
    onCopyMagnet: (String) -> Unit,
    onSequential: (Boolean) -> Unit,
    onFirstLast: (Boolean) -> Unit = {},
    onRecheck: () -> Unit = {},
    /** The order switches here (false: they are in the Options card of the Info tab). */
    showOrder: Boolean = true,
) {
    val torrent = download.torrent ?: return
    TailraceCard {
        CardHeader(icon = R.drawable.ic_torrent, title = stringResource(R.string.torrent_card_title)) {
            if (torrent.trackers > 0) StatusPill(pluralStringResource(R.plurals.torrent_trackers, torrent.trackers, torrent.trackers))
        }
        Text(stringResource(R.string.torrent_info_hash), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MonoBox(torrent.infoHash, onCopy = { onCopy(torrent.infoHash) }, copyLabel = stringResource(R.string.action_copy))
        val finished = download.status == DownloadStatus.COMPLETED || download.status == DownloadStatus.SEEDING
        AnimatedVisibility(visible = showOrder && !finished, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column {
                OrderSwitch(
                    icon = R.drawable.ic_reorder,
                    title = stringResource(R.string.torrent_sequential),
                    body = stringResource(R.string.torrent_sequential_body),
                    checked = torrent.sequential,
                    onChange = onSequential,
                )
                OrderSwitch(
                    icon = R.drawable.ic_first_last,
                    title = stringResource(R.string.torrent_first_last),
                    body = stringResource(R.string.torrent_first_last_body),
                    checked = torrent.firstLastFirst,
                    onChange = onFirstLast,
                )
            }
        }
        // Checking re-reads every piece on disk against the torrent's hashes; whatever is damaged
        // or missing is fetched again. Not while it is already checking, or before it has a file list.
        // One copied into a picked folder is copied back to app storage for it (libtorrent reads only there).
        val canRecheck = torrent.hasMetadata && torrent.checking == null
        com.tailrace.app.ui.components.FittingButtonRow(weights = listOf(1f, 1f), spacing = Spacing.s) {
            FilledTonalButton(
                onClick = { torrent.magnet?.let(onCopyMagnet) },
                enabled = torrent.magnet != null,
                modifier = Modifier.heightIn(min = Dimens.TonalButton),
                contentPadding = PaddingValues(horizontal = Spacing.m),
            ) {
                Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(stringResource(R.string.torrent_copy_magnet_short), style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.padding(start = Spacing.s), maxLines = 1)
            }
            FilledTonalButton(
                onClick = onRecheck,
                enabled = canRecheck,
                modifier = Modifier.heightIn(min = Dimens.TonalButton),
                contentPadding = PaddingValues(horizontal = Spacing.m),
            ) {
                Icon(painterResource(R.drawable.ic_verified_user), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(stringResource(R.string.torrent_recheck), style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.padding(start = Spacing.s), maxLines = 1)
            }
        }
        torrent.checking?.let { done ->
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(stringResource(R.string.torrent_checking, Formatters.percent(done)), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DownloadProgressBar(progress = done)
            }
        }
    }
}

/** A switch for the order pieces come in, as a row of the Torrent card. */
@Composable
private fun OrderSwitch(icon: Int, title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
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

