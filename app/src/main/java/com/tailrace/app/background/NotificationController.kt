package com.tailrace.app.background

import android.content.Context
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import com.tailrace.app.widget.WidgetUpdater
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.engine.DownloadEngine
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.LiveStats
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.CoroutineScope
import com.tailrace.app.data.settings.SettingsRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mirrors download state into notifications. A notification is posted again only when what it
 * shows has changed, so one the user swiped away (a paused download) stays away, and updates stay
 * under the system's per-app rate limit; while the screen is off progress is redrawn only now and
 * then ([ProgressBeats]). Completion and problems are announced only when they
 * happen in this process, so a restart doesn't repeat them.
 */
@Singleton
class NotificationController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: DownloadStore,
    private val engine: DownloadEngine,
    private val notifications: DownloadNotifications,
    private val settings: SettingsRepository,
    private val time: TimeSource,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)

    /** The home-screen widget shows the same state, refreshed more rarely. */
    private val widget = WidgetUpdater(context, scope)
    private var startedAtMs = 0L
    private val lastStatus = mutableMapOf<Long, DownloadStatus>()
    private val lastCompletedAt = mutableMapOf<Long, Long?>()
    private val shown = mutableSetOf<Long>()

    /** What each progress notification last showed. */
    private val posted = mutableMapOf<Long, String>()
    private var postedHost: String? = null

    private val beats = ProgressBeats(context.getSystemService(PowerManager::class.java)::isInteractive)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        startedAtMs = time.nowMs()
        // The speeds in the notifications follow the setting; the next update shows the change (see progressKey).
        scope.launch { settings.settings.map { it.speedFormat }.distinctUntilChanged().collect { notifications.speedFormat = it } }
        // Progress (speeds, amounts, time left) is redrawn on the engine's once-a-second beat, so it
        // changes as regularly as on screen; a download that finishes, fails or stops shows at once.
        val saved = MutableStateFlow<List<DownloadEntity>?>(null)
        scope.launch { store.observeAll().collect { saved.value = it } }
        scope.launch {
            var rendered: List<DownloadEntity>? = null
            var renderedStatuses: List<Pair<Long, DownloadStatus>>? = null
            // Of downloads deleted from now on, whichever run of the app announced them.
            shown += notifications.shownDownloads()
            launch {
                hostEnded.collect {
                    // The job's own notification stays when the job ends (it is the summary while others go on).
                    if (saved.value.orEmpty().none { it.status in progressStates }) notifications.cancelHost()
                }
            }
            kotlinx.coroutines.flow.merge(
                engine.ticks.map { true },
                saved.filterNotNull().map { list -> list.map { it.id to it.status } }.distinctUntilChanged().map { false },
            ).conflate().collect { beat ->
                val list = saved.value ?: return@collect
                val onBeat = beat && beats.next()
                // A beat left out, unless a change came just before it and was dropped for it.
                val statuses = list.map { it.id to it.status }
                if (beat && !onBeat && statuses == renderedStatuses) return@collect
                renderedStatuses = statuses
                // A beat with nothing running and nothing new: the app only sits there.
                if (list === rendered && postedHost == null && list.none { it.status in progressStates }) return@collect
                rendered = list
                val live = engine.live.value
                widget.onChange(list, live)
                render(list, live, progress = onBeat)
            }
        }
    }

    private val hostEnded = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** A background job that showed the summary has ended: it goes, unless something is still under way. */
    fun onHostEnded() {
        hostEnded.tryEmit(Unit)
    }

    /** Returns how many notifications were posted. */
    private fun render(list: List<DownloadEntity>, live: Map<Long, LiveStats>, progress: Boolean = true): Int {
        var updates = 0
        val ids = list.map { it.id }.toSet()
        (shown - ids).forEach { notifications.cancelAll(it) }
        shown.retainAll(ids)
        posted.keys.retainAll(ids)
        lastStatus.keys.retainAll(ids)
        lastCompletedAt.keys.retainAll(ids)

        for (d in list) {
            val previous = lastStatus[d.id]
            val previousCompletedAt = lastCompletedAt[d.id]
            lastStatus[d.id] = d.status
            lastCompletedAt[d.id] = d.completedAt
            // A paused download leaves the shade (paused in the app or from its notification), and
            // isn't put back when the app or the phone starts again: it is resumed in the app.
            val inProgress = d.status in progressStates
            // A problem that is over (retried, or another link given) isn't announced any more.
            if (previous in problemStates && d.status != previous) notifications.cancelResult(d.id)
            if (!inProgress) posted.remove(d.id)
            when {
                inProgress -> {
                    val stats = live[d.id]
                    val key = progressKey(d, stats)
                    // Between beats only a download not shown yet, or one whose status changed, is drawn.
                    val due = progress || posted[d.id]?.substringBefore('|') != d.status.name
                    if (due && posted[d.id] != key) {
                        notifications.showProgress(d, stats)
                        posted[d.id] = key
                        updates++
                    }
                    shown += d.id
                }
                d.status == DownloadStatus.COMPLETED -> if (finishedJustNow(d, previous, previousCompletedAt)) {
                    notifications.showFinished(d)
                    shown += d.id
                    updates++
                } else if (previous != DownloadStatus.COMPLETED) {
                    notifications.cancelProgress(d.id)
                }
                d.status == DownloadStatus.FAILED -> if (previous != null && previous != DownloadStatus.FAILED) {
                    notifications.showFailed(d)
                    shown += d.id
                    updates++
                }
                d.status == DownloadStatus.QUARANTINED -> if (previous != null && previous != DownloadStatus.QUARANTINED) {
                    notifications.showMismatch(d)
                    shown += d.id
                    updates++
                }
                previous != d.status -> notifications.cancelProgress(d.id)
            }
        }

        val active = list.filter { it.status.isTransferring }
        if (active.isNotEmpty()) {
            val speed = active.sumOf { live[it.id]?.bytesPerSecond ?: 0 }
            // As the summary card on screen: the longest of the downloads' steady times left.
            val etas = active.map { live[it.id]?.etaSeconds }
            val eta = if (speed > 0 && etas.all { it != null }) etas.maxOf { it ?: 0 } else null
            val key = "${active.size}|$speed|$eta|${notifications.speedFormat}"
            // Android drops a burst of more than about five updates a second: the summary waits a beat then.
            if (key != postedHost && (progress || postedHost == null) && updates < SUMMARY_UPDATE_LIMIT) {
                notifications.updateHost(active.size, speed, eta)
                postedHost = key
                updates++
            }
        } else if (list.none { it.status in progressStates }) {
            if (postedHost != null) notifications.cancelHost()
            postedHost = null
        } else {
            // Nothing is actively downloading, but torrents are seeding or downloads are waiting.
            val seeding = list.filter { it.status == DownloadStatus.SEEDING }
            val waiting = list.count { it.status.isWaitingForCondition }
            val uploadBps = seeding.sumOf { live[it.id]?.uploadBytesPerSecond ?: 0L }
            val key = "idle|${seeding.size}|$uploadBps|$waiting|${notifications.speedFormat}"
            if (key != postedHost && (progress || postedHost == null) && updates < SUMMARY_UPDATE_LIMIT) {
                notifications.updateHostIdle(seeding.size, uploadBps, waiting)
                postedHost = key
                updates++
            }
        }
        return updates
    }

    /**
     * A transition seen here, or a download so quick that it was first seen already finished
     * (it started and ended between two renders). Stopping a re-shared torrent whose [completedAt]
     * was already set before doesn't announce completion a second time.
     */
    private fun finishedJustNow(d: DownloadEntity, previous: DownloadStatus?, previousCompletedAt: Long?): Boolean = when (previous) {
        DownloadStatus.COMPLETED -> false
        null -> (d.completedAt ?: 0) >= startedAtMs
        else -> previousCompletedAt == null || (d.completedAt != null && d.completedAt != previousCompletedAt)
    }

    private fun progressKey(d: DownloadEntity, live: LiveStats?): String {
        val done = maxOf(d.downloadedBytes, live?.downloadedBytes ?: 0)
        val total = live?.totalBytes ?: d.totalBytes
        return "${d.status}|${d.fileName}|$done|$total|${live?.bytesPerSecond}|${live?.etaSeconds}|${live?.uploadBytesPerSecond}|${notifications.speedFormat}"
    }

    private companion object {
        const val SUMMARY_UPDATE_LIMIT = 5
        val problemStates = setOf(DownloadStatus.FAILED, DownloadStatus.QUARANTINED)
        val progressStates = setOf(
            DownloadStatus.CONNECTING,
            DownloadStatus.DOWNLOADING,
            DownloadStatus.PROCESSING,
            DownloadStatus.WAITING_FOR_NETWORK,
            DownloadStatus.WAITING_FOR_CHARGER,
            DownloadStatus.WAITING_FOR_BATTERY,
            DownloadStatus.WAITING_FOR_HOURS,
            DownloadStatus.WAITING_FOR_VPN,
            DownloadStatus.SEEDING,
            DownloadStatus.VERIFYING,
            DownloadStatus.PUBLISHING,
        )
    }
}

/**
 * Which of the engine's once-a-second beats progress is redrawn on: each one while the phone is in
 * use, every [SCREEN_OFF_BEATS]th while its screen is off, when each would only wake the system's
 * notifications and the launcher for nobody to see. A download that ends or stops doesn't wait for one.
 */
internal class ProgressBeats(private val screenOn: () -> Boolean) {
    private var skipped = 0

    /** Whether progress is redrawn on this beat. */
    fun next(): Boolean {
        if (!screenOn() && ++skipped < SCREEN_OFF_BEATS) return false
        skipped = 0
        return true
    }

    private companion object {
        const val SCREEN_OFF_BEATS = 15
    }
}
