package com.tailrace.app.ui.downloads

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.newdownload.BatchDownloadViewModelTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DownloadsViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings by lazy { SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") }) }
    private val recorded = BatchDownloadViewModelTest.RecordingRepository()
    private val paused = mutableListOf<Set<Long>?>()
    private val repository = object : DownloadRepository by recorded {
        override suspend fun pauseAll(ids: Collection<Long>?) {
            paused += ids?.toSet()
        }
    }

    private fun download(id: Long, status: DownloadStatus) =
        Download(id, "https://a.example/$id.bin", "$id.bin", FileCategory.OTHER, status, 5, 1, createdAt = Instant.now())

    private fun viewModel() = DownloadsViewModel(repository, settings).also { opened += it; scope.launch { it.state.collect {} } }

    private suspend fun DownloadsViewModel.ready(what: (DownloadsUiState.Ready) -> Boolean): DownloadsUiState.Ready =
        withTimeout(5_000) { state.first { it is DownloadsUiState.Ready && what(it) } as DownloadsUiState.Ready }

    private val opened = mutableListOf<ViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        recorded.existing.value = listOf(download(1, DownloadStatus.DOWNLOADING), download(2, DownloadStatus.FAILED))
    }

    @After
    fun tearDown() {
        // What still watches goes first: it would ask for the main thread after that is taken away.
        scope.cancel()
        opened.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    @Test
    fun theFilterIsThereAgainNextTime() = runBlocking<Unit> {
        val first = viewModel()
        first.ready { it.visibleIds.size == 2 }
        first.onEvent(DownloadsEvent.SetFilter(DownloadFilter.FAILED))
        first.ready { it.visibleIds.toList() == listOf(2L) }
        withTimeout(5_000) { settings.downloadsList.first { it.filter == DownloadFilter.FAILED.name } }
        assertEquals(DownloadFilter.FAILED, viewModel().ready { true }.filter)
    }

    @Test
    fun onlyCheckedRowsOnScreenArePaused() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.ready { it.visibleIds.size == 2 }
        viewModel.onEvent(DownloadsEvent.StartSelection(1))
        viewModel.ready { it.selection == setOf(1L) }
        viewModel.onEvent(DownloadsEvent.PauseSelected)
        assertEquals(listOf<Set<Long>?>(setOf(1L)), paused)
        viewModel.ready { it.selection == null }
    }
}
