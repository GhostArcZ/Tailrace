package com.tailrace.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.MotionTokens
import com.tailrace.app.ui.theme.ShapeTokens

/**
 * What the round button beside the navigation does when a screen has a more fitting action than
 * the usual new download: the Browser tab turns it into the download of the video on the page.
 * [label] is what it is called for screen readers, and says what the signs on it mean.
 */
@Immutable
data class NavFabAction(
    @param:DrawableRes val icon: Int,
    val label: String,
    /** How many there are, on the button's corner; 0 or 1 is not shown. */
    val count: Int = 0,
    /** It is being worked out: a ring turns around the icon. */
    val busy: Boolean = false,
    /** The icon itself turns: what it stands for is being done. */
    val spin: Boolean = false,
    /** Something is wrong: a red mark on the button's corner. */
    val alert: Boolean = false,
    /** Null while a tap has nothing to do: what it stands for is being done already. */
    val onClick: (() -> Unit)?,
)

/** Where a screen puts its [NavFabAction] for the app root to show; null is the usual new download. */
@Stable
class NavFabState {
    var action: NavFabAction? by mutableStateOf(null)

    /** Opens the list of the page's videos, while the Browser shows a page. */
    var showVideos: (() -> Unit)? = null

    /** Opens an empty New download, from the app root. */
    var newDownload: () -> Unit = {}
}

val LocalNavFab = staticCompositionLocalOf { NavFabState() }

/** The round button beside the navigation: a new download, or the screen's own [action] with its signs. */
@Composable
fun NavFab(action: NavFabAction?, onNewDownload: () -> Unit, modifier: Modifier = Modifier, shape: Shape = ShapeTokens.Full) {
    Box(modifier) {
        val off = action != null && action.onClick == null
        FloatingActionButton(
            onClick = if (action == null) onNewDownload else action.onClick ?: {},
            modifier = Modifier.size(Dimens.Fab).semantics { if (off) disabled() },
            shape = shape,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            elevation = FloatingActionButtonDefaults.loweredElevation(),
        ) {
            Box(contentAlignment = Alignment.Center) {
                NavFabIcon(action)
                AnimatedVisibility(visible = action?.busy == true, enter = fadeIn(), exit = fadeOut()) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(Dimens.FabRing).clearAndSetSemantics {},
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 3.dp,
                    )
                }
            }
        }
        // Outside the button, whose shape would cut it. What it says is in the button's label.
        val mark = when {
            action?.alert == true -> "!"
            (action?.count ?: 0) > 1 -> numberText(action!!.count)
            else -> null
        }
        AnimatedVisibility(
            visible = mark != null,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            val alert = action?.alert == true
            Badge(
                containerColor = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                contentColor = if (alert) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.sizeIn(minWidth = Dimens.FabBadge, minHeight = Dimens.FabBadge).clearAndSetSemantics {},
            ) {
                Text(mark.orEmpty(), style = MaterialTheme.typography.labelMediumEmphasized, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** The icon of the round button: a plus, or the screen's own, changing with a quick scale and fade. */
@Composable
private fun NavFabIcon(action: NavFabAction?, modifier: Modifier = Modifier) {
    AnimatedContent(
        targetState = action,
        contentKey = { it?.icon },
        transitionSpec = {
            (fadeIn(tween(MotionTokens.FADE_IN_MS, delayMillis = MotionTokens.FADE_OUT_MS)) + scaleIn(tween(MotionTokens.FADE_IN_MS, delayMillis = MotionTokens.FADE_OUT_MS), initialScale = 0.6f)) togetherWith
                (fadeOut(tween(MotionTokens.FADE_OUT_MS)) + scaleOut(tween(MotionTokens.FADE_OUT_MS), targetScale = 0.6f))
        },
        modifier = modifier,
        label = "navFabIcon",
    ) { shown ->
        val turn = rememberTurn(shown?.spin == true && action?.spin == true)
        Icon(
            painter = painterResource(shown?.icon ?: R.drawable.ic_add),
            contentDescription = shown?.label ?: stringResource(R.string.action_new_download),
            modifier = Modifier.size(if (shown?.busy == true) Dimens.Icon else Dimens.IconLarge).graphicsLayer { rotationZ = turn.value },
        )
    }
}

/** Degrees that go round while [spinning]; it ends by finishing the turn it is in rather than jumping back. */
@Composable
private fun rememberTurn(spinning: Boolean): Animatable<Float, AnimationVector1D> {
    val turn = remember { Animatable(0f) }
    LaunchedEffect(spinning) {
        if (turn.value != 0f) {
            turn.animateTo(FULL_TURN, tween((TURN_MS * (FULL_TURN - turn.value) / FULL_TURN).toInt(), easing = LinearOutSlowInEasing))
            turn.snapTo(0f)
        }
        if (spinning) turn.animateTo(FULL_TURN, infiniteRepeatable(tween(TURN_MS, easing = LinearEasing)))
    }
    return turn
}

private const val FULL_TURN = 360f
private const val TURN_MS = 700
