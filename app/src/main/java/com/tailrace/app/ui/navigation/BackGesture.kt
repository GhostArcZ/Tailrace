package com.tailrace.app.ui.navigation

import com.tailrace.app.ui.components.LocalScreenColor
import com.tailrace.app.ui.components.ScreenColorState
import androidx.compose.runtime.CompositionLocalProvider
import android.os.Build
import android.view.RoundedCorner
import android.view.View
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import androidx.navigation.NavBackStackEntry
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.tailrace.app.ui.theme.BackGestureTokens
import com.tailrace.app.ui.theme.Dimens
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * What the screens need to know about a back gesture in the app's NavHost.
 *
 * The NavHost decides whether a transition is a gesture (it then asks for its "predictive"
 * transitions) and scrubs it; this only records that decision, so the screens never animate a
 * gesture the NavHost isn't handling (leaving selection, closing a pane, a dialog).
 */
@Stable
class BackGestureState {
    /** The transition now running (or the last one) is a back gesture. */
    var shrinking by mutableStateOf(false)
        private set

    /** The edge it was swiped from: a [NavigationEvent] edge constant. */
    var swipeEdge by mutableIntStateOf(NavigationEvent.EDGE_NONE)
        private set

    /** How far the finger has moved up or down since the gesture began, in px. */
    var fingerDy by mutableFloatStateOf(0f)
        internal set

    /** Called from the NavHost's predictive transitions. */
    fun onGesture(swipeEdge: Int) {
        shrinking = true
        this.swipeEdge = swipeEdge
    }

    /** Called from the NavHost's other transitions: taps, the toolbar arrow, a quick back. */
    fun onPlainTransition() {
        shrinking = false
    }
}

@Composable
fun rememberBackGestureState(): BackGestureState {
    val state = remember { BackGestureState() }
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    LaunchedEffect(dispatcher) {
        var startY = Float.NaN
        dispatcher?.transitionState?.collect { transition ->
            if (transition is NavigationEventTransitionState.InProgress &&
                transition.direction == NavigationEventTransitionState.TRANSITIONING_BACK
            ) {
                // A back gesture that isn't a swipe (a button, a keyboard) has no position.
                val y = transition.latestEvent.touchY
                if (y.isFinite()) {
                    if (startY.isNaN()) startY = y
                    state.fingerDy = y - startY
                } else {
                    state.fingerDy = 0f
                }
            } else {
                // The last position stays: the card fades where the finger left it.
                startY = Float.NaN
            }
        }
    }
    return state
}

/**
 * A destination of the app's NavHost, drawn the way Android draws a back gesture between
 * screens: the screen being left shrinks into a rounded card that follows the finger, the
 * screen underneath waits beside it, slightly smaller and dimmed, and on release the card fades
 * out while the other screen grows back into place.
 *
 * Also draws the status-bar backing for its screen, so it moves with the screen.
 *
 * @param currentEntry the NavHost's current entry: when it changes, the gesture was committed.
 */
