package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.tailrace.app.R
import com.tailrace.app.domain.model.SpeedUnit
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.LocalSpeedFormat
import com.tailrace.app.ui.components.speedUnitText
import com.tailrace.app.ui.settings.SpeedInput
import com.tailrace.app.ui.theme.Spacing

/**
 * A speed cap for one download, under the one in Settings when that is on: a number and its unit,
 * in the units speeds are shown in. [onSave] gets bytes per second, 0 for none.
 */
@Composable
internal fun SpeedLimitDialog(
    currentBytesPerSecond: Long,
    onSave: (Long) -> Unit,
    onDismiss: () -> Unit,
    isUpload: Boolean = false,
) {
    val format = LocalSpeedFormat.current
    val (startValue, startUnit) = remember(currentBytesPerSecond, format) { SpeedUnit.best(currentBytesPerSecond.toDouble(), format) }
    val text = rememberTextFieldState(if (currentBytesPerSecond > 0) SpeedInput.text(startValue) else "")
    var unit by rememberSaveable(format) { mutableStateOf(startUnit) }
    val save = { onSave(unit.bytesPerSecond(SpeedInput.value(text.text.toString()))) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isUpload) R.string.speed_limit_upload_title else R.string.speed_limit_this_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Text(
                    stringResource(if (isUpload) R.string.speed_limit_upload_body else R.string.speed_limit_this_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LabeledField(
                    state = text,
                    label = stringResource(R.string.settings_speed_limit_field),
                    placeholder = "0",
                    keyboardType = KeyboardType.Decimal,
                    inputTransformation = SpeedInput.Transformation,
                    onKeyboardAction = { save() },
                )
                ConnectedChoiceGroup(
                    options = SpeedUnit.entries.filter { it.format == format },
                    selected = unit,
                    onSelect = { unit = it },
                    label = { speedUnitText(it) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = save) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            if (currentBytesPerSecond > 0) {
                TextButton(onClick = { onSave(0) }) { Text(stringResource(R.string.speed_limit_this_remove)) }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    )
}
