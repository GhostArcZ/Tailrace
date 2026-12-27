package com.tailrace.app.ui.torrent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tailrace.app.data.sample.SampleTorrents
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.ui.components.PreviewTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Add torrent: a tap on a file or on a folder's box takes it or leaves it out. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w400dp-h2000dp-hdpi")
class AddTorrentTicksTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(AddTorrentUiState())
    private val box = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)

    private fun show(vararg files: TorrentFile) {
        state = AddTorrentUiState(phase = TorrentPhase.Ready(SampleTorrents.meta.copy(name = "Show", files = files.toList())), name = "Show")
        compose.setContent {
            PreviewTheme {
                AddTorrentContent(state, onEvent = { if (it is AddTorrentEvent.Priority) state = state.copy(priorities = state.priorities + it.indices.associateWith { _ -> it.priority }) }, onPickFolder = {})
            }
        }
    }

    private fun priorities() = state.files.map { it.priority }

    @Test
    fun aTapOnAFileLeavesItOutAndTakesItAgain() {
        show(TorrentFile(0, "The.Show.S01E01.mkv", 10), TorrentFile(1, "The.Show.S01E02.mkv", 10))
        val second = compose.onNode(hasText("The.Show.S01E02.mkv") and box)
        second.assertIsOn().performClick()
        assertEquals(listOf(FilePriority.NORMAL, FilePriority.SKIP), priorities())
        // Left out, it has no priority to pick.
        compose.onNodeWithContentDescription("The.Show.S01E02.mkv: Don’t download priority").assertDoesNotExist()
        second.assertIsOff().performClick()
        assertEquals(listOf(FilePriority.NORMAL, FilePriority.NORMAL), priorities())
    }

    @Test
    fun aFolderTickedAgainBringsBackOnlyWhatWasLeftOut() {
        show(TorrentFile(0, "a.mkv", 10), TorrentFile(1, "Extras/b.mkv", 10), TorrentFile(2, "Extras/c.mkv", 10))
        state = state.copy(priorities = mapOf(1 to FilePriority.HIGH, 2 to FilePriority.SKIP))
        val extras = compose.onNode(hasContentDescription("Extras") and box)
        extras.performClick()
        assertEquals(listOf(FilePriority.NORMAL, FilePriority.HIGH, FilePriority.NORMAL), priorities())
        extras.assertIsOn().performClick()
        assertEquals(listOf(FilePriority.NORMAL, FilePriority.SKIP, FilePriority.SKIP), priorities())
        extras.assertIsOff()
    }

    @Test
    fun aTorrentOfOneFileHasNothingToTick() {
        show(TorrentFile(0, "film.mkv", 10))
        compose.onNode(hasText("film.mkv") and box).assertDoesNotExist()
        compose.onNodeWithText("None").assertDoesNotExist()
        compose.onNodeWithContentDescription("film.mkv: Normal priority").assertExists()
    }
}
