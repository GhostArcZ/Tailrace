package com.tailrace.app.engine.http

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Runs [request] and hands its response to [read], closing it after. The call blocks its thread,
 * so a coroutine cancelled meanwhile (a pause, a delete) aborts it at once, wherever it is,
 * instead of waiting for the server to answer or a timeout to pass. The caller then sees the
 * cancellation, not the [IOException] of the aborted call. [onCall] gets the call before it is made.
 */
suspend fun <T> OkHttpClient.executeCancellable(request: Request, onCall: (Call) -> Unit = {}, read: suspend (Response) -> T): T {
    val call = newCall(request).also(onCall)
    return try {
        coroutineScope {
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { read(it) }
            } finally {
                watcher.cancel()
            }
        }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        throw e
    }
}
