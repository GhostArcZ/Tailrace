package com.tailrace.app.ui.downloads

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.FileTile
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.PauseResumeButton
import com.tailrace.app.ui.components.RetryButton
import com.tailrace.app.ui.components.RowText
import com.tailrace.app.ui.components.rememberHaptics
import com.tailrace.app.ui.components.rowText
import com.tailrace.app.ui.components.thumbnail
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.shape
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.launch

@Composable
internal fun DownloadItem(
    download: Download,
    /** What a time is told from. Handed in, so a row that stays the same changes at midnight. */
    today: LocalDate,
    position: GroupPosition,
    onEvent: (DownloadsEvent) -> Unit,
    onOpen: () -> Unit,
    onOpenFile: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    /** Null when not selecting. */
    checked: Boolean? = null,
    /** Present for queued rows when two or more downloads wait in the queue. */
    queueIds: List<Long> = emptyList(),
) {
    // Deliberately not saved: the list keeps saved state per download id, and a row that was swiped
    // must never come back already swiped away.
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val dismissState = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    val deleteLabel = stringResource(R.string.action_delete)
    val scope = rememberCoroutineScope()
    val selectLabel = stringResource(R.string.action_select)
    val moveUpLabel = stringResource(R.string.queue_move_up)
    val moveDownLabel = stringResource(R.string.queue_move_down)
    var rowHeight by remember { mutableIntStateOf(0) }
    val queueIndex = if (checked == null && queueIds.size >= 2) queueIds.indexOf(download.id) else -1
    SwipeToDismissBox(
        state = dismissState,
        // No swiping rows away while choosing several.
        gesturesEnabled = checked == null,
        // Swiping and long press aren't available to every input method: offer them as actions.
        modifier = modifier.onSizeChanged { rowHeight = it.height }.semantics {
            if (checked == null) {
                customActions = buildList {
                    if (queueIndex > 0) {
                        add(CustomAccessibilityAction(moveUpLabel) {
                            reorderIds(queueIds, download.id, -1)?.let { onEvent(DownloadsEvent.Reorder(it)) }
                            true
                        })
                    }
                    if (queueIndex in 0 until queueIds.lastIndex) {
                        add(CustomAccessibilityAction(moveDownLabel) {
                            reorderIds(queueIds, download.id, 1)?.let { onEvent(DownloadsEvent.Reorder(it)) }
                            true
                        })
                    }
                    add(CustomAccessibilityAction(deleteLabel) {
                        onEvent(DownloadsEvent.RequestDelete(download.id))
                        true
                    })
                    add(CustomAccessibilityAction(selectLabel) {
                        onEvent(DownloadsEvent.StartSelection(download.id))
                        true
                    })
                }
            }
        },
        backgroundContent = {
            val toEnd = dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            // Only while it is swiped: under a row at rest its edge shone through as a thin red line.
            if (dismissState.dismissDirection != SwipeToDismissBoxValue.Settled) Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.errorContainer, position.shape())
                    .padding(horizontal = Spacing.xxl),
                contentAlignment = if (toEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Icon(
                    painterResource(R.drawable.ic_delete),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        },
        // Swiping asks what to delete; the row springs back and stays until the answer is Delete.
        onDismiss = {
            onEvent(DownloadsEvent.RequestDelete(download.id))
            scope.launch { dismissState.reset() }
        },
    ) {
        DownloadRow(
            download = download,
            today = today,
            position = position,
            onEvent = onEvent,
            onOpen = onOpen,
            onOpenFile = onOpenFile,
            selected = selected,
            checked = checked,
            queueIds = if (queueIndex >= 0) queueIds else emptyList(),
            rowHeight = { rowHeight },
        )
    }
}

@Composable
private fun DownloadRow(
    download: Download,
    today: LocalDate,
    position: GroupPosition,
    onEvent: (DownloadsEvent) -> Unit,
    onOpen: () -> Unit,
    onOpenFile: () -> Unit,
    selected: Boolean,
    checked: Boolean?,
    queueIds: List<Long> = emptyList(),
    /** The row's height in pixels, once laid out. */
    rowHeight: () -> Int = { 0 },
) {
    val status = download.status
    val scheme = MaterialTheme.colorScheme
    GroupedItem(
        position = position,
        // While selecting, a tap checks or unchecks the row instead of opening it.
        onClick = if (checked != null) ({ onEvent(DownloadsEvent.ToggleSelected(download.id)) }) else onOpen,
        selected = selected,
        onLongClick = if (checked == null) ({ onEvent(DownloadsEvent.StartSelection(download.id)) }) else null,
        onLongClickLabel = stringResource(R.string.action_select),
        checked = checked,
    ) {
        Row(
            modifier = Modifier.padding(start = RowPadding, top = RowPadding, bottom = RowPadding, end = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RowPadding),
        ) {
            FileTile(download.category, download.thumbnail(), badge = if (download.isTorrent) R.drawable.ic_torrent else null)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
            ) {
                Text(
                    text = download.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // A finished torrent's sharing bar comes and goes with Resume and Pause: it slides,
                // so the row grows and shrinks rather than jumps.
                val finishedTorrent = download.isFinishedTorrent
                AnimatedVisibility(
                    visible = status.showsProgress() && (!finishedTorrent || status == DownloadStatus.SEEDING),
                    enter = if (finishedTorrent) expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) else EnterTransition.None,
                    exit = if (finishedTorrent) shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()) else ExitTransition.None,
                ) {
                    // No data moves while the parts are joined: a full bar would say nothing, a moving one says it's working.
                    val progress = if (status == DownloadStatus.PROCESSING) null else download.progress
                    val paused = status == DownloadStatus.PAUSED || status.isWaitingForCondition
                    if (progress != null) {
                        DownloadProgressBar(
                            progress = progress,
                            // A sharing torrent has all it wanted: the full bar in the sharing colour
                            // (also while it slides away).
                            color = when {
                                paused -> scheme.outline
                                finishedTorrent || status == DownloadStatus.SEEDING -> scheme.tertiary
                                else -> scheme.primary
                            },
                            trackColor = if (paused) scheme.surfaceContainerHigh else scheme.secondaryContainer,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(Dimens.ThinProgress),
                            trackColor = scheme.secondaryContainer,
                        )
                    }
                }
                RowTextLine(
                    rowText(download, now = today.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant()),
                    color = if (status.isProblem) scheme.error else scheme.onSurfaceVariant,
                )
            }
            AnimatedContent(
                targetState = checked,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                contentAlignment = Alignment.Center,
                label = "trailing",
            ) { isChecked ->
                if (isChecked != null) {
                    // Shows the state only; the whole row is the checkbox.
                    Box(modifier = Modifier.size(Dimens.ActionButton), contentAlignment = Alignment.Center) {
                        Checkbox(checked = isChecked, onCheckedChange = null)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (queueIds.size >= 2) {
                            QueueDragHandle(
                                downloadId = download.id,
                                fileName = download.fileName,
                                queueIds = queueIds,
                                rowHeight = rowHeight,
                                onReorder = { onEvent(DownloadsEvent.Reorder(it)) },
                            )
                        }
                        TrailingAction(download, onEvent, onOpenFile)
                    }
                }
            }
        }
    }
}

