package com.tailrace.app.ui.downloads

import com.tailrace.app.util.launchAction
import com.tailrace.app.data.repository.BatchDeleteEffect
import com.tailrace.app.data.repository.BatchDeleteState
import com.tailrace.app.data.repository.deleteBatch
import kotlinx.coroutines.flow.update
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.SortOrder
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

sealed interface DownloadsEvent {
    data class SetFilter(val filter: DownloadFilter) : DownloadsEvent
    data class SetQuery(val query: String) : DownloadsEvent
    data class SetSort(val sort: SortOrder) : DownloadsEvent
    data class Pause(val id: Long) : DownloadsEvent
    data class Resume(val id: Long) : DownloadsEvent
    data class Retry(val id: Long) : DownloadsEvent

    /** A torrent stops uploading to others and is finished. */
    data class StopSharing(val id: Long) : DownloadsEvent

    /** A finished torrent starts again: it shares with others (seeds) until paused. */
    data class StartSharing(val id: Long) : DownloadsEvent

    /** A row was swiped away (or "Delete" chosen from its actions): ask whether to delete it. */
    data class RequestDelete(val id: Long) : DownloadsEvent

    /** The question was dismissed: the row stays. */
    data object CancelDeleteRequest : DownloadsEvent

    /** The user confirmed the question for one row; [deleteFile]: its saved file too. */
    data class DeleteOne(val id: Long, val deleteFile: Boolean) : DownloadsEvent

    /** Long press: start selecting, with this row checked. */
    data class StartSelection(val id: Long) : DownloadsEvent
    data class ToggleSelected(val id: Long) : DownloadsEvent

    /** Checks every row on screen, or clears them all when they already are. */
    data object ToggleSelectAll : DownloadsEvent
    data object ExitSelection : DownloadsEvent

    /** Pauses the checked rows that are running or waiting to. */
    data object PauseSelected : DownloadsEvent

    /** Resumes the checked rows that are paused, and retries those that failed. */
    data object ResumeSelected : DownloadsEvent

    /** Pauses every download that is running or waiting to. */
    data object PauseAll : DownloadsEvent

    /** Resumes every paused download. */
    data object ResumeAll : DownloadsEvent

    /** Deletes the checked rows on screen (after the user confirmed); [deleteFiles]: their saved files too. */
    data class DeleteSelected(val deleteFiles: Boolean) : DownloadsEvent

    /** The waiting downloads were put in this order (the Queue sheet). */
    data class Reorder(val ids: List<Long>) : DownloadsEvent

    /** The user approved deleting files the app no longer owns: finish those. */
    data class ConsentGiven(val remaining: BatchDeleteState) : DownloadsEvent
}

