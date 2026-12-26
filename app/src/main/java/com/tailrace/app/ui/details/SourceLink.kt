package com.tailrace.app.ui.details

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.MonoBox
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing

// The link a download comes from, and the links it came from before (Change link).

@Composable
internal fun SourceLink(download: Download, onChangeLink: () -> Unit, onCopyLink: (String) -> Unit) {
    var showHistory by rememberSaveable { mutableStateOf(false) }
    val copyLabel = stringResource(R.string.copy_link)
    if (download.isPageMade) {
        Text(
            text = stringResource(R.string.source_link_page_made),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        MonoBox(download.url, onCopy = { onCopyLink(download.url) }, copyLabel = copyLabel)
        // Once finished, swapping mirrors no longer applies; keep the card focused on the link and its history.
        if (download.status != DownloadStatus.COMPLETED) {
            Text(
                text = stringResource(if (download.isStream) R.string.source_link_help_stream else R.string.source_link_help_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // A stream's pieces come from signed addresses the playlist hands out: swapping the link makes no sense.
            if (!download.isStream) FilledTonalButton(
                onClick = onChangeLink,
                enabled = download.canChangeLink,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Dimens.TonalButton),
            ) {
                Icon(painterResource(R.drawable.ic_edit), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    stringResource(R.string.change_link),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    modifier = Modifier.padding(start = Spacing.s),
                )
            }
        }
        if (download.linkHistory.size > 1) {
            TextButton(onClick = { showHistory = !showHistory }) {
                Text(pluralStringResource(R.plurals.link_history, download.linkHistory.size, download.linkHistory.size))
            }
            AnimatedVisibility(visible = showHistory, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    download.linkHistory.asReversed().forEach { entry ->
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            Text(
                                dateTimeText(entry.addedAt),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            MonoBox(entry.url, onCopy = { onCopyLink(entry.url) }, copyLabel = copyLabel)
                        }
                    }
                }
            }
        }
    }
}