/** The two ends of [text] on one line; the second goes under the first where they don't fit (large text, a long language). */
@Composable
private fun RowTextLine(text: RowText, color: Color) {
    val style = MaterialTheme.typography.bodySmall
    val gap = Spacing.s
    Layout(
        content = {
            Text(text.start, style = style, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
            text.end?.let { Text(it, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { parts, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val first = parts[0].measure(loose)
        val second = parts.getOrNull(1)?.measure(loose)
        val width = constraints.maxWidth
        val beside = second == null || first.width + gap.roundToPx() + second.width <= width
        layout(width, if (beside) maxOf(first.height, second?.height ?: 0) else first.height + second.height) {
            first.placeRelative(0, 0)
            second?.placeRelative(if (beside) width - second.width else 0, if (beside) 0 else first.height)
        }
    }
}

@Composable
private fun QueueDragHandle(
    downloadId: Long,
    fileName: String,
    queueIds: List<Long>,
    rowHeight: () -> Int,
    onReorder: (List<Long>) -> Unit,
) {
    val currentQueue by rememberUpdatedState(queueIds)
    val currentReorder by rememberUpdatedState(onReorder)
    val currentRowHeight by rememberUpdatedState(rowHeight)
    val gapPx = with(LocalDensity.current) { Dimens.GroupGap.toPx() }
    val haptics = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .size(width = 32.dp, height = Dimens.ActionButton)
            .pointerInput(downloadId) {
                var accumulated = 0f
                // The order as dragged so far. The saved one follows a moment later: worked out from
                // that, a quick drag would undo its own last steps.
                var order = emptyList<Long>()
                detectVerticalDragGestures(
                    onDragStart = {
                        accumulated = 0f
                        order = currentQueue
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        accumulated += dragAmount
                        val stepPx = currentRowHeight() + gapPx
                        val steps = (accumulated / stepPx).toInt()
                        if (steps != 0) {
                            // Without the ones that started downloading meanwhile.
                            order = order.filter { it in currentQueue }
                            val next = reorderIds(order, downloadId, steps)
                            if (next != null) {
                                // Past the first or last place the finger has to come back first.
                                accumulated -= (next.indexOf(downloadId) - order.indexOf(downloadId)) * stepPx
                                order = next
                                currentReorder(next)
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_drag_handle),
            contentDescription = stringResource(R.string.queue_drag, fileName),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private enum class RowAction { PAUSE_RESUME, RETRY, OPEN, SHARING, NONE }

/** A finished torrent opens like any finished download (sharing it again is in its details, and in the menu of a selection); while it shares it can be paused. */
private fun Download.rowAction(): RowAction = status.rowAction()

private fun DownloadStatus.rowAction(): RowAction = when (this) {
    DownloadStatus.DOWNLOADING,
    DownloadStatus.CONNECTING,
    DownloadStatus.WAITING_FOR_NETWORK,
    DownloadStatus.WAITING_FOR_CHARGER,
    DownloadStatus.WAITING_FOR_BATTERY,
    DownloadStatus.WAITING_FOR_HOURS,
    DownloadStatus.WAITING_FOR_VPN,
    DownloadStatus.QUEUED,
    DownloadStatus.SCHEDULED,
    DownloadStatus.PAUSED,
    -> RowAction.PAUSE_RESUME
    DownloadStatus.SEEDING -> RowAction.SHARING
    DownloadStatus.FAILED -> RowAction.RETRY
    DownloadStatus.COMPLETED -> RowAction.OPEN
    DownloadStatus.PROCESSING, DownloadStatus.VERIFYING, DownloadStatus.PUBLISHING, DownloadStatus.QUARANTINED -> RowAction.NONE
}

/**
 * Pause/resume, retry or open, by status. Switching kinds cross-fades; pause and resume are the
 * same button, which morphs its shape instead.
 */
@Composable
private fun TrailingAction(download: Download, onEvent: (DownloadsEvent) -> Unit, onOpenFile: () -> Unit) {
    AnimatedContent(
        targetState = download.rowAction(),
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        contentAlignment = Alignment.Center,
        label = "rowAction",
    ) { action ->
        TrailingActionContent(action, download, onEvent, onOpenFile)
    }
}

@Composable
private fun TrailingActionContent(
    action: RowAction,
    download: Download,
    onEvent: (DownloadsEvent) -> Unit,
    onOpenFile: () -> Unit,
) {
    val name = download.fileName
    when (action) {
        RowAction.PAUSE_RESUME -> {
            // A scheduled download gets the same play button: it starts now instead of later.
            val scheduled = download.status == DownloadStatus.SCHEDULED
            val paused = download.status == DownloadStatus.PAUSED || scheduled
            val haptics = rememberHaptics()
            PauseResumeButton(
                paused = paused,
                onClick = {
                    if (paused) haptics.resumed() else haptics.paused()
                    onEvent(if (paused) DownloadsEvent.Resume(download.id) else DownloadsEvent.Pause(download.id))
                },
                contentDescription = stringResource(
                    when {
                        scheduled -> R.string.action_start_item
                        paused -> R.string.action_resume_item
                        else -> R.string.action_pause_item
                    },
                    name,
                ),
            )
        }
        RowAction.RETRY -> RetryButton(
            contentDescription = stringResource(R.string.action_retry_item, name),
            onClick = { onEvent(DownloadsEvent.Retry(download.id)) },
        )
        RowAction.SHARING -> {
            val haptics = rememberHaptics()
            PauseResumeButton(
                paused = false,
                onClick = {
                    haptics.paused()
                    onEvent(DownloadsEvent.StopSharing(download.id))
                },
                contentDescription = stringResource(R.string.action_stop_sharing_item, name),
            )
        }
        RowAction.OPEN -> {
            val label = stringResource(R.string.action_open_item, name)
            TextButton(onClick = onOpenFile, modifier = Modifier.semantics { contentDescription = label }) {
                Text(stringResource(R.string.action_open), style = MaterialTheme.typography.labelLargeEmphasized)
            }
        }
        RowAction.NONE -> Unit
    }
}

private fun DownloadStatus.showsProgress(): Boolean = when (this) {
    DownloadStatus.DOWNLOADING,
    DownloadStatus.CONNECTING,
    DownloadStatus.PAUSED,
    DownloadStatus.WAITING_FOR_NETWORK,
    DownloadStatus.WAITING_FOR_CHARGER,
    DownloadStatus.WAITING_FOR_BATTERY,
    DownloadStatus.WAITING_FOR_HOURS,
    DownloadStatus.WAITING_FOR_VPN,
    DownloadStatus.SEEDING,
    DownloadStatus.PROCESSING,
    DownloadStatus.VERIFYING,
    -> true
    else -> false
}

private val RowPadding = Spacing.m + Spacing.xs / 2
