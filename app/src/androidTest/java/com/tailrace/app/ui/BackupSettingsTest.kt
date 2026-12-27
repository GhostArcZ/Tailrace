package com.tailrace.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.tailrace.app.data.backup.AutoBackupState
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.settings.AppInfo
import com.tailrace.app.ui.settings.BackupActions
import com.tailrace.app.ui.settings.BackupPasswordContent
import com.tailrace.app.ui.settings.SettingsPage
import com.tailrace.app.ui.settings.SettingsScreen
import com.tailrace.app.ui.settings.SettingsUiState
import com.tailrace.app.ui.settings.UnlockBackupDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class BackupSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun automaticBackupsAskForAFolderFirst() {
        var state by mutableStateOf(AutoBackupState())
        val did = mutableListOf<String>()
        compose.setContent {
            PreviewTheme {
                SettingsScreen(
                    SettingsUiState.Ready(AppSettings(), autoBackup = state),
                    AppInfo.current(),
                    onEvent = {},
                    onBack = {},
                    onPickFolder = {},
                    page = SettingsPage.DATA,
                    backups = BackupActions(onPickFolder = { did += "folder" }, onTurnOff = { did += "off" }),
                )
            }
        }
        compose.onNodeWithText("Automatic backups").performScrollTo().performClick()
        assertEquals(listOf("folder"), did)
        compose.onNodeWithText("Folder for backups").assertDoesNotExist()
        compose.runOnIdle { state = AutoBackupState(folder = "content://com.android.externalstorage.documents/tree/primary%3ABackups", failing = true) }
        compose.onNodeWithText("/storage/emulated/0/Backups").assertExists()
        compose.onNodeWithText("Couldn’t save to this folder", substring = true).assertExists()
        compose.onNodeWithText("Automatic backups").performScrollTo().performClick()
        assertEquals(listOf("folder", "off"), did)
    }

    @Test
    fun aPasswordIsTypedTwice() {
        val chosen = mutableListOf<String?>()
        compose.setContent { PreviewTheme { BackupPasswordContent("Body") { chosen += it } } }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("short")
        fields[1].performTextReplacement("short")
        compose.onNodeWithText("Lock it").assertIsNotEnabled()
        fields[0].performTextReplacement("correct horse")
        fields[1].performTextReplacement("correct horsf")
        compose.onNodeWithText("The two aren’t the same").assertExists()
        compose.onNodeWithText("Lock it").assertIsNotEnabled()
        fields[1].performTextReplacement("correct horse")
        compose.onNodeWithText("Lock it").assertIsEnabled().performClick()
        compose.onNodeWithText("No password").performClick()
        assertEquals(listOf("correct horse", null), chosen)
    }

    @Test
    fun aWrongPasswordIsAskedForAgain() {
        var wrong by mutableStateOf(false)
        compose.setContent { PreviewTheme { UnlockBackupDialog(wrong, checking = false, onUnlock = { wrong = it != "right" }, onDismiss = {}) } }
        compose.onNodeWithText("Import").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("nope")
        compose.onNodeWithText("Import").performClick()
        compose.onNodeWithText("That isn’t its password").assertExists()
    }
}
