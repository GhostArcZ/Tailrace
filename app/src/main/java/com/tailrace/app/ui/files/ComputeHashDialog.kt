package com.tailrace.app.ui.files

import com.tailrace.app.ui.components.copyText

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.TailraceFilterChip
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.mono
import com.tailrace.app.util.Formatters
import kotlinx.coroutines.launch

/** Compute any supported hash of a finished file and copy it. Nothing is stored. */
@Composable
fun ComputeHashDialog(
    state: HashDialogState,
    onAlgorithmChange: (HashAlgorithm) -> Unit,
    onCompute: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(state.result) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.compute_hash)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Text(state.fileName, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
                ) {
                    HashAlgorithm.entries.forEach { option ->
                        TailraceFilterChip(
                            selected = option == state.algorithm,
                            onClick = { onAlgorithmChange(option) },
                            label = option.label,
                            emphasized = true,
                            height = Dimens.ChipSmall,
                        )
                    }
                }
                Column(
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    when {
                        state.progress != null -> {
                            Text(stringResource(R.string.computing, Formatters.percent(state.progress)), style = MaterialTheme.typography.bodyMedium)
                            DownloadProgressBar(progress = state.progress)
                        }
                        state.result != null -> {
                            Text(
                                stringResource(R.string.computed_hash_label, state.algorithm.label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            // In full: people compare hashes by eye.
                            SelectionContainer {
                                Text(state.result, style = MaterialTheme.typography.mono)
                            }
                        }
                        state.failed -> Text(
                            stringResource(R.string.files_hash_unavailable),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            val result = state.result
            if (result != null) {
                TextButton(onClick = {
                    scope.launch { clipboard.copyText(result, null, null, label = state.algorithm.label) }
                    copied = true
                }) { Text(stringResource(if (copied) R.string.copied else R.string.action_copy)) }
            } else {
                TextButton(onClick = onCompute, enabled = state.progress == null) { Text(stringResource(R.string.compute)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
