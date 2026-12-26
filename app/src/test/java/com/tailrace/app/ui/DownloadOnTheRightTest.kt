package com.tailrace.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.tailrace.app.data.sample.SampleTorrents
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.ui.details.MismatchPanel
import com.tailrace.app.ui.downloads.CopiedLink
import com.tailrace.app.ui.downloads.CopiedLinkCard
import com.tailrace.app.ui.newdownload.NewDownloadContent
import com.tailrace.app.ui.newdownload.NewDownloadUiState
import com.tailrace.app.ui.theme.TailraceTheme
import com.tailrace.app.ui.torrent.AddTorrentContent
import com.tailrace.app.ui.torrent.AddTorrentUiState
import com.tailrace.app.ui.torrent.TorrentPhase
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Wherever a Download button has another beside it, Download is the one on the right. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w400dp-h1200dp")
class DownloadOnTheRightTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun inNewDownload() {
        show { NewDownloadContent(NewDownloadUiState(), onEvent = {}, showPasteChip = false, onPasteLink = {}, onPasteHash = {}, onPickFolder = {}, onLater = {}) }
        assertRightOf(compose.onNodeWithText("Download now"), compose.onNodeWithText("Later"))
    }

    @Test
    fun inAddTorrent() {
        show {
            AddTorrentContent(
                AddTorrentUiState(phase = TorrentPhase.Ready(SampleTorrents.meta), name = SampleTorrents.meta.name),
                onEvent = {}, onPickFolder = {}, onLater = {},
            )
        }
        assertRightOf(compose.onNodeWithText("Download now"), compose.onNodeWithText("Later"))
    }

    @Test
    fun inTheCopiedLinkCard() {
        show { CopiedLinkCard(CopiedLink({}, {})) }
        assertRightOf(compose.onNodeWithText("Download"), compose.onNodeWithContentDescription("Hide the copied link"))
    }

    @Test
    fun whenAFileDoesNotMatchItsChecksum() {
        show { MismatchPanel(HashCheck(expected = "9f86d081884c7d65", computed = "60303ae22b998861"), quarantined = true, onEvent = {}) }
        assertRightOf(compose.onNodeWithText("Re-download"), compose.onNodeWithText("Keep anyway"))
        assertRightOf(compose.onNodeWithText("Keep anyway"), compose.onNodeWithText("Delete"))
    }

    /** On a phone of 360 dp, where the buttons still go side by side. */
    private fun show(content: @Composable () -> Unit) = compose.setContent { TailraceTheme { Box(Modifier.width(360.dp)) { content() } } }

    private fun assertRightOf(download: SemanticsNodeInteraction, other: SemanticsNodeInteraction) {
        val right = download.getUnclippedBoundsInRoot()
        val left = other.getUnclippedBoundsInRoot()
        assertTrue("$right isn't right of $left", right.left >= left.right)
    }
}
