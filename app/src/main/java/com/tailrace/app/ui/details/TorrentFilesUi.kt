package com.tailrace.app.ui.details

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.WebSeed
import com.tailrace.app.domain.model.WebSeedProblem
import com.tailrace.app.domain.model.WebSeedState
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.CategoryTile
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.ui.theme.shape
import com.tailrace.app.util.Formatters

// A torrent's files in Details, each with its priority, and the web sources that serve them.

/**
 * What the file list draws, a row at a time: a torrent may have thousands of files, and only the
 * rows on screen are made. Made again as [files] come in each second, but what doesn't change with
 * progress (the folders, their sizes, the rows) is carried over: see [TorrentFolders].
 */
internal class TorrentFileList(
    val files: List<TorrentFile>,
    val rows: List<FileRow>,
    private val tree: FileTree,
    private val folders: TorrentFolders,
) {
    val wantedCount: Int get() = tree.wantedCount
    val wantedBytes: Long get() = tree.wantedBytes

    /** The file [row] shows, as it is now. */
    fun file(row: FileRow.File): TorrentFile = files[tree.places.getValue(row.index)]

    fun toggle(path: String) = folders.toggle(path)

    fun toggleShowAll(path: String) = folders.toggleShowAll(path)
}

/** The files as folders, and what is said of all of them: the same until a file or a priority changes. */
internal class FileTree(val files: List<TorrentFile>) {
    val root = folderTree(files)

    /** Where in the list the file with an index is. */
    val places: Map<Int, Int> = files.withIndex().associate { (place, file) -> file.index to place }
    val wantedCount = files.count { it.wanted }
    val wantedBytes = files.sumOf { if (it.wanted) it.sizeBytes else 0 }
}

/** Which folders are open, kept while the screen lives. */
@Stable
internal class TorrentFolders(open: Set<String>, showAll: Set<String>) {
    var open by mutableStateOf(open)
        private set

    /** Folders (and the top, [ROOT_KEY]) whose every file is listed, not just the first ones. */
    var showAll by mutableStateOf(showAll)
        private set

    private var tree: FileTree? = null

    fun toggle(path: String) {
        open = if (path in open) open - path else open + path
    }

    fun toggleShowAll(path: String) {
        showAll = if (path in showAll) showAll - path else showAll + path
    }

    /** The tree of [files]: the last one, when they only got further. */
    fun treeOf(files: List<TorrentFile>): FileTree =
        tree?.takeIf { sameButForProgress(it.files, files) } ?: FileTree(files).also { tree = it }

    companion object {
        val Saver = listSaver<TorrentFolders, List<String>>(
            save = { listOf(it.open.toList(), it.showAll.toList()) },
            restore = { TorrentFolders(it[0].toSet(), it[1].toSet()) },
        )
    }
}

/** Whether two states of a torrent's file list have the same files with the same priorities. */
internal fun sameButForProgress(a: List<TorrentFile>, b: List<TorrentFile>): Boolean {
    if (a === b) return true
    if (a.size != b.size) return false
    for (i in a.indices) {
        val x = a[i]
        val y = b[i]
        if (x.index != y.index || x.priority != y.priority || x.sizeBytes != y.sizeBytes || x.path != y.path) return false
    }
    return true
}

/** The list for [files], its open folders kept for [stateKey] while the screen lives. */
@Composable
internal fun rememberTorrentFileList(
    files: List<TorrentFile>,
    /**
     * The folder the torrent makes, its files all inside it: drawn as the first row (open at
     * first), so one priority can be set for all of them. Null for a torrent of one file.
     */
    rootFolder: String?,
    stateKey: Any,
): TorrentFileList {
    // Folders are closed at first.
    val folders = rememberSaveable(stateKey, saver = TorrentFolders.Saver) { TorrentFolders(setOf(ROOT_KEY), emptySet()) }
    val tree = remember(folders, files) { folders.treeOf(files) }
    val rows = remember(tree, rootFolder, folders.open, folders.showAll) { fileRows(tree.root, rootFolder, folders.open, folders.showAll) }
    return remember(files, rows) { TorrentFileList(files, rows, tree, folders) }
}

/** One row of the file list, [depth] folders in. */
internal sealed interface FileRow {
    val key: String
    val depth: Int

    /** Joined to the row above as one group; otherwise a little apart from it. */
    val joined: Boolean

    data class Folder(val node: FolderNode, val expanded: Boolean, override val depth: Int) : FileRow {
        override val key get() = "files:d:${node.path}"
        override val joined get() = false
    }

    data class File(val index: Int, val position: GroupPosition, override val depth: Int, override val joined: Boolean) : FileRow {
        override val key get() = "files:f:$index"
    }

