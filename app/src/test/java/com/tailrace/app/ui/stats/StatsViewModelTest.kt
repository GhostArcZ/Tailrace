package com.tailrace.app.ui.stats

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
class StatsViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings by lazy { SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "s.preferences_pb") }) }
    private val repository = BatchDownloadViewModelTest.RecordingRepository()
    private val now = Instant.parse("2026-11-25T12:00:00Z")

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

    @Test
    fun deletedStatisticsComeBackWithUndo() = runBlocking<Unit> {
        val before = now.minusSeconds(3600)
        repository.existing.value = listOf(
            Download(1, "https://a.example/f", "f", FileCategory.OTHER, DownloadStatus.COMPLETED, 5, 5, createdAt = before, completedAt = before),
        )
        settings.setAdsBlockedCount(7)
        val viewModel = StatsViewModel(repository, settings, time = { now.toEpochMilli() }).also { opened += it }
        scope.launch { viewModel.state.collect {} }
        suspend fun shown(files: Int, ads: Long) = withTimeout(5_000) { viewModel.state.first { it?.files == files && it.adsBlocked == ads } }

        shown(1, 7)
        viewModel.delete()
        shown(0, 0)
        viewModel.undoDelete()
        assertEquals(5L, shown(1, 7)?.totalBytes)
    }
}
