package com.tailrace.app.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Words that don't fit are never cut or broken: the choices go under each other, a sentence gets shorter, a tab keeps its icon. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class)
class RoomForWordsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(width: Dp, fontScale: Float = 1f, content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) { Box(Modifier.width(width)) { content() } }
    }

    private fun choices() = @androidx.compose.runtime.Composable {
        ConnectedChoiceGroup(options = listOf("Off", "100\u00A0KB/s", "500\u00A0KB/s", "2\u00A0MB/s"), selected = "Off", onSelect = {}, label = { it })
    }

    @Test
    fun choicesThatFitAreBesideEachOther() {
        show(380.dp, content = choices())
        assertEquals(top("Off"), top("2\u00A0MB/s"), 1f)
    }

    @Test
    fun choicesWithAWordTooLongForTheirPlaceGoUnderEachOther() {
        show(300.dp, fontScale = 2f, content = choices())
        assertTrue(top("100\u00A0KB/s") > top("Off"))
        assertTrue(top("2\u00A0MB/s") > top("500\u00A0KB/s"))
    }

    @Test
    fun aSentenceThatDoesntFitIsSaidShorterButReadOutWhole() {
        show(40.dp) { WholeText("3 selected downloads", "3", LocalTextStyle.current) }
        compose.onNodeWithText("3").assertIsDisplayed()
        compose.onNodeWithContentDescription("3 selected downloads").assertIsDisplayed()
        compose.onNodeWithText("3 selected downloads").assertIsNotDisplayed()
    }

    @Test
    fun aTabWithoutRoomForItsWordKeepsItsIconAndIsStillReadOut() {
        show(250.dp, fontScale = 2f) {
            FloatingNavBar(
                destinations = listOf(
                    NavDestination(1, R.drawable.ic_download, "Downloads"), NavDestination(2, R.drawable.ic_public, "Browser"), NavDestination(3, R.drawable.ic_folder, "Files"),
                ),
                selected = 1, onSelect = {}, onNewDownload = {},
            )
        }
        compose.onNodeWithText("Downloads", useUnmergedTree = true).assertIsNotDisplayed()
        compose.onNodeWithContentDescription("Downloads").assertIsDisplayed()
        compose.onNodeWithContentDescription("Files").assertIsDisplayed()
    }

    private fun top(text: String): Float = compose.onNodeWithText(text).getUnclippedBoundsInRoot().top.value
}
