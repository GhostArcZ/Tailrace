package com.tailrace.app.ui.newdownload

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.CategoryTile
import com.tailrace.app.ui.components.DownloadButtons
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.clockText
import com.tailrace.app.ui.components.labelRes
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.shape

@Composable
fun NewDownloadContent(
    state: NewDownloadUiState,
    onEvent: (NewDownloadEvent) -> Unit,
    showPasteChip: Boolean,
    onPasteLink: () -> Unit,
    onPasteHash: () -> Unit,
    onPickFolder: () -> Unit,
    onLater: () -> Unit,
    modifier: Modifier = Modifier,
    onDownloadNow: () -> Unit = { onEvent(NewDownloadEvent.DownloadNow) },
    onOpenTorrentFile: () -> Unit = {},
    onOtherVideos: () -> Unit = {},
    onOpenInBrowser: () -> Unit = {},
    onCopyLink: () -> Unit = {},
    @androidx.annotation.StringRes pasteChipLabel: Int = R.string.paste_link,
    freeBytes: Long? = null,
) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.m),
            verticalArrangement = Arrangement.spacedBy(Spacing.m + Spacing.xs / 2),
        ) {
            val linkError = when (state.probe) {
                ProbeState.InvalidUrl -> stringResource(R.string.link_error_invalid)
                ProbeState.Unreachable -> stringResource(R.string.link_error_unreachable)
                is ProbeState.HttpError -> when (state.probe.code) {
                    in ACCESS_ERRORS -> stringResource(R.string.link_error_access, state.probe.code)
                    HTTP_NOT_FOUND -> stringResource(R.string.link_error_not_found)
                    else -> stringResource(R.string.link_error_http, state.probe.code)
                }
                is ProbeState.StreamRefused -> stringResource(
                    when (state.probe.reason) {
                        StreamRefusal.LIVE -> R.string.link_error_stream_live
                        StreamRefusal.PROTECTED -> R.string.link_error_stream_protected
                        StreamRefusal.UNSUPPORTED -> R.string.link_error_stream_unsupported
                    },
                )
                else -> if (state.pastedNoLink) stringResource(R.string.paste_no_link) else null
            }
            if (state.video != null) {
                VideoForm(state, linkError, onEvent, onRename = { renaming = true }, onOtherVideos)
                Options(state, onEvent, onPickFolder, onPasteHash, freeBytes, onCopyLink)
                return@Column
            }
            Text(
                text = stringResource(R.string.new_download_title),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier
                    .padding(horizontal = Spacing.xs)
                    .semantics { heading() },
            )
            val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
            LabeledField(
                value = state.link,
                onValueChange = { onEvent(NewDownloadEvent.LinkChanged(it)) },
                label = stringResource(R.string.link_label),
                placeholder = stringResource(R.string.link_placeholder),
                leadingIcon = R.drawable.ic_link,
                isError = linkError != null,
                supportingText = linkError,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
                onKeyboardAction = {
                    keyboard?.hide()
                    if (state.canStart) onDownloadNow()
                },
                trailing = if (state.link.isNotEmpty()) {
                    {
                        IconButton(onClick = { onEvent(NewDownloadEvent.ClearLink) }) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_link))
                        }
                    }
                } else {
                    null
                },
            )
            // The server may only have been busy, or the phone without a network for a moment.
            AnimatedVisibility(visible = state.canRetry) {
                androidx.compose.material3.FilledTonalButton(onClick = { onEvent(NewDownloadEvent.Retry) }) { Text(stringResource(R.string.action_retry)) }
            }
            // Paste a copied link, or start from a .torrent file instead of a link.
            AnimatedVisibility(visible = state.link.isEmpty()) {
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    if (showPasteChip) {
                        AssistChip(
                            onClick = onPasteLink,
                            label = { Text(stringResource(pasteChipLabel)) },
                            leadingIcon = {
                                Icon(
                                    painterResource(R.drawable.ic_content_paste),
                                    contentDescription = null,
                                    modifier = Modifier.size(AssistChipDefaults.IconSize),
                                )
                            },
                            shape = ShapeTokens.Chip,
                            modifier = Modifier.heightIn(min = Dimens.Chip),
                        )
                    }
                    AssistChip(
                        onClick = onOpenTorrentFile,
                        label = { Text(stringResource(R.string.torrent_open_file)) },
                        leadingIcon = {
                            Icon(
                                painterResource(R.drawable.ic_torrent),
                                contentDescription = null,
                                modifier = Modifier.size(AssistChipDefaults.IconSize),
                            )
                        },
                        shape = ShapeTokens.Chip,
                        modifier = Modifier.heightIn(min = Dimens.Chip),
                    )
                }
            }

            AnimatedContent(
                targetState = state.probe,
                contentKey = { it::class },
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                // Checking the link and the file card it turns into are the same height, so the sheet
                // doesn't change size while it opens or when the answer comes.
                modifier = Modifier.heightIn(min = if (state.probe is ProbeState.Probing || state.probe is ProbeState.Ready || state.probe is ProbeState.Stream) PreviewHeight else 0.dp),
                label = "probe",
            ) { probe ->
                when (probe) {
                    ProbeState.Probing -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = PreviewHeight)
                            .padding(vertical = Spacing.s),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                    ) {
                        AppLoadingIndicator(modifier = Modifier.size(Dimens.CategoryTile))
                        Text(
                            stringResource(R.string.checking_link),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is ProbeState.Ready -> PreviewCard(
                        result = probe.result,
                        fileName = state.fileName,
                        onRename = { renaming = true },
                    )
                    is ProbeState.Stream -> StreamPreview(
                        info = probe.info,
                        state = state,
                        onQuality = { onEvent(NewDownloadEvent.QualityChanged(it)) },
                        onRename = { renaming = true },
                    )
                    else -> Box(Modifier.fillMaxWidth())
                }
            }

            AnimatedVisibility(visible = state.isWebPage) { WebPageNotice(onOpenInBrowser) }

            Options(state = state, onEvent = onEvent, onPickFolder = onPickFolder, onPasteHash = onPasteHash, freeBytes = freeBytes)
        }

        // Kept visible at the bottom even when Verify checksum or stream qualities expand the form.
        DownloadButtons(enabled = state.canStart, onDownload = onDownloadNow, onLater = onLater)
    }

    if (renaming) {
        RenameDialog(
            current = state.fileName,
            onDismiss = { renaming = false },
            onConfirm = {
                renaming = false
                onEvent(NewDownloadEvent.Rename(it))
            },
        )
    }
}

