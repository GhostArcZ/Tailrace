package com.tailrace.app.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.engine.TimeSource
import com.tailrace.app.util.launchAction
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class StatsViewModel @Inject constructor(
    repository: DownloadRepository,
    private val settings: SettingsRepository,
    private val time: TimeSource,
) : ViewModel() {
    val state: StateFlow<Statistics?> = combine(
        // Of the finished ones only, and only when they change: the list comes anew every second while anything downloads.
        repository.downloads.map { all -> all.filter(Statistics::counts) }.distinctUntilChanged(),
        settings.settings.map { it.statsSince to it.adsBlockedCount }.distinctUntilChanged(),
    ) { downloads, (since, adsBlocked) ->
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(time.nowMs()).atZone(zone).toLocalDate()
        Statistics.of(downloads, today, zone, since?.let(Instant::ofEpochMilli), adsBlocked)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /** What [delete] replaced, for its undo. */
    private var before: Long? = null
    private var beforeAdsBlocked: Long = 0L

    /** Statistics start again from now. No download or file is touched. */
    fun delete() {
        before = state.value?.since?.toEpochMilli()
        beforeAdsBlocked = state.value?.adsBlocked ?: 0L
        viewModelScope.launchAction("delete statistics") {
            settings.setStatsSince(time.nowMs())
            settings.setAdsBlockedCount(0L)
        }
    }

    fun undoDelete() {
        viewModelScope.launchAction("undo deleting statistics") {
            settings.setStatsSince(before)
            settings.setAdsBlockedCount(beforeAdsBlocked)
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
