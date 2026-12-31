package com.tailrace.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import com.tailrace.app.R
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.theme.Spacing

@Composable
internal fun SettingRow(icon: Int, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.l, vertical = Spacing.l),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
internal fun ChoiceSetting(icon: Int, title: String, body: String? = null, control: @Composable () -> Unit) {
    Column(modifier = Modifier.padding(bottom = Spacing.l)) {
        SettingRow(icon = icon, modifier = Modifier.litWhenSought(title)) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (body != null) Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box(Modifier.padding(horizontal = Spacing.l)) { control() }
    }
}

/** A row that opens something: what it is and what is chosen now. [action] takes the arrow's place. */
@Composable
internal fun LinkSetting(icon: Int, title: String, body: String? = null, error: String? = null, action: (@Composable () -> Unit)? = null) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    SettingRow(icon = icon, modifier = Modifier.litWhenSought(title)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (body != null) Text(body, style = MaterialTheme.typography.bodySmall, color = muted)
            if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (action != null) action() else Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = muted)
    }
}

@Composable
internal fun SwitchSetting(
    icon: Int,
    title: String,
    body: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    SettingRow(
        icon = icon,
        modifier = Modifier.litWhenSought(title).toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        CheckSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun searchEngineName(engine: SearchEngine): String = stringResource(
    when (engine) {
        SearchEngine.DUCKDUCKGO -> R.string.search_engine_duckduckgo
        SearchEngine.GOOGLE -> R.string.search_engine_google
        SearchEngine.BRAVE -> R.string.search_engine_brave
        SearchEngine.STARTPAGE -> R.string.search_engine_startpage
        SearchEngine.QWANT -> R.string.search_engine_qwant
    },
)

@Composable
internal fun videoQualityName(quality: VideoQuality): String = when (quality) {
    VideoQuality.PLAYING -> stringResource(R.string.video_quality_playing)
    VideoQuality.BEST -> stringResource(R.string.video_quality_best)
    else -> stringResource(R.string.video_quality_up_to, StreamCodecs.heightLabel(quality.maxHeight!!, null))
}

/** One of a few [options], picked with a tap. */
@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    current: T,
    name: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    body: String? = null,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                if (body != null) Text(body, modifier = Modifier.padding(bottom = Spacing.s))
                options.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = option == current, role = Role.RadioButton) { onSelect(option) }
                            .padding(vertical = Spacing.m),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                    ) {
                        androidx.compose.material3.RadioButton(selected = option == current, onClick = null)
                        Text(name(option), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
