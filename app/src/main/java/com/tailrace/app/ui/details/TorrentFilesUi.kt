package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors

// A torrent's files in Details, each with its priority, and the web sources that serve them.

/**
 * The torrent's files as a card of a lazy list: how many are wanted, then an M3 grouped list. The
 * files at the top come first, then the folders, each a header with its size that opens and closes
 * to show what is in it. Each row: the kind of file, its whole name, size and how far it is, and
 * a priority button (High, Normal, Low, Don't download; a web link for it), also once finished (a
 * file left out can still be fetched). A tap on a row opens its file.
 *
 * Used by Details and the Add torrent sheet (nothing fetched yet, no file to open or web link to
 * add; there a tap ticks the file, [ticks], and [actions] are All and None). The list draws the card itself: [torrentFilesCard].
 */
internal fun LazyListScope.torrentFiles(
    list: TorrentFileList,
    editable: Boolean,
    onPriority: (TorrentFile, FilePriority) -> Unit,
    onFolderPriority: (List<TorrentFile>, FilePriority) -> Unit,
    onOpenFile: ((TorrentFile) -> Unit)?,
    onAddWebLink: ((TorrentFile) -> Unit)?,
    webLinked: Set<Int> = emptySet(),
    /** A box on every row to take the file or leave it out (Add torrent); a tap on the row ticks it. */
    ticks: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    item(key = "files:head", contentType = "files:head") {
        Column(Modifier.padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.xl), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
            CardHeader(icon = R.drawable.ic_folder_open, title = stringResource(R.string.torrent_files)) {
                StatusPill(pluralStringResource(R.plurals.torrent_file_count, list.files.size, list.files.size))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.torrent_files_selected, list.files.size, list.wantedCount, list.files.size, bytesText(list.wantedBytes)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                actions()
            }
        }
    }
    items(list.rows, key = { it.key }, contentType = { it::class }) { row ->
        // What a folder holds fades in as the rows below make room for it, and out as they close up.
        val motion = MaterialTheme.motionScheme
        Box(
            Modifier
                .animateItem(motion.defaultEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec())
                .padding(start = Spacing.s + Spacing.s * minOf(row.depth, INDENTED_DEPTH), end = Spacing.s, top = if (row.joined) Dimens.GroupGap else Spacing.s),
        ) {
            when (row) {
                is FileRow.Folder -> FolderHeader(
                    folder = row.node,
                    expanded = row.expanded,
                    onToggle = { list.toggle(row.node.path) },
                    editable = editable,
                    ticks = ticks,
                    onPriority = onFolderPriority,
                )
                is FileRow.File -> {
                    val file = list.file(row)
                    TorrentFileItem(
                        file = file,
                        position = row.position,
                        editable = editable,
                        ticks = ticks,
                        hasWebLink = file.index in webLinked,
                        onPriority = { onPriority(file, it) },
                        onClick = onOpenFile?.let { openFile -> { openFile(file) } },
                        onAddWebLink = onAddWebLink?.let { add -> { add(file) } },
                    )
                }
                is FileRow.ShowAll -> TextButton(onClick = { list.toggleShowAll(row.path) }) {
                    Text(
                        if (row.showing) stringResource(R.string.show_less_text) else pluralStringResource(R.plurals.torrent_show_all_files, row.count, row.count),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                    )
                }
            }
        }
    }
    item(key = "files:foot", contentType = "files:foot") {
        Spacer(Modifier.animateItem(null, MaterialTheme.motionScheme.defaultSpatialSpec(), null).height(Spacing.s))
    }
}

/**
 * Draws the card behind the rows of [torrentFiles] in the list [state] scrolls: from its first row
 * on screen to its last, and past the edge of the list where it goes on.
 */
@Composable
internal fun Modifier.torrentFilesCard(state: LazyListState, horizontalInset: Dp = 0.dp): Modifier = lazyCard(state, "files", horizontalInset)

/** The same for the rows of any list whose keys start with [name] and a colon, from its "head" to its "foot". */
@Composable
internal fun Modifier.lazyCard(state: LazyListState, name: String, horizontalInset: Dp = 0.dp): Modifier {
    val color = MaterialTheme.extendedColors.card
    return drawBehind {
        val layout = state.layoutInfo
        val rows = layout.visibleItemsInfo.filter { (it.key as? String)?.startsWith("$name:") == true }
        val first = rows.firstOrNull() ?: return@drawBehind
        val last = rows.last()
        val beyond = CardCorner.toPx()
        val top = if (first.key == "$name:head") (first.offset - layout.viewportStartOffset).toFloat() else -beyond
        val bottom = if (last.key == "$name:foot") (last.offset + last.size - layout.viewportStartOffset).toFloat() else size.height + beyond
        val inset = horizontalInset.toPx()
        clipRect {
            drawRoundRect(color, Offset(inset, top), Size(size.width - inset * 2, bottom - top), CornerRadius(CardCorner.toPx()))
        }
    }
}

/** The Files tab: the list on its own, so only the rows on screen are made. */
@Composable
internal fun TorrentFilesPage(
    download: Download,
    onPriority: (TorrentFile, FilePriority) -> Unit,
    onOpenFile: (TorrentFile) -> Unit,
    onAddWebLink: (TorrentFile) -> Unit,
    /** A folder's files (it and its sub-folders) all set to one priority. */
    onFolderPriority: (List<TorrentFile>, FilePriority) -> Unit,
    contentPadding: PaddingValues,
) {
    val torrent = download.torrent ?: return
    if (!torrent.hasMetadata || torrent.files.isEmpty()) return
    val list = rememberTorrentFileList(torrent.files, torrent.rootFolder, download.id)
    val state = rememberLazyListState()
    val webLinked = remember(torrent.webSeeds) { torrent.webSeeds.mapTo(HashSet()) { it.fileIndex } }
    LazyColumn(
        state = state,
        contentPadding = contentPadding,
        modifier = Modifier.fillMaxSize().torrentFilesCard(state, contentPadding.calculateStartPadding(LocalLayoutDirection.current)),
    ) {
        torrentFiles(
            list = list,
            // Also once finished: a file left out can still be asked for, and the torrent goes on
            // to fetch it. Not while its files are being saved or checked.
            editable = download.status !in fixedStates && torrent.checking == null,
            onPriority = onPriority,
            onFolderPriority = onFolderPriority,
            onOpenFile = onOpenFile,
            onAddWebLink = onAddWebLink,
            webLinked = webLinked,
        )
    }
}

/** As [ShapeTokens.Card]. */
private val CardCorner = 28.dp
