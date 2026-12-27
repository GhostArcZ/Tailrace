package com.tailrace.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.engine.http.FoundChecksum
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.details.SourceLink
import com.tailrace.app.ui.newdownload.NewDownloadContent
import com.tailrace.app.ui.newdownload.NewDownloadEvent
import com.tailrace.app.ui.newdownload.NewDownloadUiState
import com.tailrace.app.ui.newdownload.ProbeState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

/** Regression tests for NewDownloadSheet checksum expansion and SourceLink completed state. */
class UiPolishTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tappingInsideExpandedChecksumDoesNotCollapseAndDownloadButtonStaysVisible() {
        val hash = "b6967a4c54cdab8a16907be0774af71e5db8198045f91933ebed106ddba22dfb"
        var uiState by mutableStateOf(
            NewDownloadUiState(
                link = "https://example.com/sample.bin",
                fileName = "sample.bin",
                probe = ProbeState.Ready(
                    ProbeResult(
                        finalUrl = "https://example.com/sample.bin",
                        fileName = "sample.bin",
                        mimeType = "application/octet-stream",
                        category = FileCategory.OTHER,
                        totalBytes = 12_582_912L,
                        resumable = true,
                        etag = null,
                        lastModified = null,
                    ),
                ),
                foundChecksum = FoundChecksum(HashAlgorithm.SHA256, hash, "https://example.com/sample.bin.sha256"),
            ),
        )

        compose.setContent {
            PreviewTheme {
                NewDownloadContent(
                    state = uiState,
                    showPasteChip = false,
                    onEvent = { event ->
                        uiState = when (event) {
                            NewDownloadEvent.UseFoundChecksum -> uiState.copy(
                                verifyExpanded = true,
                                hashAlgorithm = HashAlgorithm.SHA256,
                                expectedHash = hash,
                            )
                            NewDownloadEvent.ToggleVerify -> uiState.copy(verifyExpanded = !uiState.verifyExpanded)
                            else -> uiState
                        }
                    },
                    onPasteLink = {},
                    onPasteHash = {},
                    onPickFolder = {},
                    onLater = {},
                )
            }
        }

        // Folded away until asked for.
        compose.onNodeWithText("Use it").assertDoesNotExist()
        compose.onNodeWithText("More options").performClick()
        // Tap "Use it" to expand Verify checksum and prefill the sidecar hash.
        compose.onNodeWithText("Use it").performClick()
        compose.waitForIdle()
        assertTrue(uiState.verifyExpanded)

        // Tapping non-interactive content inside the expanded HashEditor must NOT collapse it.
        compose.onNodeWithText("SHA-256 is the recommended type").performClick()
        compose.waitForIdle()
        assertTrue("Verify checksum collapsed after tapping inside HashEditor", uiState.verifyExpanded)

        // Sticky footer keeps "Download now" visible without scrolling.
        compose.onNodeWithText("Download now").assertIsDisplayed()
    }

    @Test
    fun completedDownloadHidesChangeLinkPromptInSourceLink() {
        val completed = Download(
            id = 1L,
            url = "https://example.com/archive.zip",
            fileName = "archive.zip",
            category = FileCategory.ARCHIVE,
            status = DownloadStatus.COMPLETED,
            totalBytes = 1024L,
            downloadedBytes = 1024L,
            resumable = true,
            createdAt = Instant.now(),
        )
        compose.setContent {
            PreviewTheme {
                SourceLink(download = completed, onChangeLink = {}, onCopyLink = {})
            }
        }
        compose.onNodeWithText("https://example.com/archive.zip").assertIsDisplayed()
        compose.onNodeWithText("Change link").assertDoesNotExist()
    }

    @Test
    fun pausedDownloadStillShowsChangeLinkInSourceLink() {
        val paused = Download(
            id = 2L,
            url = "https://example.com/archive.zip",
            fileName = "archive.zip",
            category = FileCategory.ARCHIVE,
            status = DownloadStatus.PAUSED,
            totalBytes = 1024L,
            downloadedBytes = 512L,
            resumable = true,
            createdAt = Instant.now(),
        )
        compose.setContent {
            PreviewTheme {
                SourceLink(download = paused, onChangeLink = {}, onCopyLink = {})
            }
        }
        compose.onNodeWithText("Change link").assertIsDisplayed()
    }
}
