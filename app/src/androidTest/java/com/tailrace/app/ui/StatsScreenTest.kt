package com.tailrace.app.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.stats.StatsScreen
import com.tailrace.app.ui.stats.Statistics
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Statistics: what they show, and deleting them (asked first, undone from the snackbar). */
class StatsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2026, 11, 24)

    private fun done(id: Long, name: String, bytes: Long) = Download(
        id = id, url = "https://cdn.example.com/$name", fileName = name, category = FileCategory.VIDEO, status = DownloadStatus.COMPLETED,
        totalBytes = bytes, downloadedBytes = bytes, createdAt = Instant.parse("2026-11-24T10:00:00Z"),
        startedAt = Instant.parse("2026-11-24T10:00:00Z"), completedAt = Instant.parse("2026-11-24T10:00:10Z"),
    )

    @Test
    fun theNumbersShowAndDeletingThemIsAskedFirstAndCanBeUndone() {
        val stats = Statistics.of(listOf(done(1, "film.mp4", 700_000_000), done(2, "clip.mp4", 3_000_000)), today, ZoneOffset.UTC)
        var deleted = 0
        var undone = 0
        compose.setContent { PreviewTheme { StatsScreen(stats, onBack = {}, onDelete = { deleted++ }, onUndoDelete = { undone++ }) } }
        compose.onNodeWithText("Largest file").assertExists()
        compose.onAllNodesWithText("film.mp4")[0].assertExists()
        compose.onNodeWithText("All your finished downloads").assertExists()

        compose.onNodeWithContentDescription("Delete statistics").performClick()
        compose.onNodeWithText("Delete statistics?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, deleted)

        compose.onNodeWithContentDescription("Delete statistics").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(1, deleted)
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertEquals(1, undone)
    }

    @Test
    fun afterDeletingItSaysSinceWhen() {
        val since = Instant.parse("2026-11-24T12:00:00Z")
        val stats = Statistics.of(listOf(done(1, "film.mp4", 700_000_000)), today, ZoneOffset.UTC, since)
        compose.setContent { PreviewTheme { StatsScreen(stats, onBack = {}) } }
        compose.onNodeWithText("Nothing new yet").assertExists()
        compose.onNodeWithContentDescription("Delete statistics").assertDoesNotExist()
    }
}
