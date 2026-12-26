package com.tailrace.app.ui.newdownload

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.ui.components.VideoPicture
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.components.shortStatus
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors

/** The video picked in the Browser, in place of its link: its picture and length, what it will be called, its site. */
@Composable
internal fun VideoHead(state: NewDownloadUiState, onRename: () -> Unit) {
    val video = state.video ?: return
    val name = state.fileName.substringBeforeLast('.').ifBlank { video.title ?: video.site.orEmpty() }
    // With nothing to choose there are no quality tiles, which say how big it is.
    val only = state.option.takeIf { state.options.size == 1 }
    val meta = listOfNotNull(video.site?.takeIf { it.isNotEmpty() }, only?.label?.takeIf { it.isNotBlank() }, only?.codec, only?.let { sizeText(it) }).joinToString(" · ")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
        VideoPicture(state.picture, state.videoSeconds)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
            Text(
                name,
                style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onRename, enabled = state.fileName.isNotBlank()) {
            Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.action_rename))
        }
    }
}

/** The video is one of the downloads already: opens the file, or shows the download that isn't finished. */
@Composable
internal fun ExistingVideo(existing: Download, onOpen: () -> Unit) {
    val done = existing.status == DownloadStatus.COMPLETED
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer, ShapeTokens.Banner)
            .padding(start = Spacing.l, end = Spacing.s, top = Spacing.s, bottom = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        val onColor = MaterialTheme.colorScheme.onSecondaryContainer
        Icon(painterResource(if (done) R.drawable.ic_check else R.drawable.ic_download), contentDescription = null, tint = onColor, modifier = Modifier.size(Dimens.IconMedium))
        Column(Modifier.weight(1f)) {
            Text(stringResource(if (done) R.string.video_have else R.string.video_have_unfinished), style = MaterialTheme.typography.titleSmall, color = onColor)
            val saved = existing.completedAt?.takeIf { done }
            Text(
                if (saved == null) shortStatus(existing) else "${bytesText(existing.totalBytes ?: existing.downloadedBytes)} · ${dateTimeText(saved)}",
                style = MaterialTheme.typography.bodySmall,
                color = onColor,
            )
        }
        TextButton(onClick = onOpen) { Text(stringResource(if (done) R.string.action_open else R.string.duplicate_show), color = onColor) }
    }
}

/** What went wrong with the video, and once more. */
@Composable
internal fun VideoError(text: String, onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, ShapeTokens.Banner)
            .padding(start = Spacing.l, end = Spacing.s, top = Spacing.s, bottom = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.action_retry), color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

/**
 * The qualities a video comes in, each with how it is encoded and its size, in rows of three (two with large text). More
 * than [FEW] stay folded away under All qualities, unless the picked one is among them.
 */
@Composable
internal fun QualityPicker(options: List<VideoOption>, selected: VideoOption?, playing: VideoOption?, onSelect: (Int) -> Unit) {
    if (options.size < 2) return
    var all by rememberSaveable { mutableStateOf(false) }
    val shown = if (all || options.size <= FEW || options.indexOf(selected) >= FEW) options else options.take(FEW)
    val columns = if (LocalDensity.current.fontScale >= LARGE_TEXT) 2 else 3
    Column(
        modifier = Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Text(
                stringResource(R.string.quality),
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f).alignByBaseline().semantics { heading() },
            )
            // What the mark on one of the tiles means.
            if (playing in shown) {
                Row(Modifier.alignByBaseline(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs / 2), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_play_arrow),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(Dimens.PlayMarkIcon),
                    )
                    Text(stringResource(R.string.quality_playing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            shown.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    row.forEach { option ->
                        QualityTile(
                            option = option,
                            selected = option == selected,
                            playing = option == playing,
                            onClick = { onSelect(options.indexOf(option)) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        if (shown.size < options.size) {
            TextButton(onClick = { all = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.quality_all))
                Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, modifier = Modifier.padding(start = Spacing.xs).size(Dimens.IconMedium))
            }
        }
    }
}

@Composable
private fun QualityTile(option: VideoOption, selected: Boolean, playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val spec = MaterialTheme.motionScheme.defaultEffectsSpec<androidx.compose.ui.graphics.Color>()
    val color by animateColorAsState(if (selected) scheme.primary else MaterialTheme.extendedColors.card, spec, label = "tile")
    val onColor by animateColorAsState(if (selected) scheme.onPrimary else scheme.onSurface, spec, label = "onTile")
    Row(
        modifier = modifier
            .heightIn(min = Dimens.QualityTile)
            .clip(ShapeTokens.Tile)
            .background(color)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(start = Spacing.m, end = Spacing.s, top = Spacing.s, bottom = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                option.label.ifBlank { stringResource(R.string.batch_stream) },
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = onColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            option.codec?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (selected) onColor else scheme.onSurfaceVariant) }
            option.bytes?.let { bytes ->
                val size = bytesText(bytes)
                val about = stringResource(R.string.preview_about_size, size)
                Text(
                    if (option.approximate) stringResource(R.string.quality_about_size, size) else size,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) onColor else scheme.onSurfaceVariant,
                    // The "~" is for the eyes.
                    modifier = if (option.approximate) Modifier.semantics { text = AnnotatedString(about) } else Modifier,
                )
            }
        }
        if (playing) {
            Icon(
                painterResource(R.drawable.ic_play_arrow),
                contentDescription = stringResource(R.string.quality_playing),
                tint = onColor,
                modifier = Modifier.align(Alignment.Top).size(Dimens.IconSmall),
            )
        }
    }
}

/** How big it is, "about" when that is worked out. */
@Composable
internal fun sizeText(option: VideoOption): String? = option.bytes?.let {
    if (option.approximate) stringResource(R.string.preview_about_size, bytesText(it)) else bytesText(it)
}

/** How many qualities are in sight before All qualities is tapped. */
private const val FEW = 6
private const val LARGE_TEXT = 1.3f
