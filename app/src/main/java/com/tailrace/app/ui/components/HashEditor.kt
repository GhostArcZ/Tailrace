package com.tailrace.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.tailrace.app.R
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.monoLarge

/** Algorithm chips plus the expected-hash field with a Paste button. */
@Composable
fun HashEditor(
    algorithm: HashAlgorithm,
    onAlgorithmChange: (HashAlgorithm) -> Unit,
    expectedHash: String,
    onExpectedHashChange: (String) -> Unit,
    onPaste: () -> Unit,
    modifier: Modifier = Modifier,
    hashError: String? = null,
) {
    val groupLabel = stringResource(R.string.hash_algorithm)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            FlowRow(
                modifier = Modifier.semantics {
                    contentDescription = groupLabel
                    selectableGroup()
                },
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
            ) {
                HashAlgorithm.entries.forEach { option ->
                    TailraceFilterChip(
                        selected = option == algorithm,
                        onClick = { onAlgorithmChange(option) },
                        label = option.label,
                        emphasized = true,
                        height = Dimens.ChipSmall,
                        modifier = Modifier.semantics { role = Role.RadioButton },
                    )
                }
            }
            val note = when {
                algorithm == HashAlgorithm.Default -> R.string.recommended
                !algorithm.isSecure -> R.string.integrity_only
                else -> null
            }
            if (note != null) {
                Text(
                    text = if (note == R.string.recommended) stringResource(note, algorithm.label) else stringResource(note),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (algorithm.isSecure) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Spacing.xs),
                )
            }
        }
        LabeledField(
            value = expectedHash,
            onValueChange = onExpectedHashChange,
            label = stringResource(R.string.expected_hash, algorithm.label),
            placeholder = stringResource(R.string.hash_placeholder),
            textStyle = MaterialTheme.typography.monoLarge,
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Done,
            isError = hashError != null,
            supportingText = hashError,
            trailing = {
                IconButton(onClick = onPaste) {
                    Icon(painterResource(R.drawable.ic_content_paste), stringResource(R.string.paste_hash))
                }
            },
        )
    }
}
