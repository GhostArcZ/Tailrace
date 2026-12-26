package com.tailrace.app.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally

/** Screen-transition durations (M3 motion guidance for fade through and shared axis). */
object MotionTokens {
    const val FADE_OUT_MS = 90
    const val FADE_IN_MS = 210
    const val SLIDE_MS = 300
    const val TAB_SLIDE_MS = 350
    /** Shared-axis slide distance as a fraction of the screen width. */
    const val SLIDE_FRACTION = 10
}

/**
 * Switching between the main screens: they slide side by side, the way the floating navigation
 * lists them. [towardsTheRight] is when the new screen sits to the right of the old one: it comes
 * in from the right while the old one leaves to the left.
 */
fun tabSlideEnter(towardsTheRight: Boolean): EnterTransition =
    slideInHorizontally(tween(MotionTokens.TAB_SLIDE_MS, easing = EmphasizedEasing)) { width ->
        if (towardsTheRight) width else -width
    }

fun tabSlideExit(towardsTheRight: Boolean): ExitTransition =
    slideOutHorizontally(tween(MotionTokens.TAB_SLIDE_MS, easing = EmphasizedEasing)) { width ->
        if (towardsTheRight) -width else width
    }

/** M3 emphasized easing, for screens that travel a long way. */
private val EmphasizedEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * M3 shared axis X, for drilling into details and settings. The fades are sequenced like fade
 * through, so the outgoing screen is gone before the incoming one appears. [forward] is towards
 * the right: the caller turns it around for right-to-left languages.
 */
fun sharedAxisEnter(forward: Boolean): EnterTransition =
    slideInHorizontally(tween(MotionTokens.SLIDE_MS, easing = FastOutSlowInEasing)) { width ->
        val distance = width / MotionTokens.SLIDE_FRACTION
        if (forward) distance else -distance
    } + fadeIn(tween(MotionTokens.FADE_IN_MS, delayMillis = MotionTokens.FADE_OUT_MS, easing = LinearOutSlowInEasing))

fun sharedAxisExit(forward: Boolean): ExitTransition =
    slideOutHorizontally(tween(MotionTokens.SLIDE_MS, easing = FastOutSlowInEasing)) { width ->
        val distance = width / MotionTokens.SLIDE_FRACTION
        if (forward) -distance else distance
    } + fadeOut(tween(MotionTokens.FADE_OUT_MS, easing = FastOutLinearInEasing))

/**
 * The back gesture between screens, matched to Android's own (measured against the Settings
 * app): the screen shrinks into a card under the finger, the screen underneath waits
 * dimmed beside it, and on release the card fades while the other screen settles into place.
 */
object BackGestureTokens {
    /** How small the screens get at the end of the swipe. */
    const val MIN_SCALE = 0.9f

    /** Black over the screen underneath while it waits. */
    const val SCRIM_ALPHA = 0.2f

    /**
     * Length of the navigation transition the gesture scrubs through. On release the rest of it
     * plays in real time (or plays backwards when the gesture is cancelled).
     */
    const val SEEK_MS = 400

    /** After release: the card fades out. */
    const val CARD_FADE_MS = 100

    /** After release: the screen underneath grows back and loses its dimming. */
    const val SETTLE_MS = 300

    /**
     * Android's own curve for back gestures: most of the shrinking happens early in the swipe,
     * so a small movement already shows.
     */
    val GestureEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

    /** Moving the finger up or down moves the card less and less the further it goes. */
    val VerticalEasing = Easing { 1f - (1f - it) * (1f - it) }

    /** M3 emphasized decelerate. */
    val SettleEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
}

/**
 * Draws nothing itself: it keeps both screens composed for [BackGestureTokens.SEEK_MS] while
 * the gesture's own animation (BackGestureSurface) moves them.
 */
fun backGestureHoldEnter(): EnterTransition = fadeIn(tween(BackGestureTokens.SEEK_MS), initialAlpha = 1f)

fun backGestureHoldExit(): ExitTransition = fadeOut(tween(BackGestureTokens.SEEK_MS), targetAlpha = 1f)
