package com.tailrace.app.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.CategoryTile
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import kotlin.math.roundToInt

/**
 * The downloads waiting to start, in the order they will, to be put in another: a row is dragged
 * by its handle (TalkBack: "Move up", "Move down"). The order is saved when a row is let go.
 */
@Composable
internal fun QueueSheet(queue: List<Download>, onReorder: (List<Long>) -> Unit, onDismiss: () -> Unit) {
    AdaptiveSheet(onDismissRequest = onDismiss) {
        QueueContent(queue, onReorder)
    }
}

@Composable
internal fun QueueContent(queue: List<Download>, onReorder: (List<Long>) -> Unit) {
    // Kept here while dragging; a new set of ids from outside resets order and drag state,
    // while metadata updates (fileName, totalBytes) on the same ids stay fresh.
    val queueIds = queue.map { it.id }
    val byId = remember(queue) { queue.associateBy { it.id } }
    var orderIds by remember(queueIds) { mutableStateOf(queueIds) }
    val order = orderIds.mapNotNull { byId[it] }
    var dragged by remember(queueIds) { mutableStateOf<Long?>(null) }
    var offset by remember(queueIds) { mutableFloatStateOf(0f) }
    val stepPx = with(LocalDensity.current) { (RowHeight + Dimens.GroupGap).toPx() }
    val haptics = LocalHapticFeedback.current
    val moveUp = stringResource(R.string.queue_move_up)
    val moveDown = stringResource(R.string.queue_move_down)

    fun move(id: Long, by: Int, save: Boolean) {
        val next = reorderIds(orderIds, id, by) ?: return
        orderIds = next
        if (save) onReorder(orderIds)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.xxl)
            .testTag(QUEUE_SHEET_TAG),
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Column(Modifier.padding(start = Spacing.xs)) {
            Text(
                stringResource(R.string.queue_title),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.queue_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        GroupedColumn {
            order.forEachIndexed { index, download ->
                key(download.id) {
                    val lifted = dragged == download.id
                    GroupedItem(
                        position = groupPosition(index, order.size),
                        selected = lifted,
                        modifier = Modifier
                            .zIndex(if (lifted) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (lifted) offset else 0f
                                shadowElevation = if (lifted) 8.dp.toPx() else 0f
                            }
                            .semantics(mergeDescendants = true) {
                                customActions = listOfNotNull(
                                    CustomAccessibilityAction(moveUp) { move(download.id, -1, save = true); true }.takeIf { index > 0 },
                                    CustomAccessibilityAction(moveDown) { move(download.id, 1, save = true); true }.takeIf { index < order.lastIndex },
                                )
                            },
                    ) {
                        Row(
                            modifier = Modifier.heightIn(min = RowHeight).padding(start = Spacing.l, end = Spacing.xs, top = Spacing.s, bottom = Spacing.s),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
                        ) {
                            Text(
                                "${index + 1}",
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.widthIn(min = Spacing.xl),
                            )
                            CategoryTile(download.category, size = Dimens.CategoryTileSmall)
                            Column(Modifier.weight(1f)) {
                                Text(download.fileName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                download.totalBytes?.let {
                                    Text(bytesText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(Dimens.CategoryTile)
                                    .background(if (lifted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.large)
                                    .pointerInput(download.id) {
                                        detectDragGestures(
                                            onDragStart = {
                                                haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                                dragged = download.id
                                                offset = 0f
                                            },
                                            onDrag = { change, amount ->
                                                change.consume()
                                                offset += amount.y
                                                // Past half a row: it changes places with its neighbour, and the
                                                // offset is now from its new place.
                                                val steps = (offset / stepPx).roundToInt()
                                                if (steps != 0) {
                                                    val before = orderIds.indexOf(download.id)
                                                    move(download.id, steps, save = false)
                                                    val moved = orderIds.indexOf(download.id) - before
                                                    if (moved != 0) {
                                                        offset -= moved * stepPx
                                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                                    }
                                                }
                                            },
                                            onDragEnd = {
                                                dragged = null
                                                offset = 0f
                                                onReorder(orderIds)
                                            },
                                            onDragCancel = {
                                                dragged = null
                                                offset = 0f
                                                orderIds = queueIds
                                            },
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(painterResource(R.drawable.ic_drag_handle), stringResource(R.string.queue_drag, download.fileName))
                            }
                        }
                    }
                }
            }
        }
    }
}

private val RowHeight = 72.dp

internal const val QUEUE_SHEET_TAG = "queueSheet"

/** Returns [ids] with [id] shifted by [by] places, or null if the move is a no-op. */
internal fun reorderIds(ids: List<Long>, id: Long, by: Int): List<Long>? {
    val from = ids.indexOf(id)
    if (from < 0) return null
    val to = (from + by).coerceIn(0, ids.lastIndex)
    if (from == to) return null
    return ids.toMutableList().apply { add(to, removeAt(from)) }
}
