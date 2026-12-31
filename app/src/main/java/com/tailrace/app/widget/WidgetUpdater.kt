package com.tailrace.app.widget

import android.content.Context
import android.os.SystemClock
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.engine.LiveStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Refreshes the widget when what it shows changes: which downloads run, their progress to the
 * percent, their speed. At most every [MIN_INTERVAL_MS], as a widget update is work for the
 * launcher; a change held back by that is shown once the interval is up, even if nothing changes
 * after it (a download that stalls right after a step would otherwise stay on the step before).
 * Called with every state the notifications see.
 */
class WidgetUpdater(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    /** Whether there is a widget to refresh: without one, nothing is worked out for it. */
    private val placed: () -> Boolean = { true },
    private val refresh: suspend () -> Unit,
) {
    constructor(context: Context, scope: CoroutineScope) :
        this(scope, placed = { TailraceWidget.isPlaced(context) }, refresh = { TailraceWidget.refresh(context) })

    private val mutex = Mutex()
    private val refreshMutex = Mutex()
    private var shown: String? = null
    private var lastAt = Long.MIN_VALUE / 2
    private var pending: String? = null
    private var trailing: Job? = null
    private val refreshNeeded = AtomicBoolean(false)

    suspend fun onChange(list: List<DownloadEntity>, live: Map<Long, LiveStats>) {
        if (!placed()) return
        val key = keyOf(list, live)
        var triggerRefresh = false
        mutex.withLock {
            if (key == shown) {
                pending = null
                return
            }
            val now = nowMs()
            // Starting or stopping shows at once; progress at most every few seconds.
            val runningChanged = shown?.substringBefore('|') != key.substringBefore('|')
            if (!runningChanged && now - lastAt < MIN_INTERVAL_MS) {
                pending = key
                if (trailing?.isActive != true) {
                    val wait = (lastAt + MIN_INTERVAL_MS - now).coerceAtLeast(0L)
                    trailing = scope.launch {
                        delay(wait)
                        var fire = false
                        mutex.withLock {
                            pending?.let {
                                trailing = null
                                markShown(it)
                                fire = true
                            }
                        }
                        if (fire) scheduleRefresh()
                    }
                }
                return
            }
            markShown(key)
            triggerRefresh = true
        }
        if (triggerRefresh) scheduleRefresh()
    }

    /** Called holding [mutex]. */
    private fun markShown(key: String) {
        trailing?.cancel()
        trailing = null
        pending = null
        shown = key
        lastAt = nowMs()
    }

    /** Runs launcher IPC off the caller's critical path (coalescing rapid bursts). */
    private fun scheduleRefresh() {
        // One is asked for and hasn't begun: it will show this change too.
        if (refreshNeeded.getAndSet(true)) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            refreshMutex.withLock { if (refreshNeeded.getAndSet(false)) refresh() }
        }
    }

    companion object {
        const val MIN_INTERVAL_MS = 5_000L

        fun keyOf(list: List<DownloadEntity>, live: Map<Long, LiveStats>): String {
            val running = list.filter { it.status.isTransferring }
            val waiting = list.count { it.status == DownloadStatus.QUEUED || it.status.isWaitingForCondition }
            val seeding = list.count { it.status == DownloadStatus.SEEDING }
            val paused = TailraceWidget.pausedIn(list)
            val progress = running.take(TailraceWidget.MAX_ROWS).joinToString(",") { d ->
                val stats = live[d.id]
                val done = maxOf(d.downloadedBytes, stats?.downloadedBytes ?: 0)
                val total = stats?.totalBytes ?: d.totalBytes
                val percent = total?.takeIf { it > 0 }?.let { (done * 100 / it).coerceIn(0, 100) } ?: -1
                "${d.fileName}:$percent/${(stats?.bytesPerSecond ?: 0) / 100_000}"
            }
            return "${running.map { it.id }}:$waiting:$seeding:$paused|$progress"
        }
    }
}