@Composable
fun AnimatedContentScope.BackGestureSurface(
    entry: NavBackStackEntry,
    state: BackGestureState,
    currentEntry: State<NavBackStackEntry?>,
    content: @Composable () -> Unit,
) {
    val isCurrent = currentEntry.value?.id == entry.id
    val exiting = transition.targetState == EnterExitState.PostExit
    val entering = transition.currentState == EnterExitState.PreEnter
    // Decided when this screen starts to leave or arrive, and kept until it's done: a later
    // navigation (a tap while this one is still finishing) doesn't change what this one is.
    // The card: this screen is being swiped away.
    val isCard = remember(exiting) { exiting && state.shrinking }
    // The screen underneath: this screen is where the gesture leads.
    val isUnder = remember(entering) { entering && state.shrinking }

    // Gesture progress, exactly as the NavHost scrubs its transition: it follows the finger,
    // then runs on to 1 when the gesture is committed or back to 0 when it's cancelled.
    val leaving = transition.animateFloat(
        transitionSpec = { if (isCard) tween(BackGestureTokens.SEEK_MS, easing = LinearEasing) else snap() },
        label = "backGestureLeaving",
    ) { if (it == EnterExitState.PostExit) 1f else 0f }
    val arriving = transition.animateFloat(
        transitionSpec = { if (isUnder) tween(BackGestureTokens.SEEK_MS, easing = LinearEasing) else snap() },
        label = "backGestureArriving",
    ) { if (it == EnterExitState.PreEnter) 0f else 1f }

    val cardReleased = isCard && !isCurrent
    // Released: the card stays as it was let go instead of following the rest of the transition.
    val cardHeldAt = remember(cardReleased) {
        if (cardReleased) Snapshot.withoutReadObservation { leaving.value } else Float.NaN
    }
    val cardAlpha = remember { Animatable(1f) }
    LaunchedEffect(cardReleased) {
        if (cardReleased) {
            // The NavHost removes this screen when the rest of its transition has played.
            val remainingMs = ((1f - cardHeldAt) * BackGestureTokens.SEEK_MS).toInt()
            val fadeMs = min(BackGestureTokens.CARD_FADE_MS, remainingMs).coerceAtLeast(1)
            cardAlpha.animateTo(0f, tween(fadeMs, easing = LinearEasing))
        } else {
            cardAlpha.snapTo(1f)
        }
    }

    val waiting = isUnder && !isCurrent
    val underHeldAt = remember(waiting) {
        if (waiting) Float.NaN else Snapshot.withoutReadObservation { arriving.value }
    }
    // 1 while waiting under the card, 0 when it's simply the screen in front.
    val under = remember { Animatable(if (waiting) 1f else 0f) }
    LaunchedEffect(waiting) {
        if (waiting) {
            under.snapTo(1f)
        } else if (under.value > 0f) {
            under.animateTo(0f, tween(BackGestureTokens.SETTLE_MS, easing = BackGestureTokens.SettleEasing))
        }
    }

    val scrim = MaterialTheme.colorScheme.scrim
    val surface = MaterialTheme.colorScheme.surface
    val cornerPx = cardCornerRadiusPx()
    val cardShape = remember(cornerPx) { RoundedCornerShape(cornerPx) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Over the whole area, not just the shrunken screen, so the gaps around it dim too.
            .drawWithContent {
                drawContent()
                val dim = under.value * BackGestureTokens.SCRIM_ALPHA
                if (dim > 0f) drawRect(scrim, alpha = dim)
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Everything is read here, in the draw phase: the gesture recomposes nothing.
                .graphicsLayer {
                    val margin = Dimens.BackCardMargin.toPx()
                    if (isCard) {
                        val progress = if (cardHeldAt.isNaN()) leaving.value else cardHeldAt
                        val eased = BackGestureTokens.GestureEasing.transform(progress)
                        val scale = lerp(1f, BackGestureTokens.MIN_SCALE, eased)
                        scaleX = scale
                        scaleY = scale
                        translationX = cardShiftX(size.width, scale, eased, margin, state.swipeEdge)
                        translationY = verticalShift(size.height, scale, state.fingerDy, margin)
                        alpha = cardAlpha.value
                        if (progress > 0f) {
                            shape = cardShape
                            clip = true
                        }
                    } else if (under.value > 0f) {
                        val amount = under.value
                        val progress = if (underHeldAt.isNaN()) arriving.value else underHeldAt
                        val eased = BackGestureTokens.GestureEasing.transform(progress)
                        val gestureScale = lerp(1f, BackGestureTokens.MIN_SCALE, eased)
                        val scale = lerp(1f, gestureScale, amount)
                        scaleX = scale
                        scaleY = scale
                        val fromRight = state.swipeEdge == NavigationEvent.EDGE_RIGHT || (state.swipeEdge == NavigationEvent.EDGE_NONE && rtl)
                        translationX = (if (fromRight) 1f else -1f) * Dimens.BackUnderOffset.toPx() * amount
                        translationY = verticalShift(size.height, gestureScale, state.fingerDy, margin) * amount
                    }
                }
                // Opaque by itself: as a card it has another screen underneath.
                .background(surface),
        ) {
            val ownColor = LocalScreenColor.current.let { around -> remember(around) { ScreenColorState(around) } }
            CompositionLocalProvider(LocalScreenColor provides ownColor) { content() }
            // The app draws behind the status bar; without this, scrolled content shows through
            // the clock and icons.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .windowInsetsTopHeight(WindowInsets.statusBars)
                    .background(ownColor.color ?: surface),
            )
        }
    }
}

/**
 * Where the card sits sideways. Swiped from the left edge it keeps to the right, ending
 * [margin] from that side; swiped from the right edge it stays centered.
 */
internal fun cardShiftX(width: Float, scale: Float, eased: Float, margin: Float, swipeEdge: Int): Float =
    if (swipeEdge == NavigationEvent.EDGE_RIGHT) 0f else width * (1f - scale) / 2f - margin * eased

/**
 * How far the screens move up or down with the finger: up to the gap the shrunken screen has
 * above and below it (less a margin), reached when the finger has moved half the height.
 */
internal fun verticalShift(height: Float, scale: Float, fingerDy: Float, margin: Float): Float {
    val room = max(0f, height * (1f - scale) / 2f - margin)
    val half = height / 2f
    if (room == 0f || half == 0f || !fingerDy.isFinite()) return 0f
    return room * BackGestureTokens.VerticalEasing.transform(min(half, abs(fingerDy)) / half) * sign(fingerDy)
}

/**
 * The display's own corner radius where the window reaches the corners (what Android uses for
 * its back animations, so the card's corners seem to grow out of the screen's), else a default.
 */
@Composable
private fun cardCornerRadiusPx(): Float {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val fallbackPx = with(density) { Dimens.BackCardCorner.toPx() }
    var radius by remember(view, configuration, fallbackPx) {
        mutableFloatStateOf(displayCornerRadiusPx(view)?.takeIf { it > 0 }?.toFloat() ?: fallbackPx)
    }
    // On the very first frame before window attachment, rootWindowInsets can be null; refresh once attached.
    DisposableEffect(view, configuration, fallbackPx) {
        fun refresh() {
            val found = displayCornerRadiusPx(view)?.takeIf { it > 0 }?.toFloat()
            if (found != null) radius = found
        }
        refresh()
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = refresh()
            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        view.addOnAttachStateChangeListener(listener)
        onDispose { view.removeOnAttachStateChangeListener(listener) }
    }
    return radius
}

private fun displayCornerRadiusPx(view: View): Int? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val insets = view.rootWindowInsets ?: return null
    val corners = intArrayOf(
        RoundedCorner.POSITION_TOP_LEFT,
        RoundedCorner.POSITION_TOP_RIGHT,
        RoundedCorner.POSITION_BOTTOM_RIGHT,
        RoundedCorner.POSITION_BOTTOM_LEFT,
    )
    // A window away from any corner (split screen, freeform) has no radius to match.
    return corners.map { insets.getRoundedCorner(it)?.radius ?: return null }.min()
}
