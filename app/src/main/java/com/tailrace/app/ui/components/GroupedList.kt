package com.tailrace.app.ui.components

import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.shape

/** One item of an M3 Expressive grouped list: 20dp outer corners, 6dp inner corners. */
@Composable
fun GroupedItem(
    position: GroupPosition,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    /** Highlights the item shown in the detail pane beside the list. */
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    /** While selecting several items: whether this one is checked (a tap toggles it). */
    checked: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val color by animateColorAsState(
        targetValue = if (selected || checked == true) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.extendedColors.card
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "itemColor",
    )
    if (onClick == null) {
        Surface(modifier = modifier, shape = position.shape(), color = color, content = content)
        return
    }
    val haptics = LocalHapticFeedback.current
    Surface(modifier = modifier, shape = position.shape(), color = color) {
        Box(
            modifier = Modifier
                .combinedClickable(
                    role = if (checked != null) Role.Checkbox else null,
                    onClick = onClick,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick?.let { longClick ->
                        {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            longClick()
                        }
                    },
                )
                .semantics {
                    if (selected && checked == null) this.selected = true
                    if (checked != null) toggleableState = ToggleableState(checked)
                },
        ) { content() }
    }
}

/** Stacks children with the 2dp grouped-list gap. Children pick their own [GroupPosition]. */
@Composable
fun GroupedColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap), content = content)
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.xl, bottom = Spacing.s)
            .semantics { heading() },
    )
}

/**
 * How far past the screen a long list composes its rows ahead of time (and keeps them after):
 * rows with progress bars and pictures are then ready before they scroll in, so a fast fling
 * doesn't stutter.
 */
val ListCacheWindow: LazyLayoutCacheWindow = LazyLayoutCacheWindow(ahead = 480.dp, behind = 240.dp)
