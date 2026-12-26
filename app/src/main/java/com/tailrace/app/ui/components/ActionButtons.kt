package com.tailrace.app.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.tailrace.app.ui.theme.Spacing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.tailrace.app.R
import com.tailrace.app.ui.theme.Dimens

/**
 * Pause is a tonal rounded square; Resume is a filled primary circle. Switching morphs the
 * corner radius and color, so the button visibly changes role rather than swapping abruptly; the
 * icon cross-fades in the same time as the color, so neither changes ahead of the other.
 */
@Composable
fun PauseResumeButton(
    paused: Boolean,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.Dp>()
    val corner by animateDpAsState(
        targetValue = if (paused) Dimens.ActionButton / 2 else ActionSquareCorner,
        animationSpec = spec,
        label = "corner",
    )
    val container by animateColorAsState(
        targetValue = if (paused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "container",
    )
    val content by animateColorAsState(
        targetValue = if (paused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "content",
    )
    Surface(
        onClick = onClick,
        modifier = modifier.size(Dimens.ActionButton).semantics { role = Role.Button },
        shape = RoundedCornerShape(corner),
        color = container,
        contentColor = content,
    ) {
        Crossfade(targetState = paused, animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(), label = "icon") { showPlay ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(if (showPlay) R.drawable.ic_play_arrow else R.drawable.ic_pause),
                    contentDescription = contentDescription,
                )
            }
        }
    }
}

/** Try a failed download again. Shaped like the buttons of the rows around it, in the colour of what went wrong. */
@Composable
fun RetryButton(contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = Dimens.ActionButton).semantics { role = Role.Button },
        shape = RoundedCornerShape(ActionSquareCorner),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        // Large text takes the room the file's name needs: the sign alone then.
        val sign = LocalDensity.current.fontScale > LARGE_TEXT
        Row(
            modifier = Modifier.padding(horizontal = if (sign) Spacing.m else Spacing.m + Spacing.xs / 2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.CenterHorizontally),
        ) {
            Icon(painterResource(R.drawable.ic_refresh), contentDescription = contentDescription, modifier = Modifier.size(if (sign) Dimens.Icon else Dimens.IconMedium))
            if (!sign) Text(stringResource(R.string.action_retry), style = MaterialTheme.typography.labelLargeEmphasized, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

private const val LARGE_TEXT = 1.3f
private val ActionSquareCorner = Dimens.ActionButton / 3
