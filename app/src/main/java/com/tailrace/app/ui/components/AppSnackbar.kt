package com.tailrace.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.util.Formatters

/** Shows [visuals] in place of the message on screen: a line of them would tell of things long done. */
suspend fun SnackbarHostState.showNow(visuals: SnackbarVisuals): SnackbarResult {
    currentSnackbarData?.dismiss()
    return showSnackbar(visuals)
}

/** [showNow] for a few words, and [actionLabel] when there is something to do about it. */
suspend fun SnackbarHostState.showNow(message: String, actionLabel: String? = null, duration: SnackbarDuration = SnackbarDuration.Short): SnackbarResult {
    currentSnackbarData?.dismiss()
    return showSnackbar(message, actionLabel, duration = duration)
}

/** "Download started", which goes on to show how far the download [id] is. */
class StartedVisuals(val id: Long, override val message: String, override val actionLabel: String) : SnackbarVisuals {
    override val withDismissAction = false
    override val duration = SnackbarDuration.Long
}

/**
 * A short message over the screen: a card like the navigation under it, dark on a dark screen and
 * light on a light one (Material's own is the other way round).
 */
@Composable
fun AppSnackbar(data: SnackbarData) = SnackbarCard(data) {
    Text(data.visuals.message, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = Spacing.s, top = Spacing.xs, bottom = Spacing.xs))
}

/** A download just started, as it is in the list. [download] as it is now; null until it is read, and once it is removed. */
@Composable
fun StartedSnackbar(data: SnackbarData, download: Download?) {
    // Removed while this shows it: there is nothing left to say, or to view.
    var read by remember(data) { mutableStateOf(false) }
    LaunchedEffect(data, download == null) { if (download != null) read = true else if (read) data.dismiss() }
    if (download == null) return AppSnackbar(data)
    SnackbarCard(data) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            FileTile(download.category, download.thumbnail(), size = Dimens.CategoryTileSmall)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                val status = download.status
                Text(download.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (status.isTransferring) DownloadProgressBar(
                    // No data moves while the parts are joined, as in the list.
                    download.progress.takeIf { status != DownloadStatus.PROCESSING },
                    Modifier.clearAndSetSemantics {},
                    // The usual track is all but this card's colour.
                    trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                )
                val progress = download.progress?.takeIf { status == DownloadStatus.DOWNLOADING && it > 0f }
                // The speed is left out where it doesn't fit beside the percent, rather than cut in half.
                WholeText(
                    text = if (progress != null) stringResource(R.string.started_progress, Formatters.percent(progress), speedText(download.bytesPerSecond)) else shortStatus(download),
                    short = if (progress != null) stringResource(R.string.percent, Formatters.percent(progress)) else shortStatus(download),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status.isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SnackbarCard(data: SnackbarData, content: @Composable () -> Unit) {
    val action = data.visuals.actionLabel
    val close = data.visuals.withDismissAction
    Surface(
        modifier = Modifier.padding(horizontal = Dimens.ScreenGutter, vertical = Spacing.s).widthIn(max = Dimens.SheetDialogMaxWidth).fillMaxWidth(),
        shape = ShapeTokens.Card,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = Dimens.MessageShadow,
    ) {
        MessageAndButtons(
            modifier = Modifier.heightIn(min = Dimens.NavBarHeight).padding(horizontal = Spacing.m, vertical = Spacing.s),
            message = content,
        ) {
            if (action != null) {
                Button(
                    onClick = data::performAction,
                    colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer),
                    contentPadding = PaddingValues(horizontal = Spacing.l),
                ) { Text(action, style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1, softWrap = false) }
            }
            if (close) {
                IconButton(onClick = data::dismiss) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) }
            }
        }
    }
}

/**
 * [message] with the [buttons] at its end; under it where they would take more than [share] of the
 * width, or leave a word of the message too little room for it (large text, a long word).
 */
@Composable
internal fun MessageAndButtons(modifier: Modifier, share: Float = 0.5f, message: @Composable () -> Unit, buttons: @Composable RowScope.() -> Unit) {
    Layout(
        contents = listOf(message, { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s), content = buttons) }),
        modifier = modifier,
    ) { (messages, rows), constraints ->
        val width = constraints.maxWidth
        val gap = Spacing.m.roundToPx()
        val end = rows.single().measure(Constraints(maxWidth = width))
        val taken = if (end.width == 0) 0 else end.width + gap
        val beside = taken <= width * share && messages.single().minIntrinsicWidth(Constraints.Infinity) <= width - taken
        val text = messages.single().measure(Constraints.fixedWidth(if (beside) width - taken else width))
        val under = Spacing.xs.roundToPx()
        val height = (if (beside) maxOf(text.height, end.height) else text.height + under + end.height).coerceAtLeast(constraints.minHeight)
        layout(width, height) {
            if (beside) {
                text.placeRelative(0, (height - text.height) / 2)
                end.placeRelative(width - end.width, (height - end.height) / 2)
            } else {
                text.placeRelative(0, 0)
                end.placeRelative(width - end.width, height - end.height)
            }
        }
    }
}
