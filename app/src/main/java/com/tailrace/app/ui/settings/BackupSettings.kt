package com.tailrace.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.tailrace.app.R
import com.tailrace.app.data.backup.AutoBackup
import com.tailrace.app.data.backup.AutoBackupState
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.FittingButtonRow
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.util.folderLabel

/** What the backup rows of Settings do. */
class BackupActions(
    val onExport: () -> Unit = {},
    val onImport: () -> Unit = {},
    /** Turns automatic backups on in the folder picked, or moves them there. */
    val onPickFolder: () -> Unit = {},
    val onTurnOff: () -> Unit = {},
    /** The password of the automatic backups; null for none. */
    val onPassword: (String?) -> Unit = {},
)

/** The rows for automatic backups: the switch and, while they are on, their folder and password. */
@Composable
internal fun AutoBackupRows(state: AutoBackupState, actions: BackupActions) {
    var passwordOpen by rememberSaveable { mutableStateOf(false) }
    GroupedItem(GroupPosition.Middle) {
        SwitchSetting(
            icon = R.drawable.ic_schedule,
            title = stringResource(R.string.auto_backup),
            body = when {
                !state.on -> stringResource(R.string.auto_backup_off_body, AutoBackup.KEEP)
                state.lastSaved != null -> stringResource(R.string.auto_backup_last, dateTimeText(state.lastSaved))
                state.failing -> stringResource(R.string.auto_backup_off_body, AutoBackup.KEEP)
                else -> stringResource(R.string.auto_backup_first)
            },
            checked = state.on,
            // They need a folder before anything else: they are on once one is picked.
            onCheckedChange = { on -> if (on) actions.onPickFolder() else actions.onTurnOff() },
        )
    }
    if (!state.on) return
    GroupedItem(GroupPosition.Middle, onClick = actions.onPickFolder) {
        LinkSetting(
            icon = R.drawable.ic_folder,
            title = stringResource(R.string.auto_backup_folder),
            body = folderText(folderLabel(state.folder.orEmpty())),
            error = if (state.failing) stringResource(R.string.auto_backup_failing) else null,
        )
    }
    GroupedItem(GroupPosition.Middle, onClick = { passwordOpen = true }) {
        LinkSetting(
            icon = R.drawable.ic_key,
            title = stringResource(R.string.auto_backup_password),
            body = stringResource(if (state.locked) R.string.auto_backup_password_on else R.string.auto_backup_password_off),
        )
    }
    if (passwordOpen) {
        BackupPasswordSheet(
            body = stringResource(R.string.backup_password_auto_body),
            onChoose = { password ->
                passwordOpen = false
                if (password != null || state.locked) actions.onPassword(password)
            },
            onDismiss = { passwordOpen = false },
        )
    }
}

/** Asks for a password to lock a backup with, twice; [onChoose] gets it, or null for none. */
@Composable
internal fun BackupPasswordSheet(body: String, onChoose: (String?) -> Unit, onDismiss: () -> Unit) {
    AdaptiveSheet(onDismissRequest = onDismiss) { BackupPasswordContent(body, onChoose) }
}

@Composable
internal fun BackupPasswordContent(body: String, onChoose: (String?) -> Unit) {
    val password = rememberPasswordState()
    val again = rememberPasswordState()
    val short = password.text.length < MIN_PASSWORD
    val same = password.text.toString() == again.text.toString()
    // Said once it can be: not while the first characters are being typed.
    val differs = again.text.length >= password.text.length && !same
    val choose = { if (!short && same) onChoose(password.text.toString()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Dimens.ScreenGutter)
            .padding(bottom = Spacing.xl)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Column(Modifier.padding(horizontal = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(stringResource(R.string.backup_password_title), style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.semantics { heading() })
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LabeledField(
            state = password,
            label = stringResource(R.string.backup_password),
            leadingIcon = R.drawable.ic_key,
            supportingText = pluralStringResource(R.plurals.backup_password_short, MIN_PASSWORD, MIN_PASSWORD),
            secret = true,
            imeAction = ImeAction.Next,
        )
        LabeledField(
            state = again,
            label = stringResource(R.string.backup_password_again),
            leadingIcon = R.drawable.ic_key,
            isError = differs,
            supportingText = if (differs) stringResource(R.string.backup_password_differs) else null,
            secret = true,
            onKeyboardAction = { choose() },
        )
        FittingButtonRow(weights = listOf(1f, 1f), spacing = Spacing.s) {
            FilledTonalButton(onClick = { onChoose(null) }, modifier = Modifier.heightIn(min = Dimens.MainButton)) {
                Text(stringResource(R.string.backup_no_password), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, softWrap = false)
            }
            Button(onClick = { choose() }, enabled = !short && same, modifier = Modifier.heightIn(min = Dimens.MainButton)) {
                Text(stringResource(R.string.backup_lock), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** A locked backup is being imported: its password is asked for, again when it was [wrong]. */
@Composable
internal fun UnlockBackupDialog(wrong: Boolean, checking: Boolean, onUnlock: (String) -> Unit, onDismiss: () -> Unit) {
    val password = rememberPasswordState()
    val unlock = { if (password.text.isNotEmpty() && !checking) onUnlock(password.text.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_key), contentDescription = null) },
        title = { Text(stringResource(R.string.backup_unlock_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Text(stringResource(R.string.backup_unlock_body))
                LabeledField(
                    state = password,
                    label = stringResource(R.string.backup_password),
                    isError = wrong,
                    // Making the key again takes a moment, on purpose.
                    supportingText = when {
                        checking -> stringResource(R.string.backup_checking)
                        wrong -> stringResource(R.string.backup_wrong_password)
                        else -> null
                    },
                    secret = true,
                    onKeyboardAction = { unlock() },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { unlock() }, enabled = password.text.isNotEmpty() && !checking) { Text(stringResource(R.string.backup_unlock)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Not saved with the screen, as other fields are: that would hand the password to the system. */
@Composable
private fun rememberPasswordState(): TextFieldState = remember { TextFieldState() }

/** Short enough to type, long enough that trying them all takes years. */
private const val MIN_PASSWORD = 8
