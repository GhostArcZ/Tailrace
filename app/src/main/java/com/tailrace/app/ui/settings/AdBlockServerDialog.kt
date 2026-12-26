package com.tailrace.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.AdBlockServers
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.theme.Spacing
import kotlinx.coroutines.launch

/** A server the dialog offers by name, with what it blocks. */
private data class Preset(val url: String, val name: Int, val body: Int)

private val presets = listOf(
    Preset(AdBlockServers.ADGUARD, R.string.adblock_server_adguard, R.string.adblock_server_adguard_body),
    Preset(AdBlockServers.ADGUARD_FAMILY, R.string.adblock_server_adguard_family, R.string.adblock_server_adguard_family_body),
    Preset(AdBlockServers.MULLVAD, R.string.adblock_server_mullvad, R.string.adblock_server_mullvad_body),
    Preset(AdBlockServers.CONTROL_D, R.string.adblock_server_controld, R.string.adblock_server_controld_body),
)

/** The name the settings show for [url]: a preset's, or the address's host. */
@Composable
internal fun adBlockServerName(url: String): String =
    presets.firstOrNull { it.url == url }?.let { stringResource(it.name) }
        ?: url.removePrefix("https://").substringBefore('/')

/**
 * Settings → Blocking server: one of the ad-blocking DNS-over-HTTPS servers by name, or another
 * one's address. An address the user types is asked a question before it is saved ([check]): one
 * that doesn't answer as a DoH server isn't saved.
 */
@Composable
internal fun AdBlockServerDialog(
    current: String,
    check: suspend (String) -> Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val custom = AdBlockServers.presets.none { it == current }
    var picked by rememberSaveable { mutableStateOf(if (custom) CUSTOM else current) }
    val address = rememberTextFieldState(if (custom) current else "")
    var checking by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val submit: () -> Unit = submit@{
        if (checking) return@submit
        if (picked != CUSTOM) {
            onSave(picked)
            return@submit
        }
        val url = address.text.toString().trim()
        if (!AdBlockServers.isValid(url)) {
            error = R.string.adblock_server_invalid
            return@submit
        }
        checking = true
        error = null
        scope.launch {
            val works = try {
                check(url)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            } finally {
                checking = false
            }
            if (picked == CUSTOM && address.text.toString().trim() == url) {
                if (works) onSave(url) else error = R.string.adblock_server_not_working
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!checking) onDismiss() },
        icon = { Icon(painterResource(R.drawable.ic_block), contentDescription = null) },
        title = { Text(stringResource(R.string.adblock_server_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.adblock_server_body),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = Spacing.s),
                )
                Column(Modifier.selectableGroup()) {
                    presets.forEach { preset ->
                        ServerOption(
                            selected = picked == preset.url,
                            title = stringResource(preset.name),
                            body = stringResource(preset.body),
                            enabled = !checking,
                            onSelect = {
                                picked = preset.url
                                error = null
                            },
                        )
                    }
                    ServerOption(
                        selected = picked == CUSTOM,
                        title = stringResource(R.string.adblock_server_custom),
                        body = null,
                        enabled = !checking,
                        onSelect = { picked = CUSTOM },
                    )
                }
                if (picked == CUSTOM) {
                    LabeledField(
                        state = address,
                        label = stringResource(R.string.adblock_server_custom),
                        placeholder = stringResource(R.string.adblock_server_custom_hint),
                        enabled = !checking,
                        isError = error != null,
                        supportingText = error?.let { stringResource(it) },
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                        onKeyboardAction = { submit() },
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
                if (checking) {
                    Row(
                        modifier = Modifier
                            .padding(top = Spacing.m)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    ) {
                        AppLoadingIndicator(Modifier.size(32.dp))
                        Text(stringResource(R.string.adblock_server_checking), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !checking,
                shapes = ButtonDefaults.shapes(),
                onClick = submit,
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !checking, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun ServerOption(selected: Boolean, title: String, body: String?, enabled: Boolean = true, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (body != null) Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val CUSTOM = "custom"
