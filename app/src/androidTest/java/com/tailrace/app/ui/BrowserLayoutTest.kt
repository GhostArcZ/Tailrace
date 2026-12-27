package com.tailrace.app.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.height
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.tailrace.app.ui.browser.BrowserActions
import com.tailrace.app.ui.browser.BrowserScreen
import com.tailrace.app.ui.browser.BrowserUiState
import com.tailrace.app.ui.components.LocalMainNavHidden
import com.tailrace.app.ui.components.PreviewTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Where the Browser tab puts the address box, and what the keyboard does to the page. The
 * emulator shows no on-screen keyboard (it counts the host's keyboard as connected), so the
 * keyboard's insets are dispatched by hand.
 */
class BrowserLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(state: BrowserUiState) {
        compose.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false) }
        compose.setContent {
            PreviewTheme { BrowserScreen(state, BrowserActions()) { Box(it.testTag("page")) } }
        }
        compose.waitForIdle()
    }

    private fun showKeyboard(heightPx: Int) {
        compose.runOnUiThread {
            val window = compose.activity.window
            // The system bars stay as they are; only the keyboard appears.
            val current = ViewCompat.getRootWindowInsets(window.decorView) ?: WindowInsetsCompat.Builder().build()
            val insets = WindowInsetsCompat.Builder(current)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, heightPx))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build()
            ViewCompat.dispatchApplyWindowInsets(window.decorView, insets)
        }
        compose.waitForIdle()
    }

    @Test
    fun theAddressBoxIsAboveTheOpenPage() {
        show(BrowserUiState(url = "https://www.example.com"))
        val box = compose.onNodeWithContentDescription("Search or enter address").getBoundsInRoot()
        val page = compose.onNodeWithTag("page").getBoundsInRoot()
        assertTrue("box ${box.bottom} above page ${page.top}", box.bottom <= page.top)
    }

    @Test
    fun theKeyboardDoesNotResizeOrMoveAnythingOnAnOpenPage() {
        show(BrowserUiState(url = "https://www.example.com"))
        val pageBefore = compose.onNodeWithTag("page").getUnclippedBoundsInRoot()
        val boxBefore = compose.onNodeWithContentDescription("Search or enter address").getBoundsInRoot()

        showKeyboard(heightPx = 800)

        val pageAfter = compose.onNodeWithTag("page").getUnclippedBoundsInRoot()
        val boxAfter = compose.onNodeWithContentDescription("Search or enter address").getBoundsInRoot()
        assertEquals("page height", pageBefore.height.value, pageAfter.height.value, 0.5f)
        assertEquals("box top", boxBefore.top.value, boxAfter.top.value, 0.5f)
    }

    @Test
    fun theAddressBoxSlidesAwayWithTheFloatingNavigationAndThePageMovesUp() {
        var navHidden by mutableStateOf(false)
        compose.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false) }
        compose.setContent {
            PreviewTheme {
                CompositionLocalProvider(LocalMainNavHidden provides navHidden) {
                    BrowserScreen(BrowserUiState(url = "https://www.example.com"), BrowserActions()) { Box(it.testTag("page")) }
                }
            }
        }
        compose.waitForIdle()
        val boxShown = compose.onNodeWithContentDescription("Search or enter address").getBoundsInRoot()
        val pageShown = compose.onNodeWithTag("page").getBoundsInRoot()
        val pageSize = compose.onNodeWithTag("page").getUnclippedBoundsInRoot().height.value

        compose.runOnUiThread { navHidden = true }
        compose.waitForIdle()
        val boxHidden = compose.onNodeWithContentDescription("Search or enter address").getBoundsInRoot()
        val pageHidden = compose.onNodeWithTag("page").getBoundsInRoot()
        assertTrue("box moved up ${boxShown.top} -> ${boxHidden.top}", boxHidden.top.value < boxShown.top.value - 40)
        assertTrue("page moved up ${pageShown.top} -> ${pageHidden.top}", pageHidden.top.value < pageShown.top.value - 40)
        // The page is only moved, not resized.
        assertEquals(pageSize, compose.onNodeWithTag("page").getUnclippedBoundsInRoot().height.value, 0.5f)

        compose.runOnUiThread { navHidden = false }
        compose.waitForIdle()
        assertEquals(boxShown.top.value, compose.onNodeWithContentDescription("Search or enter address").getBoundsInRoot().top.value, 0.5f)
    }

    @Test
    fun theAddressShowsFromItsBeginningAfterTyping() = showsFromItsBeginning(LayoutDirection.Ltr)

    @Test
    fun theAddressShowsFromItsBeginningInARightToLeftLanguage() = showsFromItsBeginning(LayoutDirection.Rtl)

    private fun showsFromItsBeginning(direction: LayoutDirection) {
        val page = "https://first.example.org/a/long/way/down/to/the/page.html"
        var state by mutableStateOf(BrowserUiState(url = page))
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                PreviewTheme { BrowserScreen(state, BrowserActions()) { Box(it.testTag("page")) } }
            }
        }
        val box = compose.onNodeWithContentDescription("Search or enter address")
        fun picture() = compose.waitForIdle().let { box.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false) }
        val neverTypedIn = picture()

        box.performTextReplacement("https://second.example.org/another/long/way/down/to/the/page.html")
        compose.waitForIdle()
        box.performImeAction()
        assertTrue("the same address, after typing", picture().sameAs(neverTypedIn))

        compose.runOnUiThread { state = state.copy(url = "https://third.example.org/one/more/long/way/down/to/a/page.html") }
        assertFalse("another page has another address", picture().sameAs(neverTypedIn))
        compose.runOnUiThread { state = state.copy(url = page) }
        assertTrue("a page opened after it", picture().sameAs(neverTypedIn))
        // The same beginning with another end looks the same only when it is the beginning that shows.
        compose.runOnUiThread { state = state.copy(url = page.replace("page.html", "another/one.html")) }
        assertTrue("its beginning shows, not its end", picture().sameAs(neverTypedIn))
    }
}