    /** "Show all 120 files" of the folder at [path], or "Show less". */
    data class ShowAll(val path: String, val count: Int, val showing: Boolean, override val depth: Int) : FileRow {
        override val key get() = "files:a:$path"
        override val joined get() = false
    }
}

/**
 * The rows for [root] with these folders [open]: the files at the top first, then its folders,
 * each a header with its files and folders under it while it is open.
 */
internal fun fileRows(root: FolderNode, rootFolder: String?, open: Set<String>, showAll: Set<String>): List<FileRow> = buildList {
    fun content(folder: FolderNode, path: String, first: Int, depth: Int, childDepth: Int, underHeader: Boolean) {
        val all = path in showAll
        val shown = if (all || folder.files.size <= first) folder.files else folder.files.take(first)
        shown.forEachIndexed { i, file -> add(FileRow.File(file.index, groupPosition(i, shown.size), depth, joined = i > 0 || underHeader)) }
        if (folder.files.size > first) add(FileRow.ShowAll(path, folder.files.size, all, depth))
        folder.folders.forEach { child ->
            val expanded = child.path in open
            add(FileRow.Folder(child, expanded, childDepth))
            if (expanded) content(child, child.path, COLLAPSED_SUBFOLDER, childDepth, childDepth + 1, underHeader = true)
        }
    }
    if (rootFolder == null) {
        content(root, ROOT_KEY, COLLAPSED, depth = 0, childDepth = 0, underHeader = false)
    } else {
        // The torrent's own folder holds everything: one branch, its folders a step in.
        val expanded = ROOT_KEY in open
        add(FileRow.Folder(root.named(rootFolder, ROOT_KEY), expanded, 0))
        if (expanded) content(root, ROOT_KEY, COLLAPSED, depth = 0, childDepth = 1, underHeader = true)
    }
}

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
internal fun Modifier.torrentFilesCard(state: LazyListState, horizontalInset: Dp = 0.dp): Modifier {
    val color = MaterialTheme.extendedColors.card
    return drawBehind {
        val layout = state.layoutInfo
        val rows = layout.visibleItemsInfo.filter { (it.key as? String)?.startsWith("files:") == true }
        val first = rows.firstOrNull() ?: return@drawBehind
        val last = rows.last()
        val beyond = CardCorner.toPx()
        val top = if (first.key == "files:head") (first.offset - layout.viewportStartOffset).toFloat() else -beyond
        val bottom = if (last.key == "files:foot") (last.offset + last.size - layout.viewportStartOffset).toFloat() else size.height + beyond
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

/** A folder of the torrent: its own files, its folders, and what its header says of all of them. */
internal class FolderNode(
    val name: String,
    val path: String,
    val files: List<TorrentFile>,
    val folders: List<FolderNode>,
    /** Its files and its folders' files. */
    val allFiles: List<TorrentFile>,
    val totalBytes: Long,
    /** The priority all of them have, or null when they differ. */
    val sharedPriority: FilePriority?,
    /** On when every file is fetched, Off when none is. */
    val taken: ToggleableState,
) {
    fun named(name: String, path: String) = FolderNode(name, path, files, folders, allFiles, totalBytes, sharedPriority, taken)
}

/** The torrent's files as a tree: the top (path ""), its files in order and its folders by name. */
internal fun folderTree(files: List<TorrentFile>): FolderNode {
    class Folder(val name: String, val path: String) {
        val files = ArrayList<TorrentFile>()
        val folders = HashMap<String, Folder>()
    }
    val top = Folder("", "")
    // Files of one folder mostly come one after another: the last one's folder is likely this one's.
    var last = top
    for (file in files) {
        val path = file.folder
        if (path != last.path) {
            last = top
            if (path.isNotEmpty()) {
                for (name in path.split('/')) {
                    val parent = last
                    last = parent.folders.getOrPut(name) { Folder(name, if (parent === top) name else "${parent.path}/$name") }
                }
            }
        }
        last.files += file
    }
    fun build(folder: Folder): FolderNode {
        val folders = folder.folders.values.map(::build).sortedWith(compareBy({ it.name.lowercase() }, { it.name }))
        val all = if (folders.isEmpty()) {
            folder.files
        } else {
            buildList(folder.files.size + folders.sumOf { it.allFiles.size }) {
                addAll(folder.files)
                folders.forEach { addAll(it.allFiles) }
            }
        }
        val priority = all.firstOrNull()?.priority
        return FolderNode(
            name = folder.name,
            path = folder.path,
            files = folder.files,
            folders = folders,
            allFiles = all,
            totalBytes = all.sumOf { it.sizeBytes },
            sharedPriority = priority.takeIf { all.all { it.priority == priority } },
            taken = when {
                all.all { it.wanted } -> ToggleableState.On
                all.none { it.wanted } -> ToggleableState.Off
                else -> ToggleableState.Indeterminate
            },
        )
    }
    return build(top)
}

/**
 * A folder: its name on up to two lines, how much is in it, one priority for all of it, and with
 * [ticks] a box that takes all of it or leaves it out.
 */
@Composable
private fun FolderHeader(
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
private fun TorrentFileItem(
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
private fun NameText(name: String, style: TextStyle, maxLines: Int, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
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

private data class PriorityChoice(val priority: FilePriority, @StringRes val label: Int, @DrawableRes val icon: Int)

private val priorityChoices = listOf(
    PriorityChoice(FilePriority.HIGH, R.string.file_priority_high, R.drawable.ic_priority_high),
    PriorityChoice(FilePriority.NORMAL, R.string.file_priority_normal_name, R.drawable.ic_priority_normal),
    PriorityChoice(FilePriority.LOW, R.string.file_priority_low, R.drawable.ic_priority_low),
    PriorityChoice(FilePriority.SKIP, R.string.file_priority_skip_name, R.drawable.ic_block),
)

/**
 * A priority as its sign alone, so the name has the room (a file's, or a folder's: [current] null
 * when its files differ, "Mixed"). Its menu says the whole name and changes the priority, and for
 * a file adds a web link for it.
 */
@Composable
private fun PriorityButton(
    current: FilePriority?,
    name: String,
    onPriority: (FilePriority) -> Unit,
    onAddWebLink: (() -> Unit)?,
    forFolder: Boolean,
) {
    var open by remember { mutableStateOf(false) }
    val choice = current?.let { c -> priorityChoices.first { it.priority == c } }
    val label = choice?.let { stringResource(it.label) } ?: stringResource(R.string.file_priority_mixed)
    val description = stringResource(R.string.file_priority_of, name, label)
    Box {
        Box(
            modifier = Modifier
                .size(Dimens.MinTouchTarget)
                .clip(CircleShape)
                .clickable(role = Role.Button) { open = true }
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            val high = current == FilePriority.HIGH
            Box(
                modifier = Modifier
                    .size(PrioritySign)
                    .background(if (high) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(choice?.icon ?: R.drawable.ic_tune),
                    contentDescription = null,
                    tint = if (high) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Dimens.IconMedium),
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
            NameText(
                name,
                style = MaterialTheme.typography.bodyMediumEmphasized,
                maxLines = Int.MAX_VALUE,
                modifier = Modifier.widthIn(max = MenuWidth).padding(horizontal = Spacing.l, vertical = Spacing.s),
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs))
            Text(
                stringResource(if (forFolder) R.string.folder_priority_title else R.string.file_priority_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s),
            )
            priorityChoices.forEach { item ->
                DropdownMenuItem(
                    text = { Text(stringResource(item.label)) },
                    leadingIcon = { Icon(painterResource(item.icon), contentDescription = null) },
                    trailingIcon = if (item.priority == current) {
                        { Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else {
                        null
                    },
                    onClick = {
                        open = false
                        if (item.priority != current) onPriority(item.priority)
                    },
                )
            }
            if (onAddWebLink != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs))
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.web_seed_add_for_file)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_add_link), contentDescription = null) },
                    onClick = {
                        open = false
                        onAddWebLink()
                    },
                )
            }
        }
    }
}

