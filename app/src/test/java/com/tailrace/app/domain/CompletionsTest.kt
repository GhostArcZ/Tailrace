package com.tailrace.app.domain

import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.newlyCompleted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CompletionsTest {
    private val base = SampleData.downloads().first()

    private fun download(id: Long, status: DownloadStatus): Download = base.copy(id = id, status = status)

    @Test
    fun reportsOnlyTransitionsIntoCompleted() = runBlocking {
        val ids = flowOf(
            listOf(download(1, DownloadStatus.DOWNLOADING), download(2, DownloadStatus.COMPLETED)),
            listOf(download(1, DownloadStatus.VERIFYING), download(2, DownloadStatus.COMPLETED)),
            listOf(download(1, DownloadStatus.COMPLETED), download(2, DownloadStatus.COMPLETED)),
            listOf(download(1, DownloadStatus.COMPLETED), download(2, DownloadStatus.COMPLETED)),
        ).newlyCompleted().toList()
        // 2 was already finished at the baseline; 1 finishes once and is reported once.
        assertEquals(listOf(1L), ids)
    }

    @Test
    fun firstListAndReappearingDownloadsAreNotReported() = runBlocking {
        val ids = flowOf(
            listOf(download(1, DownloadStatus.COMPLETED)),
            emptyList(),
            // An undone removal comes back already finished.
            listOf(download(1, DownloadStatus.COMPLETED), download(3, DownloadStatus.COMPLETED)),
        ).newlyCompleted().toList()
        assertEquals(emptyList<Long>(), ids)
    }

    @Test
    fun seedingTorrentReportsCompletionOnceAndNotAgainOnStopSharing() = runBlocking {
        val ids = flowOf(
            listOf(download(1, DownloadStatus.DOWNLOADING)),
            listOf(download(1, DownloadStatus.SEEDING)),
            listOf(download(1, DownloadStatus.COMPLETED)),
        ).newlyCompleted().toList()
        assertEquals(listOf(1L), ids)
    }
}
