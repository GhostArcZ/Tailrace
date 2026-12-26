package com.tailrace.app.widget

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetUpdaterTest {
    private fun download(done: Long) = DownloadEntity(
        id = 1,
        url = "https://example.com/a.zip",
        fileName = "a.zip",
        category = FileCategory.ARCHIVE,
        status = DownloadStatus.DOWNLOADING,
        connections = 1,
        createdAt = 0,
        folder = "Download",
        downloadedBytes = done,
        totalBytes = 100,
    )

    @Test
    fun aChangeHeldBackIsShownOnceTheIntervalIsUpEvenIfNothingFollows() = runTest {
        var refreshes = 0
        val updater = WidgetUpdater(backgroundScope, nowMs = { testScheduler.currentTime }) { refreshes++ }

        updater.onChange(listOf(download(41)), emptyMap())
        assertEquals("a download starting shows at once", 1, refreshes)

        advanceTimeBy(2_000)
        updater.onChange(listOf(download(42)), emptyMap())
        assertEquals("progress waits for the interval", 1, refreshes)

        // Then the download stalls: no further change comes. 42% is still shown when the time is up.
        advanceTimeBy(WidgetUpdater.MIN_INTERVAL_MS)
        runCurrent()
        assertEquals(2, refreshes)

        // Nothing new: no more refreshes.
        advanceTimeBy(WidgetUpdater.MIN_INTERVAL_MS * 3)
        runCurrent()
        assertEquals(2, refreshes)
    }

    @Test
    fun aDownloadPausedOrResumedElsewhereShowsAtOnce() = runTest {
        var refreshes = 0
        val updater = WidgetUpdater(backgroundScope, nowMs = { testScheduler.currentTime }) { refreshes++ }
        val waiting = download(0).copy(id = 2, status = DownloadStatus.FAILED)

        updater.onChange(listOf(download(41), waiting), emptyMap())
        // "Resume all" belongs on the widget from here on.
        updater.onChange(listOf(download(41), waiting.copy(status = DownloadStatus.PAUSED)), emptyMap())

        assertEquals(2, refreshes)
    }
}
