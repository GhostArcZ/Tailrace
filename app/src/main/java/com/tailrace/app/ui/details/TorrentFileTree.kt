package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.state.ToggleableState
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.groupPosition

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
    return remember(files, rows, tree, folders) { TorrentFileList(files, rows, tree, folders) }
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

/** The key the torrent's own folder is kept open by: no folder inside it has this path. */
private const val ROOT_KEY = "/"
private const val COLLAPSED = 8
private const val COLLAPSED_SUBFOLDER = 50
