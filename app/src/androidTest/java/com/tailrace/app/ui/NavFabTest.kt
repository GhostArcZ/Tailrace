package com.tailrace.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.tailrace.app.R
import com.tailrace.app.ui.components.FloatingNavBar
import com.tailrace.app.ui.components.NavDestination
import com.tailrace.app.ui.components.NavFabAction
import com.tailrace.app.ui.components.PreviewTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The round button beside the floating navigation: a new download, or a screen's own action. */
class NavFabTest {
    @get:Rule
    val compose = createComposeRule()

    private val destinations = listOf(
        NavDestination("downloads", R.drawable.ic_download, "Downloads"),
        NavDestination("browser", R.drawable.ic_public, "Browser"),
    )

    @Test
    fun byDefaultItStartsANewDownloadAndAScreensActionTakesItsPlace() {
        var newDownloads = 0
        var videos = 0
        var fab by mutableStateOf<NavFabAction?>(null)
        compose.setContent {
            PreviewTheme {
                FloatingNavBar(
                    destinations = destinations,
                    selected = "browser",
                    onSelect = {},
                    onNewDownload = { newDownloads++ },
                    fab = fab,
                )
            }
        }
        compose.onNodeWithContentDescription("New download").performClick()
        assertEquals(1, newDownloads)

        compose.runOnUiThread { fab = NavFabAction(R.drawable.ic_download, "Download video") { videos++ } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("New download").assertDoesNotExist()
        compose.onNodeWithContentDescription("Download video").performClick()
        assertEquals(1, videos)
        assertEquals(1, newDownloads)
    }
}


