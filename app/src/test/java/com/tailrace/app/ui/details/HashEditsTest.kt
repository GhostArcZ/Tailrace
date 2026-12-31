package com.tailrace.app.ui.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.ui.newdownload.BatchDownloadViewModelTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** The hash field on the Details screen: what was typed last is what is saved and checked. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HashEditsTest {
    private val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
    private val did = mutableListOf<String>()
    private var gate: CompletableDeferred<Unit>? = null

    private val repository = object : DownloadRepository by BatchDownloadViewModelTest.RecordingRepository() {
        override fun download(id: Long) = flowOf<Download?>(
            Download(id, "https://a.example/f.bin", "f.bin", FileCategory.OTHER, DownloadStatus.COMPLETED, 5, 5, createdAt = Instant.EPOCH),
        )

        override suspend fun updateHashCheck(id: Long, hashCheck: HashCheck) {
            gate?.await()
            did += "save ${hashCheck.expected}"
        }

        override suspend fun verify(id: Long) {
            did += "verify"
        }
    }

    private val prober = object : LinkProber {
        override suspend fun probe(url: String, session: BrowserSession?): ProbeOutcome = error("not asked")
    }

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
    fun verifyingRightAfterTypingChecksAgainstWhatWasTypedLast() {
        val viewModel = DetailsViewModel(1, repository, prober, scope).also { opened += it }
        scope.launch { viewModel.state.collect {} }
        val busy = CompletableDeferred<Unit>().also { gate = it }
        viewModel.onEvent(DetailsEvent.HashChanged("a"))
        viewModel.onEvent(DetailsEvent.HashChanged("ab"))
        viewModel.onEvent(DetailsEvent.HashChanged("abc"))
        viewModel.onEvent(DetailsEvent.Verify)
        busy.complete(Unit)
        // The one between was never worth saving, and nothing older is saved over the last one.
        assertEquals(listOf("save a", "save abc", "verify"), did)
    }
}
