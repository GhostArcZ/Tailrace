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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
 * to show what is in it. Each row: the kind of file, its name, size and how far it is, and a
 * priority button (High, Normal, Low, Don't download; a web link for it), also once finished (a
 * file left out can still be fetched). A tap on a row opens its file.
 *
 * Used by Details and the Add torrent sheet (nothing fetched yet, no file to open or web link to
 * add; [actions] there are All and None). The list draws the card itself: [torrentFilesCard].
 */
internal fun LazyListScope.torrentFiles(
    list: TorrentFileList,
    editable: Boolean,
    onPriority: (TorrentFile, FilePriority) -> Unit,
    onFolderPriority: (List<TorrentFile>, FilePriority) -> Unit,
    onOpenFile: ((TorrentFile) -> Unit)?,
    onAddWebLink: ((TorrentFile) -> Unit)?,
    webLinked: Set<Int> = emptySet(),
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
                .padding(start = Spacing.xl + Spacing.m * row.depth, end = Spacing.xl, top = if (row.joined) Dimens.GroupGap else Spacing.m),
        ) {
            when (row) {
                is FileRow.Folder -> FolderHeader(
                    folder = row.node.name,
                    fileCount = row.node.allFiles.size,
                    totalBytes = row.node.totalBytes,
                    sharedPriority = row.node.sharedPriority,
                    expanded = row.expanded,
                    onToggle = { list.toggle(row.node.path) },
                    editable = editable,
                    onPriority = { onFolderPriority(row.node.allFiles, it) },
                )
                is FileRow.File -> {
                    val file = list.file(row)
                    TorrentFileItem(
                        file = file,
                        position = row.position,
                        editable = editable,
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
        Spacer(Modifier.animateItem(null, MaterialTheme.motionScheme.defaultSpatialSpec(), null).height(Spacing.xl))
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
) {
    fun named(name: String, path: String) = FolderNode(name, path, files, folders, allFiles, totalBytes, sharedPriority)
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
        )
    }
    return build(top)
}

@Composable
private fun FolderHeader(
    folder: String,
    fileCount: Int,
    totalBytes: Long,
    sharedPriority: FilePriority?,
    expanded: Boolean,
    onToggle: () -> Unit,
    editable: Boolean,
    onPriority: (FilePriority) -> Unit,
) {
    val rotation by androidx.compose.animation.core.animateFloatAsState(if (expanded) 90f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "folder")
    val state = stringResource(if (expanded) R.string.folder_open else R.string.folder_closed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClickLabel = stringResource(if (expanded) R.string.folder_close_action else R.string.folder_open_action), onClick = onToggle)
            .semantics { stateDescription = state }
            .padding(start = Spacing.xs, top = Spacing.xs, bottom = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(Dimens.IconMedium)
                .graphicsLayer { rotationZ = rotation },
        )
        Icon(painterResource(if (expanded) R.drawable.ic_folder_open else R.drawable.ic_folder), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(Dimens.IconSmall))
        Column(Modifier.weight(1f)) {
            Text(folder, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(
                pluralStringResource(R.plurals.torrent_file_count, fileCount, fileCount) + " · " + bytesText(totalBytes),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        // One priority for all of them: theirs when they share it, "Mixed" when not.
        if (editable) {
            PriorityButton(sharedPriority, folder, onPriority, onAddWebLink = null, forFolder = true)
        }
    }
}

@Composable
private fun TorrentFileItem(
    file: TorrentFile,
    position: GroupPosition,
    editable: Boolean,
    hasWebLink: Boolean,
    onPriority: (FilePriority) -> Unit,
    onAddWebLink: (() -> Unit)?,
    /** A tap on the row: opens the file when it can be, else says why not; null, the row isn't tapped. */
    onClick: (() -> Unit)? = null,
) {
    val skipped = !file.wanted
    val row: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(start = Spacing.m, top = Spacing.m, bottom = Spacing.m, end = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            CategoryTile(
                FileCategory.of(null, file.name),
                size = FileTile,
                iconSize = Dimens.IconMedium,
                shape = ShapeTokens.Inset,
                modifier = Modifier.alpha(if (skipped) SKIPPED_ALPHA else 1f),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    file.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (skipped) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(fileStatus(file), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    if (hasWebLink) {
                        Icon(painterResource(R.drawable.ic_link), contentDescription = stringResource(R.string.web_seed_has_link), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                    }
                }
                if (file.wanted && !file.isDone && file.downloadedBytes > 0) {
                    DownloadProgressBar(progress = file.progress, thickness = Dimens.ThinProgress / 2)
                }
            }
            // No Open button: a tap on the row opens the file.
            if (editable) PriorityButton(file.priority, file.name, onPriority, onAddWebLink, forFolder = false)
        }
    }
    val shape = position.shape()
    val color = MaterialTheme.extendedColors.cardInset
    if (onClick != null) {
        Surface(onClick = onClick, shape = shape, color = color, modifier = Modifier.fillMaxWidth(), content = row)
    } else {
        Surface(shape = shape, color = color, modifier = Modifier.fillMaxWidth(), content = row)
    }
}

/** "1.2 GB · 58%", "1.2 GB · Done", "640 MB · Not downloaded". */
@Composable
private fun fileStatus(file: TorrentFile): String {
    val size = bytesText(file.sizeBytes)
    return when {
        !file.wanted -> stringResource(R.string.torrent_file_skipped, size)
        file.isDone -> stringResource(R.string.torrent_file_done, size)
        file.downloadedBytes > 0 -> "$size · ${stringResource(R.string.percent, Formatters.percent(file.progress))}"
        else -> size
    }
}

/** [label] in the menu, [short] on the button (a row's name keeps the room). */
private data class PriorityChoice(val priority: FilePriority, @StringRes val label: Int, @StringRes val short: Int, @DrawableRes val icon: Int)

private val priorityChoices = listOf(
    PriorityChoice(FilePriority.HIGH, R.string.file_priority_high, R.string.file_priority_high, R.drawable.ic_priority_high),
    PriorityChoice(FilePriority.NORMAL, R.string.file_priority_normal_name, R.string.file_priority_normal_name, R.drawable.ic_priority_normal),
    PriorityChoice(FilePriority.LOW, R.string.file_priority_low, R.string.file_priority_low, R.drawable.ic_priority_low),
    PriorityChoice(FilePriority.SKIP, R.string.file_priority_skip_name, R.string.file_priority_skip_short, R.drawable.ic_block),
)

/**
 * A small tonal button with a priority (a file's, or a folder's: [current] null when its files
 * differ, "Mixed"); its menu changes it, and for a file adds a web link for it.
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
        FilledTonalButton(
            onClick = { open = true },
            modifier = Modifier
                .heightIn(min = 36.dp)
                .semantics { contentDescription = description },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Spacing.m),
            colors = if (current == FilePriority.HIGH) {
                androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            } else {
                androidx.compose.material3.ButtonDefaults.filledTonalButtonColors()
            },
        ) {
            Icon(painterResource(choice?.icon ?: R.drawable.ic_tune), contentDescription = null, modifier = Modifier.size(18.dp))
            Text(choice?.let { stringResource(it.short) } ?: label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = Spacing.xs), maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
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
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap)) {
                torrent.webSeeds.forEachIndexed { i, seed ->
                    val file = torrent.files.firstOrNull { it.index == seed.fileIndex }
                    WebSeedItem(seed, file, groupPosition(i, torrent.webSeeds.size), onRemove = { onRemove(seed) }, onRetry = { onRetry(seed) })
                }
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

/** As [ShapeTokens.Card]. */
private val CardCorner = 28.dp
private const val COLLAPSED = 8
private const val COLLAPSED_SUBFOLDER = 50

/** States where a torrent's files are being saved or checked: their priorities wait. */
private val fixedStates = setOf(DownloadStatus.PUBLISHING, DownloadStatus.VERIFYING, DownloadStatus.PROCESSING, DownloadStatus.QUARANTINED)

/** The key the torrent's own folder is kept open by: no folder inside it has this path. */
private const val ROOT_KEY = "/"
private const val SKIPPED_ALPHA = 0.45f
