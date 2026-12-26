package com.tailrace.app.ui.browser

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign

/** What a drag on the address bar is, once it has gone past the touch slop. */
internal enum class BarDrag { UNDECIDED, SIDEWAYS, DOWN, NONE }

/** The rules of the address bar's gestures, apart from touches so they can be tested as plain code. */
internal object BarGestureRules {
    /**
     * A drag mostly sideways switches tabs (when [sideways] is wanted); mostly down opens the tab
     * switcher; anything else (up, or sideways when not wanted) is left to the bar's own controls.
     */
    fun classify(total: Offset, slop: Float, sideways: Boolean): BarDrag {
        val across = abs(total.x)
        val down = abs(total.y)
        return when {
            sideways && across > slop && across > down -> BarDrag.SIDEWAYS
            total.y > slop && down > across -> BarDrag.DOWN
            across > slop || down > slop -> BarDrag.NONE
            else -> BarDrag.UNDECIDED
        }
    }

    /**
     * Where a sideways swipe of the page ends, let go at [offset] (positive: the finger went right)
     * with [velocity]: 1 shows the tab that came in from the left, -1 the one from the right, 0 puts
     * the page back. Far enough ([SWITCH_DISTANCE] of the width) or flung that way switches, when
     * there is a tab on that side.
     */
    fun swipeOutcome(offset: Float, velocity: Float, width: Float, flingVelocity: Float, hasLeft: Boolean, hasRight: Boolean): Int {
        if (offset == 0f) return 0
        val flung = abs(velocity) > flingVelocity && sign(velocity) == sign(offset)
        if (abs(offset) < width * SWITCH_DISTANCE && !flung) return 0
        return when {
            offset > 0 && hasLeft -> 1
            offset < 0 && hasRight -> -1
            else -> 0
        }
    }

    const val SWITCH_DISTANCE = 0.3f
}

/** How far the address bar is pulled down to open the tab switcher. */
private val PULL_DOWN_DISTANCE = 40.dp

/**
 * Chrome's gestures on the address bar: a sideways drag moves between tabs ([onSideways] with each
 * move, [onSidewaysEnd] with the speed at the end), a drag down opens the tab switcher. Taps, and
 * drags that are neither, are the bar's own (the box, its buttons). A drag that is one of these is
 * taken before the bar's controls see it, so it never also focuses the box or presses a button.
 */
@Composable
fun Modifier.barGestures(
    enabled: Boolean,
    sideways: Boolean,
    onPullDown: () -> Unit,
    onSidewaysStart: () -> Unit = {},
    onSideways: (Float) -> Unit = {},
    onSidewaysEnd: (Float) -> Unit = {},
): Modifier {
    val pullDown by rememberUpdatedState(onPullDown)
    val start by rememberUpdatedState(onSidewaysStart)
    val move by rememberUpdatedState(onSideways)
    val end by rememberUpdatedState(onSidewaysEnd)
    if (!enabled) return this
    return pointerInput(sideways) {
        val pullPx = PULL_DOWN_DISTANCE.toPx()
        awaitEachGesture {
            // Seen before the bar's own controls (the Initial pass), so a drag can be kept from them.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var total = Offset.Zero
            var kind = BarDrag.UNDECIDED
            var pulled = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val delta = change.positionChange()
                    total += delta
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (kind == BarDrag.UNDECIDED) {
                        kind = BarGestureRules.classify(total, viewConfiguration.touchSlop, sideways)
                        if (kind == BarDrag.NONE) break
                        if (kind == BarDrag.SIDEWAYS) start()
                    }
                    when (kind) {
                        BarDrag.SIDEWAYS -> {
                            move(delta.x)
                            change.consume()
                        }
                        BarDrag.DOWN -> {
                            change.consume()
                            if (!pulled && total.y > pullPx) {
                                pulled = true
                                pullDown()
                            }
                        }
                        else -> Unit
                    }
                }
            } finally {
                if (kind == BarDrag.SIDEWAYS) end(tracker.calculateVelocity().x)
            }
        }
    }
}
