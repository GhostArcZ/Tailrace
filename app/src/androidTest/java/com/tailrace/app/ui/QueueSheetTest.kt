package com.tailrace.app.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasText
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.downloads.QueueContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The Queue sheet: its order, and moving a download with TalkBack's actions. */
class QueueSheetTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aDownloadMovesUpWithItsAction() {
        val queue = SampleData.downloads().take(3).mapIndexed { i, d -> d.copy(id = i + 1L, fileName = "file$i.bin", status = DownloadStatus.QUEUED, queueOrder = i.toLong()) }
        var saved: List<Long>? = null
        compose.setContent { PreviewTheme { QueueContent(queue, onReorder = { saved = it }) } }
        compose.onNodeWithText("Queue").assertExists()
        val third = compose.onNode(hasText("file2.bin", substring = true), useUnmergedTree = false)
        val actions = third.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Move up"), actions.map { it.label })
        compose.runOnUiThread { actions.single().action() }
        compose.waitForIdle()
        assertEquals(listOf(1L, 3L, 2L), saved)
    }
}
