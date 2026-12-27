package com.tailrace.app.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.WebSeed
import com.tailrace.app.domain.model.WebSeedProblem
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.CategoryTile
import com.tailrace.app.ui.components.FittingButtonRow
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.InfoBanner
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition

/** What the check of a typed web link found. */
sealed interface WebLinkCheck {
    data object None : WebLinkCheck

    data object Checking : WebLinkCheck

    /** Not asked: torrents may only connect over a VPN, and there is none. */
    data object NeedsVpn : WebLinkCheck

    /**
     * The same size as the file, and the server sends parts of it. For all files: [mirror] is the
     * link to give libtorrent (the folder holding the torrent's own), or [folder] the torrent's
     * folder under another name, each file's link made from it; [checked] the file looked at.
     */
    data class Ok(val sizeBytes: Long, val mirror: String? = null, val folder: String? = null, val checked: String? = null) : WebLinkCheck

    /** It can't serve the file: why, and (for a size) both sizes. */
    data class Problem(val problem: WebSeedProblem, val serverBytes: Long? = null) : WebLinkCheck
}

/** The Add web link sheet: the link as typed, the file it is for, and what checking it found. */
data class WebLinkUiState(
    val link: String = "",
    val fileIndex: Int,
    val check: WebLinkCheck = WebLinkCheck.None,
    val adding: Boolean = false,
) {
    val canAdd: Boolean get() = !adding && check is WebLinkCheck.Ok
}

@Composable
internal fun AddWebLinkSheet(
    state: WebLinkUiState,
    files: List<TorrentFile>,
    onLinkChange: (String) -> Unit,
    onFile: (Int) -> Unit,
    onPaste: () -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    AdaptiveSheet(onDismissRequest = onDismiss) {
        AddWebLinkContent(state, files, onLinkChange, onFile, onPaste, onAdd, onDismiss)
    }
}