/**
 * Web servers that have some of the torrent's files: each with its file and what it is doing
 * (its speed, or why it can't be used), a remove button, and "Add web link".
 */
@Composable
internal fun WebSeedsCard(download: Download, onAdd: () -> Unit, onRemove: (WebSeed) -> Unit, onRetry: (WebSeed) -> Unit = {}) {
    val torrent = download.torrent ?: return
    if (!torrent.hasMetadata) return
    val finished = download.status == DownloadStatus.COMPLETED || download.status == DownloadStatus.SEEDING
    // Nothing to add once the files are all in, and nothing to show if none was added.
    if (finished && torrent.webSeeds.isEmpty()) return
    TailraceCard {
        CardHeader(icon = R.drawable.ic_link, title = stringResource(R.string.web_seeds_title)) {
            if (torrent.webSeeds.isNotEmpty()) StatusPill(numberText(torrent.webSeeds.size))
        }
        Text(stringResource(R.string.web_seeds_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (torrent.webSeeds.isNotEmpty()) {
            // A link for each of hundreds of files: only so many are drawn until all are asked for.
            var all by rememberSaveable(download.id) { mutableStateOf(false) }
            val shown = if (all) torrent.webSeeds else torrent.webSeeds.take(WEB_SEEDS_SHOWN)
            val names = remember(torrent.files) { torrent.files.associateBy { it.index } }
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap)) {
                shown.forEachIndexed { i, seed ->
                    WebSeedItem(seed, names[seed.fileIndex], groupPosition(i, shown.size), onRemove = { onRemove(seed) }, onRetry = { onRetry(seed) })
                }
            }
            if (shown.size < torrent.webSeeds.size) {
                TextButton(onClick = { all = true }) { Text(stringResource(R.string.web_seeds_show_all, numberText(torrent.webSeeds.size))) }
            }
        }
        if (!finished) {
            FilledTonalButton(onClick = onAdd, modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.TonalButton)) {
                Icon(painterResource(R.drawable.ic_add_link), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(stringResource(R.string.web_seed_add), style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.padding(start = Spacing.s))
            }
        }
    }
}

