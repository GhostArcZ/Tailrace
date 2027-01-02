package com.tailrace.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.Flow

/**
 * Hands a view model's one-time events to [onEffect] as it is in the latest composition, and only
 * while the screen can be seen: opening another screen or asking for consent from the background
 * doesn't work. What comes meanwhile waits in the view model's channel.
 */
@Composable
fun <T> CollectEffects(effects: Flow<T>, onEffect: suspend (T) -> Unit) {
    val current by rememberUpdatedState(onEffect)
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(effects, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { effects.collect { current(it) } }
    }
}