/** A streaming video: its card (name, length, about how big) and, when it comes in several, the qualities to pick from. */
@Composable
private fun StreamPreview(info: StreamInfo, state: NewDownloadUiState, onQuality: (Int) -> Unit, onRename: () -> Unit) {
    val quality = info.qualities[state.qualityIndex.coerceIn(0, info.qualities.lastIndex)]
    val category = if (info.audioOnly) FileCategory.AUDIO else FileCategory.VIDEO
    val size = info.shownBytes(quality)
    val meta = listOfNotNull(
        stringResource(if (info.audioOnly) R.string.preview_stream_audio else R.string.preview_stream),
        clockText(info.durationSec.toLong()),
        // With only one there are no tiles to say it.
        quality.label.takeIf { info.qualities.size == 1 && it.isNotBlank() },
        quality.codec.takeIf { info.qualities.size == 1 },
        size?.let { stringResource(R.string.preview_about_size, bytesText(it)) },
    ).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.extendedColors.card, GroupPosition.Single.shape())
                .padding(RowPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RowPadding),
        ) {
            CategoryTile(category, size = Dimens.CategoryTileLarge, iconSize = Dimens.IconLarge)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
                Text(state.fileName, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRename) {
                Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.action_rename), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        QualityPicker(state.options, state.option, playing = null, onQuality)
    }
}

