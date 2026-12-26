package com.tailrace.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.stream.StreamContainer
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQuality
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.newdownload.BatchContent
import com.tailrace.app.ui.newdownload.BatchItem
import com.tailrace.app.ui.newdownload.BatchUiState
import com.tailrace.app.ui.newdownload.ProbeState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The sheet for several links: what each says, the count on the button, and ticking. */
class BatchSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private fun ready(name: String, size: Long?) =
        ProbeState.Ready(ProbeResult("https://e.example/$name", name, FileCategory.ARCHIVE, "application/zip", size, true, null, null))

    @Test
    fun theButtonCountsWhatWillStart() {
        val state = BatchUiState(
            items = listOf(
                BatchItem("https://e.example/a.zip", ready("a.zip", 2_000_000), "a.zip"),
                BatchItem("https://e.example/b.zip", ready("b.zip", null), "b.zip", checked = false, duplicate = true),
                BatchItem("https://e.example/c", ProbeState.HttpError(404)),
                BatchItem("https://e.example/d.zip"),
            ),
            folder = "Download",
        )
        var toggled: String? = null
        var started = false
        compose.setContent {
            PreviewTheme { BatchContent(state, onToggle = { toggled = it }, onPickFolder = {}, onConnections = {}, onWifiOnly = {}, onStart = { started = true }) }
        }
        compose.onNodeWithText("Download 4 links").assertExists()
        compose.onNodeWithText("Checking 1 link…").assertExists()
        compose.onNodeWithText("Already in your downloads", substring = true).assertExists()
        compose.onNodeWithText("2.0 MB").assertExists()
        compose.onNodeWithText("Download 1").assertIsEnabled().performClick()
        assertEquals(true, started)
        compose.onNodeWithText("b.zip").performClick()
        assertEquals("https://e.example/b.zip", toggled)
    }

    @Test
    fun nothingToStartLeavesTheButtonOff() {
        val state = BatchUiState(items = listOf(BatchItem("https://e.example/c", ProbeState.Unreachable), BatchItem("https://e.example/d", ProbeState.Unreachable)))
        compose.setContent { PreviewTheme { BatchContent(state, {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Download 0").assertIsNotEnabled()
    }

    private fun stream(name: String, vararg heights: Int) = ProbeState.Stream(
        StreamInfo("https://e.example/$name", heights.map { StreamQuality("${it}p", "u$it", null, it * 1_000L, null, it) }, 60.0, StreamContainer.FRAGMENTED_MP4, false, name),
    )

    @Test
    fun oneQualityIsPickedForAllTheVideos() {
        var state by mutableStateOf(
            BatchUiState(items = listOf(BatchItem("a", stream("a.mp4", 1080, 720), "a.mp4"), BatchItem("b", stream("b.mp4", 1080, 480), "b.mp4")), folder = "Download"),
        )
        compose.setContent {
            PreviewTheme { BatchContent(state, {}, {}, {}, {}, {}, onMaxHeight = { state = state.copy(maxHeight = it) }) }
        }
        compose.onNodeWithText("720p").performScrollTo().performClick()
        assertEquals(720, state.maxHeight)
        // Each row says what it will be saved in: the second has no 720p.
        compose.onNodeWithText("720p ·", substring = true).assertExists()
        compose.onNodeWithText("480p ·", substring = true).assertExists()
        compose.onNodeWithText("Best").performClick()
        assertEquals(null, state.maxHeight)
    }

    @Test
    fun filesAloneOfferNoQuality() {
        val state = BatchUiState(items = listOf(BatchItem("https://e.example/a.zip", ready("a.zip", 2_000_000), "a.zip")), folder = "Download")
        compose.setContent { PreviewTheme { BatchContent(state, {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Video quality").assertDoesNotExist()
    }
}
