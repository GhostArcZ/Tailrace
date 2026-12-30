package com.tailrace.app.ui.browser

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tailrace.app.ui.theme.TailraceTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w400dp-h800dp")
class PrivateButtonTest {
    @get:Rule
    val compose = createComposeRule()

    private var opened = 0
    private var closed = 0
    private var state by mutableStateOf(BrowserUiState())

    private fun show(first: BrowserUiState) {
        state = first
        val actions = BrowserActions(onNewPrivateTab = { opened++ }, onClosePrivateTabs = { closed++ })
        compose.setContent { TailraceTheme { BrowserScreen(state, actions) { Box(it) } } }
    }

    @Test
    fun aTapOpensAPrivateTab() {
        show(BrowserUiState())
        compose.onNodeWithContentDescription("New private tab").performClick()
        assertEquals(1, opened)
        assertEquals(0, closed)
    }

    @Test
    fun onAPrivateTabItAsksAndThenClosesThemAll() {
        show(BrowserUiState(url = "https://example.com/", tabId = 2, tabCount = 5, private = true, privateCount = 3))
        compose.onNodeWithContentDescription("Turn off private browsing").performClick()
        compose.onNodeWithText("All 3 private tabs will be closed", substring = true).assertExists()
        // Nothing is closed by asking, or by changing one's mind.
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Turn off private browsing?").assertDoesNotExist()
        assertEquals(0, closed)
        compose.onNodeWithContentDescription("Turn off private browsing").performClick()
        compose.onNodeWithText("Turn off").performClick()
        assertEquals(1, closed)
        assertEquals(0, opened)
        compose.onNodeWithText("Turn off private browsing?").assertDoesNotExist()
    }

    /** The button turns it off there, so another private tab is in the menu. */
    @Test
    fun theMenuOfAPrivatePageOpensAnotherPrivateTab() {
        show(BrowserUiState(url = "https://example.com/", tabId = 2, tabCount = 1, private = true, privateCount = 1))
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("New private tab").performClick()
        assertEquals(1, opened)
    }
}
