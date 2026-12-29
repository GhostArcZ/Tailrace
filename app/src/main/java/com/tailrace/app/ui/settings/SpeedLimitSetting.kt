package com.tailrace.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.tailrace.app.R
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.SpeedUnit
import com.tailrace.app.domain.model.TimeWindow
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.speedUnitText
import com.tailrace.app.ui.theme.Spacing
import kotlinx.coroutines.flow.drop

/**
 * The speed limit: a switch that says in words what is in force; while it is on, the number and
 * its unit show below. Turning it off folds them away but keeps the number for next time.
 */
@Composable
internal fun SpeedLimitSetting(settings: AppSettings, lastHours: TimeWindow, onEvent: (SettingsEvent) -> Unit) {
    val on = settings.speedLimitOn
    val unit = settings.speedLimitUnit
    // What is typed is kept here, so "2." isn't reformatted under the cursor.
    // A new format brings the number in its own unit with it (8 Mbps is 1 MB/s): the field starts over from it.
    val text = key(settings.speedFormat) { rememberTextFieldState(SpeedInput.text(settings.speedLimitValue)) }
    val sent = remember(text) { SentValues() }
    val currentOnEvent by rememberUpdatedState(onEvent)
    LaunchedEffect(text) {
        // Every accepted keystroke is the limit at once; the first value is the saved one.
        snapshotFlow { text.text.toString() }.drop(1).collect {
            val value = SpeedInput.value(it)
            sent.add(value)
            currentOnEvent(SettingsEvent.SpeedLimitValue(value))
        }
    }
    // Sync external changes (e.g. importing a backup) into the text field, but not the field's own
    // values coming back once saved: more may have been typed since.
    LaunchedEffect(settings.speedLimitValue, text) {
        if (!sent.comesBack(settings.speedLimitValue) && SpeedInput.value(text.text.toString()) != settings.speedLimitValue) {
            text.edit { replace(0, length, SpeedInput.text(settings.speedLimitValue)) }
        }
    }
    val unitLabel: @Composable (SpeedUnit) -> String = { speedUnitText(it) }
    val body = when {
        !on -> stringResource(R.string.settings_speed_limit_off_body)
        settings.speedLimit == 0L -> stringResource(R.string.settings_speed_limit_unset_body)
        else -> stringResource(R.string.settings_speed_limit_on_body, "${SpeedInput.text(settings.speedLimitValue)} ${unitLabel(unit)}")
    }
    Column {
        SwitchSetting(
            icon = R.drawable.ic_tune,
            title = stringResource(R.string.settings_speed_limit),
            body = body,
            checked = on,
            onCheckedChange = {
                // On with nothing typed would limit nothing.
                if (it && settings.speedLimitValue <= 0) onEvent(SettingsEvent.SpeedLimitValue(unit.firstLimit))
                onEvent(SettingsEvent.SpeedLimitOn(it))
            },
        )
        AnimatedVisibility(visible = on) {
            Column {
                Column(
                    modifier = Modifier.padding(horizontal = Spacing.l),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    LabeledField(
                        state = text,
                        inputTransformation = SpeedInput.Transformation,
                        label = stringResource(R.string.settings_speed_limit_field),
                        placeholder = "0",
                        keyboardType = KeyboardType.Decimal,
                        supportingText = stringResource(R.string.settings_speed_limit_hint),
                    )
                    ConnectedChoiceGroup(
                        options = SpeedUnit.entries.filter { it.format == settings.speedFormat },
                        selected = unit,
                        onSelect = { onEvent(SettingsEvent.SpeedLimitUnit(it)) },
                        label = unitLabel,
                    )
                }
                SpeedLimitHoursSetting(settings.speedLimitHours, lastHours) { onEvent(SettingsEvent.SpeedLimitHours(it)) }
            }
        }
    }
}
