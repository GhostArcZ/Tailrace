package com.tailrace.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * [now], or while there is none, the last there was: what a card or a bar shows as it slides away.
 * Not kept as state: that would draw the screen a second time for each change of what it shows.
 */
@Composable
fun <T : Any> lastShown(now: T?): T? {
    val last = remember { arrayOfNulls<Any>(1) }
    if (now != null) last[0] = now
    @Suppress("UNCHECKED_CAST")
    return last[0] as T?
}