private const val WEB_SEEDS_SHOWN = 20

@Composable
private fun WebSeedItem(seed: WebSeed, file: TorrentFile?, position: GroupPosition, onRemove: () -> Unit, onRetry: () -> Unit) {
    val failed = seed.state is WebSeedState.Failed
    Surface(shape = position.shape(), color = MaterialTheme.extendedColors.cardInset, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = Spacing.m, top = Spacing.m, bottom = Spacing.m, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Box(
                modifier = Modifier
                    .size(FileTile)
                    .background(if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(if (failed) R.drawable.ic_link_off else if (seed.allFiles) R.drawable.ic_folder else R.drawable.ic_public),
                    contentDescription = null,
                    tint = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(Dimens.IconMedium),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
                Text(seed.host, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                (if (seed.allFiles) stringResource(R.string.web_seed_all_files) else file?.name)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
                Text(
                    webSeedStatus(seed),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                )
            }
            // A link that failed can be tried again (the server may be back, or fixed).
            if (failed) {
                IconButton(onClick = onRetry) {
                    Icon(painterResource(R.drawable.ic_refresh), contentDescription = stringResource(R.string.web_seed_retry, seed.host), tint = MaterialTheme.colorScheme.primary)
                }
            }
            IconButton(onClick = onRemove) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.web_seed_remove, seed.host), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun webSeedStatus(seed: WebSeed): String = when (val state = seed.state) {
    WebSeedState.Idle -> if (seed.downloadedBytes > 0) stringResource(R.string.web_seed_received, bytesText(seed.downloadedBytes)) else stringResource(R.string.web_seed_idle)
    WebSeedState.Checking -> stringResource(R.string.web_seed_checking)
    WebSeedState.Done -> if (seed.downloadedBytes > 0) stringResource(R.string.web_seed_done, bytesText(seed.downloadedBytes)) else stringResource(R.string.web_seed_done_plain)
    WebSeedState.Active -> if (seed.bytesPerSecond > 0) {
        stringResource(R.string.web_seed_active, speedText(seed.bytesPerSecond), bytesText(seed.downloadedBytes))
    } else {
        stringResource(R.string.web_seed_waiting_pieces)
    }
    is WebSeedState.Failed -> webSeedProblemText(state.reason)
    is WebSeedState.Waiting -> stringResource(if (state.busy) R.string.web_seed_waiting_busy else R.string.web_seed_waiting_error)
}

@Composable
internal fun webSeedProblemText(problem: WebSeedProblem): String = stringResource(
    when (problem) {
        WebSeedProblem.SIZE_MISMATCH -> R.string.web_seed_problem_size
        WebSeedProblem.NO_RANGES -> R.string.web_seed_problem_ranges
        WebSeedProblem.UNREACHABLE -> R.string.web_seed_problem_unreachable
        WebSeedProblem.BAD_DATA -> R.string.web_seed_problem_bad_data
        WebSeedProblem.PROXY -> R.string.web_seed_problem_proxy
    },
)

private val FileTile = 40.dp

/** What starts a row of the file list: the kind of file, a box to tick or a folder's sign, all in one column. */
private val RowSlot = 32.dp
private val FileRowHeight = 56.dp

/** The circle behind High. */
private val PrioritySign = 36.dp

/** As wide as Material lets a menu be. */
private val MenuWidth = 280.dp

/** The lines a file's name may take; the priority menu has the whole of a longer one. */
private const val NAME_LINES = 4

/** Folders deeper than this start where the one above does: the names keep their room. */
private const val INDENTED_DEPTH = 4

/** As [ShapeTokens.Card]. */
private val CardCorner = 28.dp
private const val COLLAPSED = 8
private const val COLLAPSED_SUBFOLDER = 50

/** States where a torrent's files are being saved or checked: their priorities wait. */
private val fixedStates = setOf(DownloadStatus.PUBLISHING, DownloadStatus.VERIFYING, DownloadStatus.PROCESSING, DownloadStatus.QUARANTINED)

/** The key the torrent's own folder is kept open by: no folder inside it has this path. */
private const val ROOT_KEY = "/"
private const val SKIPPED_ALPHA = 0.45f
