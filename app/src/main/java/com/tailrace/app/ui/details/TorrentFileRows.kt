package com.tailrace.app.ui.details

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.ui.components.CategoryTile
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.shape
import com.tailrace.app.util.Formatters

/**
 * A folder: its name on up to two lines, how much is in it, one priority for all of it, and with
 * [ticks] a box that takes all of it or leaves it out.
 */
@Composable
internal fun FolderHeader(
    folder: FolderNode,
    expanded: Boolean,
    onToggle: () -> Unit,
    editable: Boolean,
    ticks: Boolean,
    onPriority: (List<TorrentFile>, FilePriority) -> Unit,
) {
    val rotation by androidx.compose.animation.core.animateFloatAsState(if (expanded) 180f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "folder")
    val state = stringResource(if (expanded) R.string.folder_open else R.string.folder_closed)
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (ticks) {
            Box(
                modifier = Modifier
                    // Over the middle of the boxes of the files below it.
                    .padding(start = Spacing.m - (Dimens.MinTouchTarget - RowSlot) / 2)
                    .size(Dimens.MinTouchTarget)
                    .clip(CircleShape)
                    .triStateToggleable(
                        state = folder.taken,
                        role = Role.Checkbox,
                        // Ticked again, only the files left out come back: the others keep their priority.
                        onClick = {
                            if (folder.taken == ToggleableState.On) {
                                onPriority(folder.allFiles, FilePriority.SKIP)
                            } else {
                                onPriority(folder.allFiles.filter { !it.wanted }, FilePriority.NORMAL)
                            }
                        },
                    )
                    .semantics { contentDescription = folder.name },
                contentAlignment = Alignment.Center,
            ) {
                TriStateCheckbox(state = folder.taken, onClick = null)
            }
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(MaterialTheme.shapes.medium)
                .clickable(onClickLabel = stringResource(if (expanded) R.string.folder_close_action else R.string.folder_open_action), onClick = onToggle)
                .semantics { stateDescription = state }
                .heightIn(min = Dimens.MinTouchTarget)
                .padding(start = if (ticks) Spacing.xs else Spacing.m, top = Spacing.xs, bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (ticks) Spacing.s else Spacing.m),
        ) {
            Box(if (ticks) Modifier else Modifier.width(RowSlot), contentAlignment = Alignment.Center) {
                Icon(painterResource(if (expanded) R.drawable.ic_folder_open else R.drawable.ic_folder), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(Dimens.IconMedium))
            }
            Column(Modifier.weight(1f)) {
                NameText(folder.name, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 2)
                Text(
                    pluralStringResource(R.plurals.torrent_file_count, folder.allFiles.size, folder.allFiles.size) + " · " + bytesText(folder.totalBytes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                painterResource(R.drawable.ic_expand_more),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(Dimens.IconMedium)
                    .graphicsLayer { rotationZ = rotation },
            )
        }
        // One priority for all of them: theirs when they share it, "Mixed" when not.
        if (editable) PriorityButton(folder.sharedPriority, folder.name, { onPriority(folder.allFiles, it) }, onAddWebLink = null, forFolder = true)
    }
}

/**
 * A file: what kind it is (with [ticks], a box to take it or leave it out), its whole name on as
 * many lines as it needs, its size and how far it is, and its priority.
 */
@Composable
internal fun TorrentFileItem(
    file: TorrentFile,
    position: GroupPosition,
    editable: Boolean,
    ticks: Boolean,
    hasWebLink: Boolean,
    onPriority: (FilePriority) -> Unit,
    onAddWebLink: (() -> Unit)?,
    /** A tap on the row: opens the file when it can be, else says why not; null, the row isn't tapped. */
    onClick: (() -> Unit)? = null,
) {
    val skipped = !file.wanted
    val tapped = when {
        ticks -> Modifier.toggleable(value = file.wanted, role = Role.Checkbox, onValueChange = { onPriority(if (it) FilePriority.NORMAL else FilePriority.SKIP) })
        onClick != null -> Modifier.clickable(onClick = onClick)
        else -> Modifier
    }
    Surface(shape = position.shape(), color = MaterialTheme.extendedColors.cardInset, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = tapped.heightIn(min = FileRowHeight).padding(start = Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            if (ticks) {
                Box(Modifier.width(RowSlot), contentAlignment = Alignment.Center) { Checkbox(checked = file.wanted, onCheckedChange = null) }
            } else {
                CategoryTile(
                    FileCategory.of(null, file.name),
                    size = RowSlot,
                    iconSize = Dimens.IconSmall,
                    shape = ShapeTokens.Chip,
                    modifier = Modifier.alpha(if (skipped) SKIPPED_ALPHA else 1f),
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = Spacing.m, top = Spacing.s, bottom = Spacing.s),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2),
            ) {
                NameText(
                    file.name,
                    style = MaterialTheme.typography.bodyMediumEmphasized,
                    maxLines = NAME_LINES,
                    color = if (skipped) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(
                        // A box left empty says by itself that the file isn't fetched.
                        if (ticks && skipped) bytesText(file.sizeBytes) else fileStatus(file),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hasWebLink) {
                        Icon(painterResource(R.drawable.ic_link), contentDescription = stringResource(R.string.web_seed_has_link), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                    }
                }
                if (file.wanted && !file.isDone && file.downloadedBytes > 0) {
                    DownloadProgressBar(progress = file.progress, thickness = Dimens.ThinProgress / 2, modifier = Modifier.padding(top = Spacing.xs / 2))
                }
            }
            when {
                // Left out by its box: no priority to pick, but its room stays, so no name moves.
                ticks && skipped -> Spacer(Modifier.width(Dimens.MinTouchTarget))
                // No Open button: a tap on the row opens the file.
                editable -> PriorityButton(file.priority, file.name, onPriority, onAddWebLink, forFolder = false)
                else -> Spacer(Modifier.width(Spacing.m))
            }
        }
    }
}

/** The name of a file or a folder, over up to [maxLines] lines; read aloud as it is written. */
@Composable
internal fun NameText(name: String, style: TextStyle, maxLines: Int, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Text(
        // Kept together (a first-strong isolate), so a right-to-left screen doesn't move its dots and brackets.
        remember(name, rtl) { breakableName(name).let { if (rtl) "\u2068$it\u2069" else it } },
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clearAndSetSemantics { text = AnnotatedString(name) },
    )
}

/**
 * [name] with places a line may end at after each dot, underscore and hyphen (zero-width spaces):
 * "The.Show.S01E01.1080p.mkv" has no space, and would break in the middle of a word. None before
 * the ending, so ".mkv" is never alone on a line.
 */
internal fun breakableName(name: String): String {
    val ending = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    return buildString(name.length + 16) {
        name.forEachIndexed { i, c ->
            append(c)
            if (i in 1..<ending - 1 && c in "._-") append('\u200B')
        }
    }
}

/** "1.2 GB · 58%", "High · 1.2 GB · Done", "640 MB · Not downloaded": the button shows a priority only as its sign. */
@Composable
private fun fileStatus(file: TorrentFile): String {
    val size = bytesText(file.sizeBytes)
    val status = when {
        !file.wanted -> stringResource(R.string.torrent_file_skipped, size)
        file.isDone -> stringResource(R.string.torrent_file_done, size)
        file.downloadedBytes > 0 -> "$size · ${stringResource(R.string.percent, Formatters.percent(file.progress))}"
        else -> size
    }
    return when (file.priority) {
        FilePriority.HIGH -> "${stringResource(R.string.file_priority_high)} · $status"
        FilePriority.LOW -> "${stringResource(R.string.file_priority_low)} · $status"
        FilePriority.NORMAL, FilePriority.SKIP -> status
    }
}

internal val FileTile = 40.dp

/** What starts a row of the file list: the kind of file, a box to tick or a folder's sign, all in one column. */
private val RowSlot = 32.dp
private val FileRowHeight = 56.dp

/** The lines a file's name may take; the priority menu has the whole of a longer one. */
private const val NAME_LINES = 4

/** Folders deeper than this start where the one above does: the names keep their room. */
internal const val INDENTED_DEPTH = 4

/** States where a torrent's files are being saved or checked: their priorities wait. */
internal val fixedStates = setOf(DownloadStatus.PUBLISHING, DownloadStatus.VERIFYING, DownloadStatus.PROCESSING, DownloadStatus.QUARANTINED)
private const val SKIPPED_ALPHA = 0.45f
