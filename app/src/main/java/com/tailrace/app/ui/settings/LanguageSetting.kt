package com.tailrace.app.ui.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.tailrace.app.R
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.util.AppLanguage

/** The app's own language, or the phone's; choosing one shows the app in it at once. */
@Composable
internal fun LanguageSetting() {
    val activity = LocalActivity.current
    val context = LocalContext.current
    // Read again when it changed in the system's settings meanwhile: that is a new configuration.
    val chosen = remember(LocalConfiguration.current) { AppLanguage.chosen(context) }
    var picking by rememberSaveable { mutableStateOf(false) }
    GroupedItem(GroupPosition.Last, onClick = { picking = true }) {
        LinkSetting(R.drawable.ic_translate, stringResource(R.string.settings_language), languageName(chosen))
    }
    if (picking) {
        LanguageDialog(
            current = chosen,
            onSelect = {
                picking = false
                if (it != chosen && activity != null) AppLanguage.choose(activity, it)
            },
            onDismiss = { picking = false },
        )
    }
}

/** The language chosen for the app; null: the phone's own. */
@Composable
internal fun chosenLanguageName(): String? {
    val context = LocalContext.current
    return remember(LocalConfiguration.current) { AppLanguage.chosen(context) }?.let(AppLanguage::nameOf)
}

@Composable
private fun languageName(tag: String?): String = if (tag == null) stringResource(R.string.settings_language_system) else AppLanguage.nameOf(tag)

/** [current]: null for the phone's own. Each language is called what it calls itself. */
@Composable
internal fun LanguageDialog(current: String?, onSelect: (String?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_language)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                (listOf(null) + AppLanguage.tags).forEach { tag ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = tag == current, role = Role.RadioButton) { onSelect(tag) }
                            .padding(vertical = Spacing.m),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                    ) {
                        RadioButton(selected = tag == current, onClick = null)
                        Text(languageName(tag), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