sealed interface DownloadsEffect {
    /** The result of deleting the selection, or a consent request to continue it. */
    data class BatchDelete(val effect: BatchDeleteEffect) : DownloadsEffect
}

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val repository: DownloadRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private data class ListChoice(val filter: DownloadFilter, val sort: SortOrder)

    /** The filter and order, as they were left last time; null until that has been read. */
    private val choice = MutableStateFlow<ListChoice?>(null)
    private val query = MutableStateFlow("")

    /** Checked ids while selecting (null when not). May hold rows a filter now hides. */
    private val selected = MutableStateFlow<Set<Long>?>(null)
    private val effectChannel = Channel<DownloadsEffect>(Channel.BUFFERED)

    val effects: Flow<DownloadsEffect> = effectChannel.receiveAsFlow()

    /** The row the delete question is about, while it is being asked. */
    private val deleteRequestId = MutableStateFlow<Long?>(null)
    val deleteRequest: StateFlow<Long?> = deleteRequestId

    val state: StateFlow<DownloadsUiState> =
        combine(repository.downloads, choice.filterNotNull(), query, selected) { downloads, choice, query, selected ->
            buildDownloadsUiState(downloads, choice.filter, query, Instant.now(), ZoneId.systemDefault(), selected, choice.sort)
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DownloadsUiState.Loading)

    /** The speed card's graph. */
    val recentSpeeds: StateFlow<List<Long>> =
        repository.recentSpeeds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    init {
        viewModelScope.launch {
            val left = settings.downloadsList.first()
            choice.value = ListChoice(when (left.filter) {
                // Versions before 1.13 had one for what waits, now part of Active.
                "QUEUED" -> DownloadFilter.ACTIVE
                else -> DownloadFilter.entries.firstOrNull { it.name == left.filter } ?: DownloadFilter.ALL
            }, left.sort)
        }
    }

    fun onEvent(event: DownloadsEvent) {
        when (event) {
            is DownloadsEvent.SetFilter -> {
                choice.update { it?.copy(filter = event.filter) }
                viewModelScope.launchAction("Keep filter") { settings.setDownloadsFilter(event.filter.name) }
            }
            is DownloadsEvent.SetQuery -> query.value = event.query
            is DownloadsEvent.SetSort -> {
                choice.update { it?.copy(sort = event.sort) }
                viewModelScope.launchAction("Keep order") { settings.setDownloadsSort(event.sort) }
            }
            DownloadsEvent.PauseAll -> viewModelScope.launchAction("PauseAll") { repository.pauseAll() }
            DownloadsEvent.ResumeAll -> viewModelScope.launchAction("ResumeAll") { repository.resumeAll() }
            DownloadsEvent.PauseSelected -> onSelection("PauseSelected") { repository.pauseAll(it) }
            DownloadsEvent.ResumeSelected -> onSelection("ResumeSelected") { repository.resumeAll(it) }
            is DownloadsEvent.Pause -> viewModelScope.launchAction("Pause") { repository.pause(event.id) }
            is DownloadsEvent.StopSharing -> viewModelScope.launchAction("StopSharing") { repository.stopSharing(event.id) }
            is DownloadsEvent.StartSharing -> viewModelScope.launchAction("StartSharing") { repository.startSharing(event.id) }
            is DownloadsEvent.Resume -> viewModelScope.launchAction("Resume") { repository.resume(event.id) }
            is DownloadsEvent.Retry -> viewModelScope.launchAction("Retry") { repository.retry(event.id) }
            is DownloadsEvent.RequestDelete -> deleteRequestId.value = event.id
            DownloadsEvent.CancelDeleteRequest -> deleteRequestId.value = null
            is DownloadsEvent.DeleteOne -> {
                deleteRequestId.value = null
                delete(BatchDeleteState(listOf(event.id), deleteFiles = event.deleteFile), askUser = true)
            }
            is DownloadsEvent.StartSelection -> selected.value = setOf(event.id)
            is DownloadsEvent.ToggleSelected -> selected.update { current ->
                val next = (current.orEmpty().intersect(visibleIds())).let {
                    if (event.id in it) it - event.id else it + event.id
                }
                // Unchecking the last row ends selecting.
                next.ifEmpty { null }
            }
            DownloadsEvent.ToggleSelectAll -> {
                val ready = state.value as? DownloadsUiState.Ready ?: return
                selected.value = if (ready.allSelected) emptySet() else ready.visibleIds.toSet()
            }
            DownloadsEvent.ExitSelection -> selected.value = null
            is DownloadsEvent.DeleteSelected -> {
                val ids = (state.value as? DownloadsUiState.Ready)?.selection?.toList().orEmpty()
                if (ids.isEmpty()) return
                selected.value = null
                delete(BatchDeleteState(ids, deleteFiles = event.deleteFiles), askUser = true)
            }
            is DownloadsEvent.Reorder -> viewModelScope.launchAction("Reorder") { repository.reorderQueue(event.ids) }
            // The user answered: whatever the system didn't delete stays, without asking again.
            is DownloadsEvent.ConsentGiven -> delete(event.remaining, askUser = false)
        }
    }

    /** Runs [action] on the checked rows on screen, and ends selecting. */
    private fun onSelection(what: String, action: suspend (Set<Long>) -> Unit) {
        val ids = (state.value as? DownloadsUiState.Ready)?.selection.orEmpty()
        if (ids.isEmpty()) return
        selected.value = null
        viewModelScope.launchAction(what) { action(ids) }
    }

    private fun visibleIds(): Set<Long> = (state.value as? DownloadsUiState.Ready)?.visibleIds?.toSet().orEmpty()

    private fun delete(batch: BatchDeleteState, askUser: Boolean) {
        viewModelScope.launchAction("Delete") { effectChannel.send(DownloadsEffect.BatchDelete(repository.deleteBatch(batch, askUser))) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
