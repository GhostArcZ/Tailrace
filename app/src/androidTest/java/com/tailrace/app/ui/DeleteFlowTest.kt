package com.tailrace.app.ui

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.components.DeleteDownloadDialog
import com.tailrace.app.ui.components.DeleteSelectedDialog
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.details.DetailsEvent
import com.tailrace.app.ui.details.DetailsScreen
import com.tailrace.app.ui.details.DetailsUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Deleting a download deletes its saved file too. A tick box, "Keep the file on my device", makes it
 * remove only the download and leave the file where it is.
 */
class DeleteFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showSelectionDialog(saved: Int, unfinished: Int, onConfirm: (Boolean) -> Unit) {
        compose.setContent {
            PreviewTheme { DeleteSelectedDialog(savedFiles = saved, unfinished = unfinished, onConfirm = onConfirm, onDismiss = {}) }
        }
    }

    @Test
    fun deletingSavedFilesDeletesThemUnlessKeepIsTicked() {
        var asked: Boolean? = null
        showSelectionDialog(saved = 2, unfinished = 0) { asked = it }
        compose.onNodeWithText("Keep the saved files on my device").assertExists()
        compose.onNodeWithText("will be deleted from your device.", substring = true).assertExists()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(true, asked)
    }

    @Test
    fun tickingKeepLeavesTheFilesOnTheDevice() {
        var asked: Boolean? = null
        showSelectionDialog(saved = 1, unfinished = 0) { asked = it }
        compose.onNodeWithText("Keep the saved file on my device").performClick()
        compose.onNodeWithText("The file stays on your device.", substring = true).assertExists()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(false, asked)
    }

    @Test
    fun unfinishedDownloadsHaveNoFileToKeepSoNoTickBox() {
        var asked: Boolean? = null
        showSelectionDialog(saved = 0, unfinished = 2) { asked = it }
        compose.onNodeWithText("Keep the", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Delete").performClick()
        // Nothing saved to keep: their data is deleted.
        assertEquals(true, asked)
    }

    private val finished = SampleData.downloads()
        .first { it.status == DownloadStatus.COMPLETED }
        .copy(fileLocation = "content://downloads/saved/1")

    private fun showDetails(onEvent: (DetailsEvent) -> Unit) {
        compose.setContent {
            PreviewTheme { DetailsScreen(state = DetailsUiState.Ready(finished, changeLink = null), onEvent = onEvent, onBack = {}) }
        }
    }

    @Test
    fun aFinishedDownloadHasDeleteNextToOpenInsteadOfAnotherShare() {
        showDetails {}
        compose.onNodeWithText("Open").assertExists()
        compose.onNodeWithText("Delete").assertExists()
        compose.onNodeWithText("Share").assertDoesNotExist()
    }

    private val confirmButton = hasText("Delete") and hasAnyAncestor(isDialog())

    @Test
    fun deletingFromDetailsDeletesTheFileUnlessKeepIsTicked() {
        val events = mutableListOf<DetailsEvent>()
        showDetails { events += it }
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete download?").assertExists()
        compose.onNodeWithText("will be deleted from your device.", substring = true).assertExists()
        compose.onNode(confirmButton).performClick()
        assertEquals(listOf<DetailsEvent>(DetailsEvent.ConfirmDelete(deleteFile = true)), events)
    }

    @Test
    fun tickingKeepInDetailsLeavesTheFile() {
        val events = mutableListOf<DetailsEvent>()
        showDetails { events += it }
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Keep the file on my device").performClick()
        compose.onNodeWithText("The file stays on your device.", substring = true).assertExists()
        compose.onNode(confirmButton).performClick()
        assertEquals(listOf<DetailsEvent>(DetailsEvent.ConfirmDelete(deleteFile = false)), events)
    }

    @Test
    fun aDownloadWithNoSavedFileHasNothingToKeep() {
        var asked: Boolean? = null
        compose.setContent {
            PreviewTheme {
                DeleteDownloadDialog(fileName = "partial.iso", savedFile = false, onConfirm = { asked = it }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Keep the", substring = true).assertDoesNotExist()
        compose.onNodeWithText("partial data", substring = true).assertExists()
        compose.onNode(confirmButton).performClick()
        assertEquals(true, asked)
    }
}
