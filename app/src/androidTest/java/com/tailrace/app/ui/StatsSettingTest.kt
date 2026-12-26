package com.tailrace.app.ui

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.settings.AppInfo
import com.tailrace.app.ui.settings.SettingsEvent
import com.tailrace.app.ui.settings.SettingsPage
import com.tailrace.app.ui.settings.SettingsScreen
import com.tailrace.app.ui.settings.SettingsUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Settings → Statistics: off by default, and the page opens only once it is turned on. */
class StatsSettingTest {
    @get:Rule
    val compose = createComposeRule()

    private val events = mutableListOf<SettingsEvent>()
    private var opened = 0

    private fun show(settings: AppSettings) {
        compose.setContent {
            PreviewTheme {
                SettingsScreen(
                    state = SettingsUiState.Ready(settings),
                    appInfo = AppInfo("0.0", 0, null, null, "16", 36, "test"),
                    onEvent = { events += it },
                    onBack = {},
                    onPickFolder = {},
                    page = SettingsPage.DATA,
                    onOpenStats = { opened++ },
                )
            }
        }
    }

    @Test
    fun offByDefaultWithNoWayToThePage() {
        show(AppSettings())

        compose.onNodeWithText("Statistics").performScrollTo().assertIsOff()
        compose.onNodeWithText("See statistics").assertDoesNotExist()
        compose.onNodeWithText("Statistics").performClick()
        assertEquals(listOf<SettingsEvent>(SettingsEvent.StatsEnabled(true)), events)
    }

    @Test
    fun turnedOnThePageOpens() {
        show(AppSettings(statsEnabled = true))

        compose.onNodeWithText("Statistics").performScrollTo().assertIsOn()
        compose.onNodeWithText("See statistics").performScrollTo().performClick()
        assertEquals(1, opened)
    }
}
