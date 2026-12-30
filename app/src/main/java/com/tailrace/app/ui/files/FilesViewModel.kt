package com.tailrace.app.ui.files

import com.tailrace.app.util.launchAction
import com.tailrace.app.data.repository.deleteBatch
import com.tailrace.app.data.repository.BatchDeleteState
import com.tailrace.app.data.repository.BatchDeleteEffect
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.IntentSender
import com.tailrace.app.data.repository.DeleteResult
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.FilesRepository
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.CategoryUsage
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.SortOrder
import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.domain.model.StoredFile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** One segment of the storage bar. [category] is null for the "Other" bucket. */
data class StorageSegment(val category: FileCategory?, val bytes: Long)

data class StorageChart(val usedBytes: Long, val totalBytes: Long, val segments: List<StorageSegment>) {
    val freeBytes: Long get() = (totalBytes - usedBytes).coerceAtLeast(0)
}

sealed interface FilesUiState {
    data object Loading : FilesUiState

    data class Ready(
        val query: String,
        val storage: StorageChart,
        val categories: List<CategoryUsage>,
        val recent: List<StoredFile>,
        val hasNoFiles: Boolean,
        /** All files matching [query] regardless of [selectedCategory], for the full-screen search bar. */
        val searchResults: List<StoredFile> = recent,
        /** Category tile the recent list is filtered by, if any. */
        val selectedCategory: FileCategory? = null,
        /**
         * Checked files while selecting, null otherwise. Only files in [recent]: anything checked
         * and then hidden by a category or search is never counted or deleted.
         */
        val selection: Set<Long>? = null,
        val sort: SortOrder = SortOrder.NEWEST,
    ) : FilesUiState {
        val selecting: Boolean get() = selection != null

        val allSelected: Boolean get() = selection != null && recent.isNotEmpty() && selection.size == recent.size
    }
}

/** Grid order from the design. */
val CategoryGridOrder = listOf(
    FileCategory.VIDEO,
    FileCategory.DOCUMENT,
    FileCategory.IMAGE,
    FileCategory.APP,
    FileCategory.ARCHIVE,
    FileCategory.AUDIO,
)

/**
 * The bar shows the three largest categories, then everything else used on the device as
 * "Other", then free space. Four colored segments at most, so each keeps a distinct lightness.
 */
fun storageChart(summary: StorageSummary, namedSegments: Int = 3): StorageChart {
    val top = summary.byCategory.filter { it.bytes > 0 }.sortedByDescending { it.bytes }.take(namedSegments)
    val other = (summary.usedBytes - top.sumOf { it.bytes }).coerceAtLeast(0)
    val segments = top.map { StorageSegment(it.category, it.bytes) } +
        listOfNotNull(StorageSegment(null, other).takeIf { other > 0 })
    return StorageChart(summary.usedBytes, summary.totalBytes, segments)
}

fun buildFilesUiState(
    summary: StorageSummary,
    files: List<StoredFile>,
    query: String,
    category: FileCategory? = null,
    selected: Set<Long>? = null,
    sort: SortOrder = SortOrder.NEWEST,
): FilesUiState.Ready {
    val needle = query.trim()
    val usage = summary.byCategory.associateBy { it.category }
    val matchingQuery = files
        .filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) }
        .sortedWith(sort.fileComparator())
    val recent = matchingQuery.filter { category == null || it.category == category }
    return FilesUiState.Ready(
        query = query,
        storage = storageChart(summary),
        categories = CategoryGridOrder.map { usage[it] ?: CategoryUsage(it, 0, 0) },
        recent = recent,
        hasNoFiles = files.isEmpty(),
        searchResults = matchingQuery,
        selectedCategory = category,
        selection = selected?.intersect(recent.mapTo(HashSet()) { it.downloadId }),
        sort = sort,
    )
}

private fun SortOrder.fileComparator(): Comparator<StoredFile> = when (this) {
    SortOrder.NEWEST -> compareByDescending<StoredFile> { it.completedAt }
    SortOrder.OLDEST -> compareBy<StoredFile> { it.completedAt }
    SortOrder.NAME -> compareBy<StoredFile, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
    SortOrder.SIZE -> compareByDescending<StoredFile> { it.sizeBytes }
}.thenBy { it.downloadId }

sealed interface FilesEffect {
    data class Deleted(val name: String, val fileLeftOnDevice: Boolean = false, val fileKept: Boolean = false) : FilesEffect
    data class RequestConsent(val file: StoredFile, val request: IntentSender) : FilesEffect

    /** The result of deleting the selection, or a consent request to continue it. */
    data class BatchDelete(val effect: BatchDeleteEffect) : FilesEffect
}

/** The "Compute hash" dialog for one file. */
data class HashDialogState(
    val downloadId: Long,
    val fileName: String,
    val algorithm: HashAlgorithm = HashAlgorithm.Default,
    /** 0..1 while computing. */
    val progress: Float? = null,
    val result: String? = null,
    val failed: Boolean = false,
)

