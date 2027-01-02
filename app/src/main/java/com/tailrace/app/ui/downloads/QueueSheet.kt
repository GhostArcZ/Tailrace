package com.tailrace.app.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition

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
    val queueIds = queue.map { it.id }
    val byId = remember(queue) { queue.associateBy { it.id } }
    // One for as long as the sheet is open: a drag that began before the queue changed goes on in it.
    val order = remember { QueueOrder(queueIds) }
    LaunchedEffect(queueIds) { order.follow(queueIds) }
    val shown = order.ids.mapNotNull { byId[it] }
    val list = rememberLazyListState()
    val gapPx = with(LocalDensity.current) { Dimens.GroupGap.toPx() }
    val haptics = LocalHapticFeedback.current
    val moveUp = stringResource(R.string.queue_move_up)
    val moveDown = stringResource(R.string.queue_move_down)
    val currentOnReorder by rememberUpdatedState(onReorder)

    /** The list stays where it is scrolled to when the row at its top changes places (it would follow the row). */
    fun changing(change: () -> Boolean): Boolean {
        val changed = change()
        if (changed) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        return changed
    }

    fun moveOne(id: Long, by: Int): Boolean {
        if (changing { order.moveOne(id, by) }) currentOnReorder(order.ids)
        return true
    }

    // Only the rows on screen are made: a queue can be hundreds long.
    LazyColumn(
        state = list,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(QUEUE_SHEET_TAG),
        contentPadding = PaddingValues(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap),
    ) {
        item(contentType = "title") {
            Column(Modifier.padding(start = Spacing.xs, bottom = Spacing.m - Dimens.GroupGap)) {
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
        }
        itemsIndexed(shown, key = { _, d -> d.id }, contentType = { _, _ -> "row" }) { index, download ->
            val lifted = order.dragged == download.id
            GroupedItem(
                position = groupPosition(index, shown.size),
                selected = lifted,
                modifier = Modifier
                    .zIndex(if (lifted) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (lifted) order.offset else 0f
                        shadowElevation = if (lifted) 8.dp.toPx() else 0f
                    }
                    .semantics(mergeDescendants = true) {
                        customActions = listOfNotNull(
                            CustomAccessibilityAction(moveUp) { moveOne(download.id, -1) }.takeIf { index > 0 },
                            CustomAccessibilityAction(moveDown) { moveOne(download.id, 1) }.takeIf { index < shown.lastIndex },
                        )
                    },
            ) {
                Row(
                    modifier = Modifier.heightIn(min = RowHeight).padding(start = Spacing.l, end = Spacing.xs, top = Spacing.s, bottom = Spacing.s),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.l),
                ) {
                    Text(
                        numberText(index + 1),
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
                                        order.lift(download.id)
                                    },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        // As high as each row is drawn: with large text, higher than [RowHeight].
                                        val heights = list.layoutInfo.visibleItemsInfo.associate { it.key to it.size + gapPx }
                                        val moved = changing { order.drag(amount.y) { id -> heights[id] ?: RowHeight.toPx() } }
                                        if (moved) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    },
                                    onDragEnd = { order.drop()?.let(currentOnReorder) },
                                    onDragCancel = { order.putBack() },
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

private val RowHeight = 72.dp

/** The order the queue shows: the saved one, or where a row being dragged has put things so far. */
internal class QueueOrder(ids: List<Long>) {
    var ids by mutableStateOf(ids)
        private set

    /** The row held now, and how far it is from its place, in pixels. */
    var dragged by mutableStateOf<Long?>(null)
        private set
    var offset by mutableFloatStateOf(0f)
        private set

    private var before = ids

    /** An order made here is being saved: the queue may say the one before it once more. */
    private var saving = false

    /** The queue is [now]: taken as it is, but for a drag or an order just made, which keep their order of those still there. */
    fun follow(now: List<Long>) {
        if (dragged == null && !saving) {
            ids = now
            return
        }
        // Once only: an order that couldn't be saved mustn't stay on screen.
        saving = false
        ids = ids.filter { it in now } + now.filter { it !in ids }
        before = now
        if (dragged != null && dragged !in now) letGo()
    }

    fun lift(id: Long) {
        before = ids
        dragged = id
        offset = 0f
    }

    /** The finger moved by [by]; past half of a neighbour ([heightOf] says how high each is), the two change places. */
    fun drag(by: Float, heightOf: (Long) -> Float): Boolean {
        val id = dragged ?: return false
        offset += by
        var moved = false
        while (true) {
            val at = ids.indexOf(id)
            val step = if (offset > 0) 1 else -1
            val height = heightOf(ids.getOrNull(at + step) ?: return moved)
            if (offset * step <= height / 2) return moved
            move(id, step)
            offset -= step * height
            moved = true
        }
    }

    /** Let go: the new order to save, or null when nothing changed. */
    fun drop(): List<Long>? {
        if (dragged == null) return null
        letGo()
        return ids.takeIf { it != before }?.also { saving = true }
    }

    /** The drag was taken away (a call, another finger): everything is where it was. */
    fun putBack() {
        if (dragged == null) return
        letGo()
        ids = before
    }

    private fun letGo() {
        dragged = null
        offset = 0f
    }

    /** A step up or down from TalkBack's menu, to be saved at once. */
    fun moveOne(id: Long, by: Int): Boolean = move(id, by).also { if (it) saving = true }

    fun move(id: Long, by: Int): Boolean {
        ids = reorderIds(ids, id, by) ?: return false
        return true
    }
}

internal const val QUEUE_SHEET_TAG = "queueSheet"

/** Returns [ids] with [id] shifted by [by] places, or null if the move is a no-op. */
internal fun reorderIds(ids: List<Long>, id: Long, by: Int): List<Long>? {
    val from = ids.indexOf(id)
    if (from < 0) return null
    val to = (from + by).coerceIn(0, ids.lastIndex)
    if (from == to) return null
    return ids.toMutableList().apply { add(to, removeAt(from)) }
}
