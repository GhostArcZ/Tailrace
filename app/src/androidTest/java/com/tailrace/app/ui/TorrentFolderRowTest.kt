package com.tailrace.app.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.details.rememberTorrentFileList
import com.tailrace.app.ui.details.torrentFiles
import com.tailrace.app.ui.details.torrentFilesCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The torrent's own folder is a row of its own, open at first, its priority for every file. */
class TorrentFolderRowTest {
    @get:Rule
    val compose = createComposeRule()

    private val files = listOf(
        TorrentFile(0, "a.mkv", 1_000_000, priority = FilePriority.HIGH),
        TorrentFile(1, "S01/b.mkv", 2_000_000),
        TorrentFile(2, "S01/c.mkv", 3_000_000),
    )

    @Test
    fun theTorrentsFolderSetsEveryFile() {
        var set: Pair<List<Int>, FilePriority>? = null
        compose.setContent {
            Files(files, rootFolder = "Show", onFolderPriority = { all, p -> set = all.map { it.index }.sorted() to p })
        }
        // Open at first: its own file shows, and its sub-folder.
        compose.onNodeWithText("a.mkv").assertExists()
        compose.onNodeWithText("S01").assertExists()
        compose.onNodeWithContentDescription("Show: Mixed priority").performClick()
        compose.onNodeWithText("Don’t download").performClick()
        assertEquals(listOf(0, 1, 2) to FilePriority.SKIP, set)
    }

    @Test
    fun withoutAFolderTheFilesAreAtTheTop() {
        compose.setContent {
            Files(files, rootFolder = null)
        }
        compose.onNodeWithText("a.mkv").assertExists()
        compose.onNodeWithContentDescription("Show: Mixed priority").assertDoesNotExist()
    }

    /** Twenty thousand files in an open folder: only the rows on screen are made, and the last can be scrolled to. */
    @Test
    fun aHugeTorrentMakesOnlyTheRowsOnScreen() {
        var files by mutableStateOf(List(20_000) { TorrentFile(it, "All/file$it.bin", 1_000) })
        lateinit var list: LazyListState
        compose.setContent {
            list = rememberLazyListState()
            Files(files, rootFolder = null, state = list)
        }
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("file0.bin").assertExists()
        compose.runOnIdle { runBlocking { list.scrollToItem(51) } }
        compose.onNodeWithText("Show all 20000 files", substring = true).performClick()
        compose.runOnIdle {
            assertEquals(20_000 + 4, list.layoutInfo.totalItemsCount)
            assertTrue(list.layoutInfo.visibleItemsInfo.size < 100)
            runBlocking { list.scrollToItem(20_000) }
        }
        compose.onNodeWithText("file19999.bin").assertExists()
        // What comes in each second reaches the rows on screen, and the folders stay open.
        compose.runOnIdle { files = files.map { it.copy(downloadedBytes = 500) } }
        compose.onNodeWithText("file19999.bin").assertExists()
        compose.onAllNodesWithText("50%", substring = true).onFirst().assertExists()
    }

    @Composable
    private fun Files(
        files: List<TorrentFile>,
        rootFolder: String?,
        onFolderPriority: (List<TorrentFile>, FilePriority) -> Unit = { _, _ -> },
        state: LazyListState = rememberLazyListState(),
    ) {
        PreviewTheme {
            val list = rememberTorrentFileList(files, rootFolder, stateKey = Unit)
            LazyColumn(state = state, modifier = Modifier.torrentFilesCard(state)) {
                torrentFiles(list, editable = true, onPriority = { _, _ -> }, onFolderPriority = onFolderPriority, onOpenFile = null, onAddWebLink = null)
            }
        }
    }
}