@HiltViewModel
class FilesViewModel @Inject constructor(
    repository: FilesRepository,
    private val downloads: DownloadRepository,
) : ViewModel() {
    private val query = MutableStateFlow("")
    private val category = MutableStateFlow<FileCategory?>(null)
    private val sort = MutableStateFlow(SortOrder.NEWEST)

    /** Checked ids while selecting (null when not). May hold files a filter now hides. */
    private val selected = MutableStateFlow<Set<Long>?>(null)
    private val effectChannel = Channel<FilesEffect>(Channel.BUFFERED)
    val effects: Flow<FilesEffect> = effectChannel.receiveAsFlow()
    private val _hashDialog = MutableStateFlow<HashDialogState?>(null)
    val hashDialog: StateFlow<HashDialogState?> = _hashDialog.asStateFlow()
    private var hashJob: Job? = null

    /** Pending file awaiting MediaStore delete consent; survives activity recreation. */
    private var pendingConsentFile: StoredFile? = null

    fun onConsentApproved() {
        val file = pendingConsentFile ?: return
        pendingConsentFile = null
        delete(file, deleteFile = true, afterConsent = true)
    }

    val state: StateFlow<FilesUiState> =
        combine(
            combine(repository.storage, repository.recentFiles, query, category, selected) { storage, files, query, category, selected ->
                { sort: SortOrder -> buildFilesUiState(storage, files, query, category, selected, sort) }
            },
            sort,
        ) { build, sort ->
            build(sort)
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), FilesUiState.Loading)

    fun setQuery(value: String) {
        query.value = value
    }

    fun setSort(value: SortOrder) {
        sort.value = value
    }

    fun toggleCategory(value: FileCategory) {
        category.update { if (it == value) null else value }
    }

    /**
     * Deletes the download entry and, with [deleteFile], the file too (which may first need the
     * user's consent); without it the file stays where it was saved.
     */
    fun delete(file: StoredFile, deleteFile: Boolean, afterConsent: Boolean = false) {
        viewModelScope.launchAction("Delete") {
            when (val result = downloads.delete(file.downloadId, askUser = !afterConsent, deleteFile = deleteFile)) {
                is DeleteResult.Done -> effectChannel.send(FilesEffect.Deleted(file.name, result.fileLeftOnDevice, fileKept = !deleteFile))
                is DeleteResult.NeedsConsent -> {
                    pendingConsentFile = file
                    effectChannel.send(FilesEffect.RequestConsent(file, result.request))
                }
            }
        }
    }

    // region Selecting several files

    private fun ready(): FilesUiState.Ready? = state.value as? FilesUiState.Ready

    /** Long press: start selecting, with this file checked. */
    fun startSelection(id: Long) {
        // Found by the search, which looks in all of them: a category it isn't in would hide it, checked.
        if (ready()?.recent?.none { it.downloadId == id } == true) category.value = null
        selected.value = setOf(id)
    }

    fun toggleSelected(id: Long) {
        val visible = ready()?.recent?.mapTo(HashSet()) { it.downloadId }.orEmpty()
        selected.update { current ->
            val next = current.orEmpty().intersect(visible).let { if (id in it) it - id else it + id }
            // Unchecking the last file ends selecting.
            next.ifEmpty { null }
        }
    }

    /** Checks every file in the list, or clears them all when they already are. */
    fun toggleSelectAll() {
        val ready = ready() ?: return
        selected.value = if (ready.allSelected) emptySet() else ready.recent.mapTo(HashSet()) { it.downloadId }
    }

    fun exitSelection() {
        selected.value = null
    }

    /** Deletes the checked files in the list (after the user confirmed), with [deleteFiles] the files too. */
    fun deleteSelected(deleteFiles: Boolean) {
        val ids = ready()?.selection?.toList().orEmpty()
        if (ids.isEmpty()) return
        selected.value = null
        deleteBatch(BatchDeleteState(ids, deleteFiles = deleteFiles), askUser = true)
    }

    /** The user approved deleting files the app no longer owns: finish those, without asking again. */
    fun consentGiven(remaining: BatchDeleteState) = deleteBatch(remaining, askUser = false)

    private fun deleteBatch(batch: BatchDeleteState, askUser: Boolean) {
        viewModelScope.launchAction("Delete") { effectChannel.send(FilesEffect.BatchDelete(downloads.deleteBatch(batch, askUser))) }
    }

    // endregion

    fun openHashDialog(file: StoredFile) {
        _hashDialog.value = HashDialogState(file.downloadId, file.name)
    }

    fun setHashAlgorithm(algorithm: HashAlgorithm) {
        hashJob?.cancel()
        _hashDialog.update { it?.copy(algorithm = algorithm, progress = null, result = null, failed = false) }
    }

    fun computeHash() {
        val dialog = _hashDialog.value ?: return
        hashJob?.cancel()
        _hashDialog.update { it?.copy(progress = 0f, result = null, failed = false) }
        hashJob = viewModelScope.launch {
            val result = try {
                downloads.computeHash(dialog.downloadId, dialog.algorithm) { p ->
                    // The last word of a check that was just called off must not start the bar again.
                    _hashDialog.update {
                        if (it?.progress != null && it.downloadId == dialog.downloadId && it.algorithm == dialog.algorithm) it.copy(progress = p) else it
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Unreadable file (moved, deleted, access revoked): reported as a failure.
                null
            }
            _hashDialog.update { it?.copy(progress = null, result = result, failed = result == null) }
        }
    }

    fun dismissHashDialog() {
        hashJob?.cancel()
        _hashDialog.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
