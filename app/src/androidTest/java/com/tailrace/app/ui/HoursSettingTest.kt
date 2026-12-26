package com.tailrace.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.TimeWindow
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.settings.AppInfo
import com.tailrace.app.ui.settings.SettingsEvent
import com.tailrace.app.ui.settings.SettingsPage
import com.tailrace.app.ui.settings.SettingsScreen
import com.tailrace.app.ui.settings.SettingsUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** "Only at certain hours": the switch, the two times, and the clock each opens. */
class HoursSettingTest {
    @get:Rule
    val compose = createComposeRule()

    private var settings by mutableStateOf(AppSettings(speedLimitOn = true, speedLimitValue = 2.0))

    private fun show(page: SettingsPage) = compose.setContent {
        PreviewTheme {
            SettingsScreen(
                state = SettingsUiState.Ready(settings),
                appInfo = AppInfo("0.0", 0, null, null, "16", 36, "test"),
                onEvent = {
                    when (it) {
                        is SettingsEvent.DownloadHours -> settings = settings.copy(downloadHours = it.value)
                        is SettingsEvent.SpeedLimitHours -> settings = settings.copy(speedLimitHours = it.value)
                        else -> Unit
                    }
                },
                onBack = {},
                onPickFolder = {},
                page = page,
            )
        }
    }

    @Test
    fun turningTheHoursOnShowsThemAndEachOpensAClock() {
        show(SettingsPage.WHEN)
        compose.onNodeWithText("Download only at certain hours").performScrollTo().performClick()
        assertEquals(TimeWindow.Night, settings.downloadHours)
        // Android 12 and later may ask for exact alarms first.
        if (runCatching { compose.onNodeWithText("Not now").assertExists() }.isSuccess) compose.onNodeWithText("Not now").performClick()
        compose.onNode(showsTime("To 6:00 AM")).performScrollTo().performClick()
        compose.onNodeWithText("End at").assertExists()
        compose.onNodeWithText("PM").performClick()
        compose.onNodeWithText("OK").performClick()
        assertEquals(TimeWindow(60, 18 * 60), settings.downloadHours)
        compose.onNode(showsTime("Downloads run from 1:00 AM to 6:00 PM")).assertExists()
        compose.onNodeWithText("Download only at certain hours").performClick()
        assertEquals(null, settings.downloadHours)
    }

    @Test
    fun theSpeedLimitHasHoursOfItsOwn() {
        show(SettingsPage.SPEED)
        compose.onNodeWithText("Limit only at certain hours").performScrollTo().performClick()
        assertEquals(TimeWindow.Day, settings.speedLimitHours)
        assertEquals(null, settings.downloadHours)
        compose.onNode(showsTime("Limited from 8:00 AM to 11:00 PM")).assertExists()
    }

    /** A node with [text] in it. Newer Android versions write a narrow space before AM and PM, older ones a plain one. */
    private fun showsTime(text: String) = SemanticsMatcher("shows '$text'") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text in it.text.replace('\u202F', ' ') }
    }
}
