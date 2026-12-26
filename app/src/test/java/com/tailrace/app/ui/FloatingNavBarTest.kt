package com.tailrace.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.tailrace.app.R
import com.tailrace.app.ui.components.FloatingNavBar
import com.tailrace.app.ui.components.NavDestination
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.TailraceTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w400dp-h800dp")
class FloatingNavBarTest {
    @get:Rule
    val compose = createComposeRule()

    /** A phone of 320 dp, and a long word: the round button and the other tabs stay whole. */
    @Test
    fun aLongWordLeavesTheButtonAndTheOtherTabsTheirSize() {
        val tabs = listOf(
            NavDestination(1, R.drawable.ic_download, "Téléchargements"),
            NavDestination(2, R.drawable.ic_public, "Navigateur"),
            NavDestination(3, R.drawable.ic_folder, "Fichiers"),
        )
        compose.setContent {
            TailraceTheme { Box(Modifier.width(304.dp)) { FloatingNavBar(tabs, selected = 1, onSelect = {}, onNewDownload = {}) } }
        }
        compose.onNodeWithContentDescription("New download").assertWidthIsEqualTo(Dimens.Fab).assertHeightIsEqualTo(Dimens.Fab)
        assertTrue(compose.onNodeWithContentDescription("Navigateur").getUnclippedBoundsInRoot().width >= Dimens.NavItemWidth)
        assertTrue(compose.onNodeWithContentDescription("Fichiers").getUnclippedBoundsInRoot().width >= Dimens.NavItemWidth)
    }
}
