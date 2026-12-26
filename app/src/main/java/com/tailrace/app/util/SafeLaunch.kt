package com.tailrace.app.util

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Launches a user action (pause, delete, verify…) that must not take the app down when it fails:
 * a storage or database error is logged and the screen stays as it is. An uncaught exception in a
 * ViewModel's scope would stop the whole process, and every download with it.
 */
fun CoroutineScope.launchAction(what: String, block: suspend CoroutineScope.() -> Unit): Job = launch {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Tailrace", "$what failed", e)
    }
}