@Composable
internal fun AddWebLinkContent(
    state: WebLinkUiState,
    files: List<TorrentFile>,
    onLinkChange: (String) -> Unit,
    onFile: (Int) -> Unit,
    onPaste: () -> Unit,
    onAdd: () -> Unit,
    onCancel: () -> Unit,
    fileMenuOpen: Boolean = false,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.m + Spacing.xs / 2),
    ) {
        Text(
            stringResource(R.string.web_seed_add_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            modifier = Modifier
                .padding(horizontal = Spacing.xs)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.web_seed_add_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.xs),
        )
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        LabeledField(
            value = state.link,
            onValueChange = onLinkChange,
            label = stringResource(R.string.link_label),
            placeholder = stringResource(R.string.link_placeholder),
            leadingIcon = R.drawable.ic_link,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done,
            onKeyboardAction = {
                keyboard?.hide()
                if (state.canAdd) onAdd()
            },
            trailing = {
                IconButton(onClick = onPaste) { Icon(painterResource(R.drawable.ic_content_paste), stringResource(R.string.paste_link)) }
            },
        )
        FilePicker(files, state.fileIndex, onFile, fileMenuOpen)
        when (val check = state.check) {
            WebLinkCheck.None -> Unit
            WebLinkCheck.Checking -> Row(
                modifier = Modifier.padding(horizontal = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                AppLoadingIndicator(Modifier.size(Dimens.IconLarge))
                Text(stringResource(R.string.checking_link), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            WebLinkCheck.NeedsVpn -> InfoBanner(
                icon = R.drawable.ic_vpn_lock,
                text = stringResource(R.string.web_seed_needs_vpn),
                colors = MaterialTheme.extendedColors.warn,
            )
            is WebLinkCheck.Ok -> InfoBanner(
                icon = R.drawable.ic_check,
                text = if (check.checked != null) {
                    stringResource(R.string.web_seed_check_ok_all, check.checked, bytesText(check.sizeBytes))
                } else {
                    stringResource(R.string.web_seed_check_ok, bytesText(check.sizeBytes))
                },
                colors = MaterialTheme.extendedColors.pass,
            )
            is WebLinkCheck.Problem -> InfoBanner(
                icon = R.drawable.ic_error,
                text = webSeedProblemText(check.problem),
                detail = check.serverBytes?.let { server ->
                    val file = if (state.fileIndex == WebSeed.ALL_FILES) files.maxByOrNull { it.sizeBytes } else files.firstOrNull { it.index == state.fileIndex }
                    file?.let { stringResource(R.string.web_seed_sizes, bytesText(server), bytesText(it.sizeBytes)) }
                },
                colors = MaterialTheme.extendedColors.fail,
            )
        }
        FittingButtonRow(weights = listOf(1f, 2f), spacing = Spacing.s + Spacing.xs / 2, modifier = Modifier.padding(top = Spacing.xs)) {
            FilledTonalButton(onClick = onCancel, modifier = Modifier.heightIn(min = Dimens.MainButton)) {
                Text(stringResource(R.string.action_cancel), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1)
            }
            Button(onClick = onAdd, enabled = state.canAdd, modifier = Modifier.heightIn(min = Dimens.MainButton)) {
                Icon(painterResource(R.drawable.ic_add_link), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(stringResource(R.string.web_seed_add_button), style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.padding(start = Spacing.s), maxLines = 1)
            }
        }
    }
}

/** The tile for "All files": a folder, as the files' tiles are made. */
@Composable
private fun AllFilesTile() {
    Box(
        modifier = Modifier
            .size(Dimens.IconLarge + Spacing.m)
            .background(MaterialTheme.colorScheme.primaryContainer, ShapeTokens.Inset),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_folder), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(Dimens.IconMedium))
    }
}

/** Which of the torrent's files the link is: a row that opens the list of them. */
@Composable
private fun FilePicker(files: List<TorrentFile>, selected: Int, onFile: (Int) -> Unit, startOpen: Boolean) {
    var open by remember { mutableStateOf(startOpen) }
    val file = files.firstOrNull { it.index == selected }
    val all = selected == WebSeed.ALL_FILES
    // A torrent of several files can have a link to its whole folder too.
    val canAll = files.size > 1
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2)) {
        Text(stringResource(R.string.web_seed_file), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = Spacing.l))
        Box {
            GroupedItem(position = GroupPosition.Single, onClick = { open = true }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(Spacing.m),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    if (all) AllFilesTile() else CategoryTile(FileCategory.of(null, file?.name.orEmpty()), size = Dimens.IconLarge + Spacing.m, iconSize = Dimens.IconMedium, shape = ShapeTokens.Inset)
                    Column(Modifier.weight(1f)) {
                        Text(if (all) stringResource(R.string.web_seed_all_files) else file?.name.orEmpty(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Text(
                            if (all) {
                                stringResource(R.string.web_seed_all_files_detail, androidx.compose.ui.res.pluralStringResource(R.plurals.torrent_file_count, files.size, files.size), bytesText(files.sumOf { it.sizeBytes }))
                            } else {
                                listOfNotNull(file?.folder?.takeIf { it.isNotEmpty() }, file?.let { bytesText(it.sizeBytes) }).joinToString(" · ")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // A menu makes every one of its rows at once: a torrent of thousands of files gets a list instead.
            if (files.size > MENU_FILES) {
                if (open) FileChooser(files, selected, canAll, onFile = { open = false; onFile(it) }, onDismiss = { open = false })
                return@Box
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
                if (canAll) {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(stringResource(R.string.web_seed_all_files), maxLines = 1)
                                Text(stringResource(R.string.web_seed_all_files_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_folder), contentDescription = null) },
                        trailingIcon = if (all) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else {
                            null
                        },
                        onClick = {
                            open = false
                            onFile(WebSeed.ALL_FILES)
                        },
                    )
                    androidx.compose.material3.HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs))
                }
                files.forEach { f ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(f.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                Text(bytesText(f.sizeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        trailingIcon = if (f.index == selected) {
                            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else {
                            null
                        },
                        onClick = {
                            open = false
                            onFile(f.index)
                        },
                    )
                }
            }
        }
    }
}

/** More files than this are picked from a list that can be searched. */
private const val MENU_FILES = 20

@Composable
private fun FileChooser(files: List<TorrentFile>, selected: Int, canAll: Boolean, onFile: (Int) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(files, query) { filesNamed(files, query) }
    // Opens at the file picked now.
    val list = rememberLazyListState(files.indexOfFirst { it.index == selected }.coerceAtLeast(0))
    AdaptiveSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = Spacing.xl, end = Spacing.xl), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Text(
                stringResource(R.string.web_seed_file),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier.padding(horizontal = Spacing.xs).semantics { heading() },
            )
            LabeledField(
                value = query,
                onValueChange = { query = it },
                label = stringResource(R.string.torrent_files_search),
                leadingIcon = R.drawable.ic_search,
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Search,
            )
            if (shown.isEmpty()) {
                Text(
                    stringResource(R.string.torrent_files_search_none, query.trim()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.l),
                )
            }
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap),
            ) {
                val all = if (canAll && query.isBlank()) 1 else 0
                if (all == 1) {
                    item(key = WebSeed.ALL_FILES) {
                        ChooserRow(
                            GroupPosition.First, stringResource(R.string.web_seed_all_files), stringResource(R.string.web_seed_all_files_hint),
                            selected == WebSeed.ALL_FILES, onClick = { onFile(WebSeed.ALL_FILES) },
                        )
                    }
                }
                itemsIndexed(shown, key = { _, f -> f.index }) { i, f ->
                    ChooserRow(
                        groupPosition(i + all, shown.size + all), f.name,
                        listOfNotNull(f.folder.takeIf { it.isNotEmpty() }, bytesText(f.sizeBytes)).joinToString(" · "),
                        f.index == selected, onClick = { onFile(f.index) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ChooserRow(position: GroupPosition, title: String, detail: String, picked: Boolean, onClick: () -> Unit) {
    GroupedItem(position = position, onClick = onClick, selected = picked) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            if (picked) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** The files with every word of [query] somewhere in their path. */
internal fun filesNamed(files: List<TorrentFile>, query: String): List<TorrentFile> {
    val words = query.trim().split(' ').filter { it.isNotEmpty() }
    return if (words.isEmpty()) files else files.filter { f -> words.all { f.path.contains(it, ignoreCase = true) } }
}
