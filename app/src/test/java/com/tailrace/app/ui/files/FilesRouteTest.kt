package com.tailrace.app.ui.files

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tailrace.app.data.repository.FilesRepository
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.newdownload.BatchDownloadViewModelTest
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Files tab with its view model: what is deleted, selected and said. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w400dp-h2000dp-hdpi")
class FilesRouteTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val files = SampleData.storedFiles()
    private val viewModel = FilesViewModel(
        object : FilesRepository {
            override val recentFiles = flowOf(files)
            override val storage = flowOf(SampleData.storage)
        },
        BatchDownloadViewModelTest.RecordingRepository(),
    )
    private val snackbar = SnackbarHostState()
    private val restoration by lazy { StateRestorationTester(compose) }

    @Before
    fun show() {
        restoration.setContent {
            PreviewTheme {
                Box {
                    FilesRoute(onOpenDetails = {}, snackbarHostState = snackbar, viewModel = viewModel)
                    SnackbarHost(snackbar)
                }
            }
        }
        compose.waitUntil(5_000) { viewModel.state.value is FilesUiState.Ready }
        compose.waitForIdle()
    }

    private fun ready() = viewModel.state.value as FilesUiState.Ready

    private fun waitForState(condition: (FilesUiState.Ready) -> Boolean) {
        compose.waitUntil(5_000) { condition(ready()) }
        compose.waitForIdle()
    }

    @Test
    fun theLastFileDeletedIsTheOneTold() {
        viewModel.delete(files[0], deleteFile = true)
        compose.waitForIdle()
        viewModel.delete(files[1], deleteFile = true)
        compose.waitForIdle()
        // Without waiting for the first message to go.
        assertTrue(snackbar.currentSnackbarData?.visuals?.message.orEmpty().contains(files[1].name))
    }

    @Test
    fun aFileTheSearchFoundIsCheckedWhateverCategoryIsPicked() {
        val image = files.first { it.category == FileCategory.IMAGE }
        viewModel.toggleCategory(FileCategory.DOCUMENT)
        waitForState { it.selectedCategory == FileCategory.DOCUMENT }
        viewModel.startSelection(image.downloadId)
        waitForState { it.selecting }
        assertEquals(setOf(image.downloadId), ready().selection)
        assertNull(ready().selectedCategory)
    }

    @Test
    fun allFilesComeBackFromACategory() {
        val document = files.first { it.category == FileCategory.DOCUMENT }
        val other = files.first { it.category != FileCategory.DOCUMENT }
        viewModel.toggleCategory(FileCategory.DOCUMENT)
        waitForState { it.selectedCategory == FileCategory.DOCUMENT }
        compose.onNodeWithText(document.name).assertExists()
        compose.onNodeWithText(other.name).assertDoesNotExist()
        compose.onNodeWithText("Show all").performClick()
        waitForState { it.selectedCategory == null }
        compose.onNodeWithText(other.name).assertExists()
    }

    @Test
    fun theDeleteQuestionOutlivesARotation() {
        // The first file's menu, then Delete.
        compose.onAllNodes(hasContentDescription("More options"))[0].performClick()
        compose.onNodeWithText("Delete").performClick()
        val question = hasText(files.maxBy { it.completedAt }.name, substring = true) and
            hasAnyAncestor(isDialog())
        compose.onAllNodes(question).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
        restoration.emulateSavedInstanceStateRestore()
        compose.onAllNodes(question).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
    }
}
