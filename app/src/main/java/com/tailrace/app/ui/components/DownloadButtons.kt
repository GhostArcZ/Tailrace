package com.tailrace.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing

/**
 * The buttons at the bottom of every sheet that starts a download: Later, where there is one, and
 * Download now. The Download button is always the last one, on the right (on the left in Arabic).
 */
@Composable
fun DownloadButtons(
    enabled: Boolean,
    onDownload: () -> Unit,
    onLater: (() -> Unit)?,
    /** What the right one says ("Download 3"). */
    label: String = stringResource(R.string.download_now),
) {
    FittingButtonRow(
        weights = if (onLater != null) listOf(2f, 3f) else listOf(1f),
        spacing = Spacing.s + Spacing.xs / 2,
        modifier = Modifier.padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.s, bottom = Spacing.xxl),
    ) {
        if (onLater != null) {
            FilledTonalButton(onClick = onLater, enabled = enabled, modifier = Modifier.heightIn(min = Dimens.MainButton)) {
                Label(R.drawable.ic_schedule, stringResource(R.string.later))
            }
        }
        Button(onClick = onDownload, enabled = enabled, modifier = Modifier.heightIn(min = Dimens.MainButton)) {
            Label(R.drawable.ic_download, label)
        }
    }
}

@Composable
private fun Label(@DrawableRes icon: Int, text: String) {
    Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
    Text(text, style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.padding(start = Spacing.s), maxLines = 1, softWrap = false)
}
