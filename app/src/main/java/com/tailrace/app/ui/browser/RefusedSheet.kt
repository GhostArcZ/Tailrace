package com.tailrace.app.ui.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.tailrace.app.R
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.FittingButtonRow
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing

/** The video in the page's player can't be saved: why, and what can be done instead. */
@Composable
internal fun RefusedSheet(
    reason: StreamRefusal,
    /** The page has others that can be saved. */
    others: Int,
    onOthers: () -> Unit,
    onPasteLink: () -> Unit,
    onLookAgain: () -> Unit,
    onDismiss: () -> Unit,
) {
    AdaptiveSheet(onDismissRequest = onDismiss) { RefusedContent(reason, others, onOthers, onPasteLink, onLookAgain) }
}

@Composable
internal fun RefusedContent(reason: StreamRefusal, others: Int, onOthers: () -> Unit, onPasteLink: () -> Unit, onLookAgain: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.s, bottom = Spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Icon(painterResource(R.drawable.ic_block), contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(Dimens.HeroIcon))
        Text(
            stringResource(R.string.video_refused),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(
                when (reason) {
                    StreamRefusal.LIVE -> R.string.video_refused_live
                    StreamRefusal.PROTECTED -> R.string.video_refused_protected
                    StreamRefusal.UNSUPPORTED -> R.string.link_error_stream_unsupported
                },
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (others > 0) TextButton(onClick = onOthers) { Text(stringResource(R.string.other_videos)) }
        FittingButtonRow(weights = listOf(1f, 1f), spacing = Spacing.s, modifier = Modifier.padding(top = Spacing.s)) {
            FilledTonalButton(onClick = onPasteLink, modifier = Modifier.heightIn(min = Dimens.MainButton)) { Text(stringResource(R.string.paste_a_link), maxLines = 1, softWrap = false) }
            Button(onClick = onLookAgain, modifier = Modifier.heightIn(min = Dimens.MainButton)) { Text(stringResource(R.string.browser_sheet_refresh), maxLines = 1, softWrap = false) }
        }
    }
}
