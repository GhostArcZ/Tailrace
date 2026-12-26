package com.tailrace.app.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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

/** The speed limit's field on the new text field state: what it lets through, and what it reports. */
class SettingsFieldsTest {
    @get:Rule
    val compose = createComposeRule()

    private val events = mutableListOf<SettingsEvent>()

    private fun show() {
        val settings = AppSettings(speedLimitOn = true, speedLimitValue = 0.0)
        compose.setContent {
            PreviewTheme {
                SettingsScreen(
                    state = SettingsUiState.Ready(settings),
                    appInfo = AppInfo("0.0", 0, null, null, "16", 36, "test"),
                    onEvent = { events += it },
                    onBack = {},
                    onPickFolder = {},
                    page = SettingsPage.SPEED,
                )
            }
        }
    }

    private fun editableText(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

    private fun limits() = events.filterIsInstance<SettingsEvent.SpeedLimitValue>().map { it.value }

    @Test
    fun aCommaIsAPointAndLettersNeverShow() {
        show()
        val field = compose.onNodeWithContentDescription("Speed")
        field.performTextClearance()
        field.performTextInput("2")
        field.performTextInput(",")
        field.performTextInput("5")
        field.performTextInput("x")
        field.assert(editableText("2.5"))
        compose.waitForIdle()
        assertEquals(2.5, limits().last(), 0.0)
    }

    @Test
    fun aThirdDecimalIsTurnedDown() {
        show()
        val field = compose.onNodeWithContentDescription("Speed")
        field.performTextClearance()
        field.performTextInput("1.25")
        field.performTextInput("9")
        field.assert(editableText("1.25"))
    }
}
