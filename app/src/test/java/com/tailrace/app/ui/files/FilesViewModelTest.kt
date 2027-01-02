package com.tailrace.app.ui.files

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.repository.BatchDeleteResult
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.FilesRepository
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.domain.model.StoredFile
import com.tailrace.app.ui.newdownload.BatchDownloadViewModelTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FilesViewModelTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun file(id: Long, name: String, category: FileCategory) = StoredFile(id, name, category, 10, Instant.ofEpochSecond(id), "/Download")
    private val list = MutableStateFlow(
        listOf(file(1, "a.mp4", FileCategory.VIDEO), file(2, "b.mp4", FileCategory.VIDEO), file(3, "c.pdf", FileCategory.DOCUMENT)),
    )
    private val files = object : FilesRepository {
        override val recentFiles = list
        override val storage = flowOf(StorageSummary(0, 100, emptyList()))
    }
    private val deleted = mutableListOf<List<Long>>()
    private val downloads = object : DownloadRepository by BatchDownloadViewModelTest.RecordingRepository() {
        override suspend fun deleteAll(ids: List<Long>, askUser: Boolean, deleteFile: Boolean): BatchDeleteResult {
            deleted += ids
            return BatchDeleteResult(ids.size)
        }
    }
    private val viewModel by lazy { FilesViewModel(files, downloads).also { opened += it; scope.launch { it.state.collect {} } } }

    private val opened = mutableListOf<ViewModel>()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        // What still watches goes first: it would ask for the main thread after that is taken away.
        scope.cancel()
        opened.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    private suspend fun ready(what: (FilesUiState.Ready) -> Boolean): FilesUiState.Ready =
        withTimeout(5_000) { viewModel.state.first { it is FilesUiState.Ready && what(it) } as FilesUiState.Ready }

    @Test
    fun aFileFoundInAnotherCategoryIsShownWhenItIsChecked() = runBlocking<Unit> {
        ready { it.recent.size == 3 }
        viewModel.toggleCategory(FileCategory.DOCUMENT)
        ready { it.recent.size == 1 }
        viewModel.startSelection(1)
        val state = ready { it.selection == setOf(1L) }
        assertNull(state.selectedCategory)
        assertEquals(3, state.recent.size)
    }

    @Test
    fun onlyCheckedFilesOnScreenAreDeleted() = runBlocking<Unit> {
        ready { it.recent.size == 3 }
        viewModel.startSelection(1)
        ready { it.selection == setOf(1L) }
        viewModel.toggleSelected(3)
        ready { it.selection == setOf(1L, 3L) }
        viewModel.toggleCategory(FileCategory.VIDEO)
        ready { it.selection == setOf(1L) }
        viewModel.deleteSelected(deleteFiles = true)
        withTimeout(5_000) { viewModel.effects.first() }
        assertEquals(listOf(listOf(1L)), deleted)
        ready { !it.selecting }
    }

    @Test
    fun uncheckingTheLastFileEndsSelecting() = runBlocking<Unit> {
        ready { it.recent.size == 3 }
        viewModel.toggleSelectAll()
        assertTrue(ready { it.selecting }.allSelected)
        viewModel.toggleSelectAll()
        assertEquals(emptySet<Long>(), ready { it.selection?.isEmpty() == true }.selection)
        viewModel.toggleSelected(2)
        ready { it.selection == setOf(2L) }
        viewModel.toggleSelected(2)
        ready { !it.selecting }
    }
}
