package com.tailrace.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * The app's haptics: a download starting, pausing or resuming, and finishing. They go through
 * the view, so the system's touch-feedback setting turns them off, and no VIBRATE permission
 * is needed.
 */
@Stable
class Haptics(private val feedback: HapticFeedback) {
    fun started() = feedback.performHapticFeedback(HapticFeedbackType.Confirm)

    fun paused() = feedback.performHapticFeedback(HapticFeedbackType.ToggleOff)

    fun resumed() = feedback.performHapticFeedback(HapticFeedbackType.ToggleOn)

    /** Something small begins at a press. */
    fun tick() = feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)

    fun completed() = feedback.performHapticFeedback(HapticFeedbackType.Confirm)
}

@Composable
fun rememberHaptics(): Haptics {
    val feedback = LocalHapticFeedback.current
    return remember(feedback) { Haptics(feedback) }
}