/** A video picked in the Browser: what it is, the qualities it comes in, and the way to the page's other videos. */
@Composable
private fun VideoForm(state: NewDownloadUiState, error: String?, onEvent: (NewDownloadEvent) -> Unit, onRename: () -> Unit, onOtherVideos: () -> Unit) {
    VideoHead(state, onRename)
    state.existing?.let { ExistingVideo(it, onOpen = { onEvent(NewDownloadEvent.OpenExisting) }) }
    if (error != null) VideoError(error, onRetry = { onEvent(NewDownloadEvent.Retry) })
    if (state.probe is ProbeState.Probing) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m), modifier = Modifier.heightIn(min = Dimens.QualityTile)) {
            AppLoadingIndicator(modifier = Modifier.size(Dimens.CategoryTile))
            Text(stringResource(R.string.checking_video), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    QualityPicker(state.options, state.option, state.playing) { onEvent(NewDownloadEvent.QualityChanged(it)) }
    if (state.others > 0) {
        GroupedItem(position = GroupPosition.Single, onClick = onOtherVideos) {
            OptionRow(icon = R.drawable.ic_videocam) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.other_videos), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        pluralStringResource(R.plurals.other_videos_count, state.others, state.others),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PreviewCard(result: ProbeResult, fileName: String, onRename: () -> Unit) {
    val meta = listOfNotNull(
        stringResource(result.category.labelRes()),
        result.totalBytes?.let { bytesText(it) } ?: stringResource(R.string.size_unknown),
        stringResource(if (result.resumable) R.string.preview_resumable else R.string.preview_not_resumable),
    ).joinToString(" · ")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.extendedColors.card, GroupPosition.Single.shape())
            .padding(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowPadding),
    ) {
        CategoryTile(result.category, size = Dimens.CategoryTileLarge, iconSize = Dimens.IconLarge)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
            Text(fileName, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onRename) {
            Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.action_rename), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The link is a page: what to do to get the file or the video on it. Downloading still saves the page itself. */
@Composable
private fun WebPageNotice(onOpenInBrowser: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer, GroupPosition.Single.shape())
            .padding(RowPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Text(
            stringResource(R.string.link_web_page),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Button(onClick = onOpenInBrowser) {
            Icon(painterResource(R.drawable.ic_public), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.open_in_browser))
        }
    }
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_file)) },
        text = {
            LabeledField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.file_name_label),
                keyboardType = KeyboardType.Text,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** The height of the file card (its tile and padding), which checking the link takes the room of too. */
private val PreviewHeight = Dimens.CategoryTileLarge + RowPadding * 2

private val previewReady = NewDownloadUiState(
    link = "https://cdn.example.com/media/mountain-trail-4k.mp4",
    probe = ProbeState.Ready(
        ProbeResult(
            finalUrl = "https://cdn.example.com/media/mountain-trail-4k.mp4",
            fileName = "mountain-trail-4k.mp4",
            category = FileCategory.VIDEO,
            mimeType = "video/mp4",
            totalBytes = 1_218_000_000,
            resumable = true,
            etag = null,
            lastModified = null,
        ),
    ),
    fileName = "mountain-trail-4k.mp4",
    folder = "Movies/Downloads",
    connections = 8,
    wifiOnly = true,
)

@com.tailrace.app.ui.components.ScreenPreviews
@Composable
private fun NewDownloadPreview() {
    PreviewTheme {
        NewDownloadContent(previewReady, {}, showPasteChip = false, onPasteLink = {}, onPasteHash = {}, onPickFolder = {}, onLater = {})
    }
}

@Preview(name = "Probing", widthDp = 390, heightDp = 700, showBackground = true)
@Composable
private fun NewDownloadProbingPreview() {
    PreviewTheme {
        NewDownloadContent(
            NewDownloadUiState(link = "https://example.com/big.iso", probe = ProbeState.Probing, folder = "Download/Tailrace"),
            {},
            showPasteChip = false,
            onPasteLink = {},
            onPasteHash = {},
            onPickFolder = {},
            onLater = {},
        )
    }
}

@Preview(name = "Empty with paste chip, verify open", widthDp = 390, heightDp = 1000, showBackground = true)
@Composable
private fun NewDownloadEmptyPreview() {
    PreviewTheme {
        NewDownloadContent(
            NewDownloadUiState(folder = "Download/Tailrace", verifyExpanded = true),
            {},
            showPasteChip = true,
            onPasteLink = {},
            onPasteHash = {},
            onPickFolder = {},
            onLater = {},
        )
    }
}

@Preview(name = "Web page", widthDp = 390, heightDp = 700, showBackground = true)
@Composable
private fun NewDownloadWebPagePreview() {
    PreviewTheme {
        NewDownloadContent(
            NewDownloadUiState(
                link = "https://example.com/videos/42",
                probe = ProbeState.Ready(ProbeResult("https://example.com/videos/42", "42.html", FileCategory.DOCUMENT, "text/html", null, false, null, null)),
                fileName = "42.html",
                folder = "Download/Tailrace",
            ),
            {},
            showPasteChip = false,
            onPasteLink = {},
            onPasteHash = {},
            onPickFolder = {},
            onLater = {},
        )
    }
}

@Preview(name = "Invalid link", widthDp = 390, heightDp = 700, showBackground = true)
@Composable
private fun NewDownloadErrorPreview() {
    PreviewTheme {
        NewDownloadContent(
            NewDownloadUiState(link = "cdn.example com/file", probe = ProbeState.InvalidUrl, folder = "Download/Tailrace"),
            {},
            showPasteChip = false,
            onPasteLink = {},
            onPasteHash = {},
            onPickFolder = {},
            onLater = {},
        )
    }
}
