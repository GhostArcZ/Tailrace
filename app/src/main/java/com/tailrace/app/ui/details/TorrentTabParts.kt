package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.shape

/** Rows inside a card, grouped as the file list is: inset surfaces with small gaps. */
@Composable
internal fun InsetColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap), content = content)
}

@Composable
internal fun InsetItem(position: GroupPosition, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val color = MaterialTheme.extendedColors.cardInset
    if (onClick != null) {
        Surface(onClick = onClick, shape = position.shape(), color = color, modifier = Modifier.fillMaxWidth(), content = content)
    } else {
        Surface(shape = position.shape(), color = color, modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun TonalAction(icon: Int, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = Dimens.TonalButton),
        contentPadding = PaddingValues(horizontal = Spacing.m),
    ) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
        Text(label, style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.padding(start = Spacing.s), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A dialog with one field: trackers to add (one per line), a tracker to change, a peer to connect to. */
@Composable
internal fun TextInputDialog(
    title: String,
    label: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    hint: String? = null,
    singleLine: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Uri,
) {
    val state = rememberTextFieldState(initial)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                com.tailrace.app.ui.components.LabeledField(
                    state = state,
                    label = label,
                    lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(minHeightInLines = 3),
                    keyboardType = keyboard,
                    onKeyboardAction = if (singleLine) {
                        {
                            val text = state.text.toString()
                            if (text.isNotBlank()) onConfirm(text)
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        confirmButton = {
            val text = state.text.toString()
            TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
