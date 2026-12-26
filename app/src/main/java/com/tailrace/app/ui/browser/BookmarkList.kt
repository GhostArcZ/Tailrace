package com.tailrace.app.ui.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.data.repository.folderName
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition

// The bookmarks of the Browser's start screen, with their folders.

/** A line of the bookmark list. */
internal sealed interface BookmarkRow {
    val key: String

    data class Folder(val name: String, val count: Int, val open: Boolean) : BookmarkRow {
        override val key get() = "folder:$name"
    }

    data class Mark(val entry: HistoryEntry, val inFolder: Boolean) : BookmarkRow {
        override val key get() = "bookmark:" + entry.url
    }
}

/** The names of the folders [bookmarks] are in, in alphabetical order. */
internal fun foldersOf(bookmarks: List<HistoryEntry>): List<String> =
    bookmarks.mapNotNull { it.folder }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER.then(naturalOrder()))

/**
 * The list as it is shown: the folders first, each with its bookmarks under it when it is one of
 * [open], then those in none. While something is searched for ([searching]) [bookmarks] are what
 * matched, all of them listed, without folders.
 */
internal fun bookmarkRows(bookmarks: List<HistoryEntry>, open: Collection<String>, searching: Boolean): List<BookmarkRow> {
    if (searching) return bookmarks.map { BookmarkRow.Mark(it, inFolder = false) }
    val inFolders = bookmarks.groupBy { it.folder }
    return buildList {
        for (name in foldersOf(bookmarks)) {
            val marks = inFolders.getValue(name)
            add(BookmarkRow.Folder(name, marks.size, name in open))
            if (name in open) marks.mapTo(this) { BookmarkRow.Mark(it, inFolder = true) }
        }
        inFolders[null]?.mapTo(this) { BookmarkRow.Mark(it, inFolder = false) }
    }
}

internal fun LazyListScope.bookmarkItems(
    rows: List<BookmarkRow>,
    actions: BrowserActions,
    onToggleFolder: (String) -> Unit,
    onMove: (HistoryEntry) -> Unit,
    onRenameFolder: (String) -> Unit,
) {
    itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
        val position = groupPosition(index, rows.size)
        val modifier = Modifier.padding(horizontal = Dimens.ScreenGutter).padding(bottom = Dimens.GroupGap)
        when (row) {
            is BookmarkRow.Folder -> FolderRow(
                row,
                position,
                onToggle = { onToggleFolder(row.name) },
                onRename = { onRenameFolder(row.name) },
                onRemove = { actions.onRemoveFolder(row.name) },
                modifier = modifier,
            )
            is BookmarkRow.Mark -> HistoryRow(
                entry = row.entry,
                position = position,
                onOpen = { actions.onOpenHistory(row.entry.url) },
                modifier = if (row.inFolder) modifier.padding(start = Spacing.l) else modifier,
            ) {
                RowMenu(stringResource(R.string.browser_bookmark_more, row.entry.title)) { close ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_folder_move)) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_folder), contentDescription = null) },
                        onClick = {
                            close()
                            onMove(row.entry)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_bookmark_remove_this)) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
                        onClick = {
                            close()
                            actions.onRemoveBookmark(row.entry.url)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderRow(
    folder: BookmarkRow.Folder,
    position: GroupPosition,
    onToggle: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = stringResource(if (folder.open) R.string.browser_folder_open else R.string.browser_folder_closed)
    GroupedItem(position = position, modifier = modifier.fillMaxWidth().semantics { stateDescription = state }, onClick = onToggle) {
        Row(
            modifier = Modifier.padding(start = Spacing.l, top = Spacing.s, bottom = Spacing.s, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Icon(
                painterResource(if (folder.open) R.drawable.ic_folder_open else R.drawable.ic_folder),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(folder.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    pluralStringResource(R.plurals.browser_folder_count, folder.count, folder.count),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                painterResource(if (folder.open) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            RowMenu(stringResource(R.string.browser_bookmark_more, folder.name)) { close ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_rename)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
                    onClick = {
                        close()
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.browser_folder_remove)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_close), contentDescription = null) },
                    onClick = {
                        close()
                        onRemove()
                    },
                )
            }
        }
    }
}

/** The ⋮ button of a row, and what it opens. */
@Composable
private fun RowMenu(label: String, items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), contentDescription = label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { items { open = false } }
    }
}

/** Which folder the bookmark goes in: none, one of [folders], or a new one named here. */
@Composable
internal fun MoveBookmarkDialog(current: String?, folders: List<String>, onMove: (String?) -> Unit, onDismiss: () -> Unit) {
    var chosen by rememberSaveable { mutableStateOf(current) }
    val typed = rememberTextFieldState()
    val name = folderName(typed.text.toString())
    val move = { onMove(name ?: chosen) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_folder_move)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Column(Modifier.selectableGroup()) {
                    // A name typed below is the choice then.
                    FolderChoice(stringResource(R.string.browser_folder_none), chosen == null && name == null) {
                        chosen = null
                        typed.edit { replace(0, length, "") }
                    }
                    folders.forEach { folder ->
                        FolderChoice(folder, chosen == folder && name == null) {
                            chosen = folder
                            typed.edit { replace(0, length, "") }
                        }
                    }
                }
                LabeledField(
                    state = typed,
                    label = stringResource(R.string.browser_folder_new),
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done,
                    onKeyboardAction = { move() },
                )
            }
        },
        confirmButton = { TextButton(onClick = move) { Text(stringResource(R.string.browser_folder_move_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun FolderChoice(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.MinTouchTarget)
            .clip(ShapeTokens.Tile)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = Spacing.s))
    }
}

/** A folder's new name; the name of another folder joins the two, which it says. */
@Composable
internal fun RenameFolderDialog(folder: String, folders: List<String>, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    val typed = rememberTextFieldState(folder)
    val name = folderName(typed.text.toString())
    val rename = { if (name != null) onRename(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_folder_rename)) },
        text = {
            LabeledField(
                state = typed,
                label = stringResource(R.string.browser_folder_name),
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done,
                supportingText = if (name != folder && name in folders) stringResource(R.string.browser_folder_joins) else null,
                onKeyboardAction = { rename() },
            )
        },
        confirmButton = { TextButton(enabled = name != null, onClick = rename) { Text(stringResource(R.string.action_rename)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
