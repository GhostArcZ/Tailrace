package com.tailrace.app.ui.files

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import com.tailrace.app.ui.components.ListCacheWindow
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.rememberBatchDeleteHandler
import com.tailrace.app.ui.components.SelectionBar
import com.tailrace.app.ui.components.DeleteDownloadDialog
import com.tailrace.app.ui.components.DeleteSelectedDialog
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import com.tailrace.app.ui.components.ShowMainNavAtTop
import androidx.compose.foundation.lazy.rememberLazyListState
import com.tailrace.app.ui.components.LocalBottomChromePadding
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.CategoryUsage
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.domain.model.StoredFile
import com.tailrace.app.ui.components.FileTile
import com.tailrace.app.ui.components.thumbnailOf
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.components.SortMenuButton
import com.tailrace.app.domain.model.SortOrder
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.iconRes
import com.tailrace.app.ui.components.pluralLabelRes
import com.tailrace.app.ui.components.rememberConsentLauncher
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.components.whenText
import com.tailrace.app.ui.theme.ColorPair
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition
import kotlinx.coroutines.launch

/** What a file row can do. */
data class FileRowActions(
    val onDetails: (Long) -> Unit = {},
    val onOpen: (StoredFile) -> Unit = {},
    val onShare: (StoredFile) -> Unit = {},
    val onComputeHash: (StoredFile) -> Unit = {},
    val onDelete: (StoredFile) -> Unit = {},
    /** Long press: start selecting with this file. */
    val onSelect: (Long) -> Unit = {},
    /** While selecting: check or uncheck this file. */
    val onToggleSelected: (Long) -> Unit = {},
)

@Composable
fun FilesRoute(
    onOpenDetails: (Long) -> Unit,
    snackbarHostState: SnackbarHostState,
    viewModel: FilesViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hashDialog by viewModel.hashDialog.collectAsStateWithLifecycle()
    val files = rememberFileActions(snackbarHostState)
    val resources = LocalResources.current
    var confirmDelete by remember { mutableStateOf<StoredFile?>(null) }
    var confirmDeleteSelected by rememberSaveable { mutableStateOf(false) }
    val onBatchDelete = rememberBatchDeleteHandler(snackbarHostState, files, viewModel::consentGiven)

    // Selecting ends when the tab is left, but not when the screen is only recreated (rotation).
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.exitSelection() }
    }
    // Consent is only ever asked for deleting the file itself (pending target lives in ViewModel across rotation).
    val askConsent = rememberConsentLauncher { viewModel.onConsentApproved() }
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is FilesEffect.Deleted -> if (effect.fileLeftOnDevice) {
                    files.reportLeftOnDevice(resources.getString(R.string.file_left_single, effect.name))
                } else {
                    val message = if (effect.fileKept) R.string.removed_download else R.string.file_deleted
                    snackbarHostState.showSnackbar(resources.getString(message, effect.name))
                }
                is FilesEffect.RequestConsent -> askConsent(effect.request)
                is FilesEffect.BatchDelete -> onBatchDelete(effect.effect)
            }
        }
    }
    FilesScreen(
        state = state,
        onQueryChange = viewModel::setQuery,
        actions = FileRowActions(
            onDetails = onOpenDetails,
            onOpen = { files.open(it.uri, it.name, it.mimeType) },
            onShare = { files.share(it.uri, it.name, it.mimeType) },
            onComputeHash = viewModel::openHashDialog,
            onDelete = { confirmDelete = it },
            onSelect = viewModel::startSelection,
            onToggleSelected = viewModel::toggleSelected,
        ),
        onToggleCategory = viewModel::toggleCategory,
        onSortChange = viewModel::setSort,
        onExitSelection = viewModel::exitSelection,
        onToggleSelectAll = viewModel::toggleSelectAll,
        onDeleteSelected = { confirmDeleteSelected = true },
        onShareSelected = {
            (state as? FilesUiState.Ready)?.let { ready ->
                val checked = ready.selection.orEmpty()
                files.shareMany(ready.recent.filter { it.downloadId in checked }.mapNotNull { f -> f.uri?.let { Triple(it, f.name, f.mimeType) } })
            }
        },
    )
    val ready = state as? FilesUiState.Ready
    val selectedCount = ready?.selection.orEmpty().size
    LaunchedEffect(ready != null, selectedCount) {
        if (ready != null && confirmDeleteSelected && selectedCount == 0) {
            confirmDeleteSelected = false
        }
    }
    if (confirmDeleteSelected && ready != null && selectedCount > 0) {
        // Everything in Files is a finished, saved file.
        DeleteSelectedDialog(
            savedFiles = selectedCount,
            unfinished = 0,
            onConfirm = { deleteFiles ->
                confirmDeleteSelected = false
                viewModel.deleteSelected(deleteFiles)
            },
            onDismiss = { confirmDeleteSelected = false },
        )
    }
    hashDialog?.let { dialog ->
        ComputeHashDialog(
            state = dialog,
            onAlgorithmChange = viewModel::setHashAlgorithm,
            onCompute = viewModel::computeHash,
            onDismiss = viewModel::dismissHashDialog,
        )
    }
    confirmDelete?.let { file ->
        DeleteDownloadDialog(
            fileName = file.name,
            savedFile = true,
            onConfirm = { deleteFile ->
                confirmDelete = null
                viewModel.delete(file, deleteFile = deleteFile)
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
fun FilesScreen(
    state: FilesUiState,
    onQueryChange: (String) -> Unit,
    actions: FileRowActions,
    modifier: Modifier = Modifier,
    onToggleCategory: (FileCategory) -> Unit = {},
    onSortChange: (SortOrder) -> Unit = {},
    onExitSelection: () -> Unit = {},
    onToggleSelectAll: () -> Unit = {},
    onDeleteSelected: () -> Unit = {},
    onShareSelected: () -> Unit = {},
) {
    val ready = state as? FilesUiState.Ready
    val selecting = ready?.selecting == true
    // Back leaves selecting before it leaves the tab.
    BackHandler(enabled = selecting) { onExitSelection() }
    val textFieldState = rememberTextFieldState()
    val searchBarState = rememberSearchBarState()
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect(onQueryChange)
    }
    val bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + LocalBottomChromePadding.current
    val listState = rememberLazyListState()
    ShowMainNavAtTop(listState)
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = listState,
            cacheWindow = ListCacheWindow,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = Dimens.MaxContentWidth),
            contentPadding = PaddingValues(
                top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
                bottom = bottom,
            ),
        ) {
            item(key = "title") {
                Text(
                    stringResource(R.string.files_title),
                    style = MaterialTheme.typography.headlineLargeEmphasized,
                    modifier = Modifier
                        .padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.xxl, bottom = Spacing.m)
                        // Under the selection bar while selecting: don't let it peek out below.
                        .graphicsLayer { alpha = if (selecting) 0f else 1f }
                        .then(if (selecting) Modifier.clearAndSetSemantics { } else Modifier.semantics { heading() }),
                )
            }
            item(key = "search") {
                Box {
                    FilesSearch(
                        textFieldState = textFieldState,
                        searchBarState = searchBarState,
                        results = (state as? FilesUiState.Ready)?.searchResults.orEmpty(),
                        actions = actions,
                        modifier = Modifier
                            .graphicsLayer { alpha = if (selecting) DISABLED_ALPHA else 1f }
                            .then(if (selecting) Modifier.clearAndSetSemantics { } else Modifier),
                    )
                    if (selecting) {
                        // Search is off while selecting: a cover takes the taps.
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clearAndSetSemantics { }
                                .pointerInput(Unit) { detectTapGestures { } },
                        )
                    }
                }
            }
            when (state) {
                FilesUiState.Loading -> item(key = "loading") {
                    val loading = stringResource(R.string.loading)
                    Box(
                        Modifier.fillMaxWidth().padding(Spacing.xxl * 2).semantics { contentDescription = loading },
                        contentAlignment = Alignment.Center,
                    ) { AppLoadingIndicator() }
                }
                is FilesUiState.Ready -> {
                    item(key = "storage") {
                        StorageCard(state.storage, Modifier.padding(start = Dimens.ScreenGutter, end = Dimens.ScreenGutter, top = Spacing.l))
                    }
                    if (state.hasNoFiles) {
                        item(key = "empty") {
                            EmptyState(
                                icon = R.drawable.ic_folder_open,
                                title = stringResource(R.string.files_empty_title),
                                body = stringResource(R.string.files_empty_body),
                            )
                        }
                    } else {
                        item(key = "categories-title") { SectionHeader(stringResource(R.string.categories)) }
                        item(key = "categories") { CategoryGrid(state.categories, state.selectedCategory, onToggleCategory, enabled = !selecting) }
                        item(key = "recent-title") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) { SectionHeader(stringResource(R.string.recent)) }
                                SortMenuButton(
                                    selected = state.sort,
                                    onSelect = onSortChange,
                                    enabled = !selecting,
                                    modifier = Modifier.padding(end = Spacing.s),
                                )
                            }
                        }
                        if (state.recent.isEmpty()) {
                            item(key = "recent-empty") {
                                Text(
                                    if (state.query.isNotBlank()) {
                                        stringResource(R.string.files_no_results, state.query.trim())
                                    } else {
                                        stringResource(R.string.files_none_in_category)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = Spacing.xxl),
                                )
                            }
                        }
                        itemsIndexed(state.recent, key = { _, file -> file.downloadId }) { index, file ->
                            RecentFileRow(
                                file = file,
                                position = groupPosition(index, state.recent.size),
                                actions = actions,
                                checked = state.selection?.let { file.downloadId in it },
                                modifier = Modifier
                                    .padding(horizontal = Dimens.ScreenGutter)
                                    .padding(bottom = Dimens.GroupGap)
                                    .animateItem(),
                            )
                        }
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = selecting,
            enter = fadeIn() + slideInVertically(),
            exit = fadeOut() + slideOutVertically(),
            modifier = Modifier.widthIn(max = Dimens.MaxContentWidth),
        ) {
            // Keeps showing the last state while animating out.
            var last by remember { mutableStateOf(ready) }
            if (ready?.selecting == true) last = ready
            last?.let { shown ->
                SelectionBar(
                    count = shown.selection.orEmpty().size,
                    allSelected = shown.allSelected,
                    onClose = onExitSelection,
                    onToggleAll = onToggleSelectAll,
                    onDelete = onDeleteSelected,
                    onShare = onShareSelected,
                )
            }
        }
    }
}

/** M3's disabled-content opacity. */
private const val DISABLED_ALPHA = 0.38f

@Composable
private fun FilesSearch(
    textFieldState: TextFieldState,
    searchBarState: SearchBarState,
    results: List<StoredFile>,
    actions: FileRowActions,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // Clear query when search collapses (including via system Back).
    LaunchedEffect(searchBarState.currentValue) {
        if (searchBarState.currentValue == androidx.compose.material3.SearchBarValue.Collapsed && textFieldState.text.isNotEmpty()) {
            textFieldState.clearText()
        }
    }
    val inputField = @Composable {
        SearchBarDefaults.InputField(
            textFieldState = textFieldState,
            searchBarState = searchBarState,
            onSearch = {},
            placeholder = { Text(stringResource(R.string.files_search_hint)) },
            leadingIcon = {
                if (searchBarState.currentValue == androidx.compose.material3.SearchBarValue.Expanded) {
                    IconButton(onClick = {
                        scope.launch {
                            searchBarState.animateToCollapsed()
                            textFieldState.clearText()
                        }
                    }) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back)) }
                } else {
                    Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                }
            },
            trailingIcon = {
                if (textFieldState.text.isNotEmpty()) {
                    IconButton(onClick = { textFieldState.clearText() }) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.downloads_close_search))
                    }
                }
            },
        )
    }
    SearchBar(
        state = searchBarState,
        inputField = inputField,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.ScreenGutter),
        colors = SearchBarDefaults.colors(containerColor = MaterialTheme.extendedColors.field),
    )
    ExpandedFullScreenSearchBar(state = searchBarState, inputField = inputField) {
        val query = textFieldState.text.toString().trim()
        if (query.isNotEmpty() && results.isEmpty()) {
            Text(
                stringResource(R.string.files_no_results, query),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(Dimens.ScreenGutter + Spacing.l),
            )
        }
        // Only the rows on screen are made: one letter can match a thousand files.
        val shown = if (query.isEmpty()) emptyList() else results
        val rowActions = actions.copy(
            onDetails = { id ->
                scope.launch { searchBarState.animateToCollapsed() }
                actions.onDetails(id)
            },
            onSelect = { id ->
                scope.launch { searchBarState.animateToCollapsed() }
                actions.onSelect(id)
            },
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Dimens.ScreenGutter,
                top = Dimens.ScreenGutter,
                end = Dimens.ScreenGutter,
                bottom = Dimens.ScreenGutter + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap),
        ) {
            itemsIndexed(shown) { index, file ->
                RecentFileRow(file = file, position = groupPosition(index, shown.size), actions = rowActions)
            }
        }
    }
}

@Composable
private fun StorageCard(chart: StorageChart, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.extendedColors.chart
    TailraceCard(modifier = modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(bytesText(chart.usedBytes), style = MaterialTheme.typography.headlineMediumEmphasized, modifier = Modifier.alignByBaseline())
            Text(
                stringResource(R.string.storage_of_total_used, bytesText(chart.totalBytes)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.alignByBaseline(),
            )
        }
        StorageBar(chart)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
        ) {
            chart.segments.forEachIndexed { index, segment ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2)) {
                    Box(
                        Modifier
                            .size(Dimens.LegendDot)
                            .background(colors[index % colors.size], ShapeTokens.Full),
                    )
                    Text(
                        // The null bucket is the rest of the device, not a download category.
                        stringResource(segment.category?.pluralLabelRes() ?: R.string.storage_everything_else),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Segments sized by bytes over total capacity; free space is the neutral track. */
@Composable
private fun StorageBar(chart: StorageChart) {
    val colors = MaterialTheme.extendedColors.chart
    val total = chart.totalBytes.coerceAtLeast(1).toFloat()
    val pieces = chart.segments.mapIndexed { i, s -> colors[i % colors.size] to s.bytes } +
        (MaterialTheme.colorScheme.surfaceContainerHigh to chart.freeBytes)
    val visible = pieces.filter { it.second > 0 }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Dimens.StorageBar)
            .clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(Dimens.StorageGap),
    ) {
        visible.forEachIndexed { index, (color, bytes) ->
            val outer = Dimens.StorageBar / 2
            val inner = Dimens.StorageGap
            val shape = RoundedCornerShape(
                topStart = if (index == 0) outer else inner,
                bottomStart = if (index == 0) outer else inner,
                topEnd = if (index == visible.lastIndex) outer else inner,
                bottomEnd = if (index == visible.lastIndex) outer else inner,
            )
            Spacer(
                Modifier
                    .weight(bytes / total)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun CategoryGrid(
    categories: List<CategoryUsage>,
    selected: FileCategory?,
    onToggle: (FileCategory) -> Unit,
    enabled: Boolean = true,
) {
    val names = categories.map { stringResource(it.category.pluralLabelRes()) }
    val nameStyle = MaterialTheme.typography.titleSmallEmphasized
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(
        modifier = Modifier
            .padding(horizontal = Dimens.ScreenGutter)
            .graphicsLayer { alpha = if (enabled) 1f else DISABLED_ALPHA },
    ) {
        // Two beside each other where a name is too long for a third of the width (large text).
        val room = with(LocalDensity.current) { ((maxWidth - Spacing.s * (GRID_COLUMNS - 1)) / GRID_COLUMNS - Spacing.m * 2).toPx() }
        val columns = remember(names, nameStyle, room, measurer) {
            if (names.all { measurer.measure(it, nameStyle, softWrap = false).size.width <= room }) GRID_COLUMNS else GRID_COLUMNS - 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            categories.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    row.forEach { usage ->
                        CategoryCard(usage, usage.category == selected, { onToggle(usage.category) }, enabled = enabled, modifier = Modifier.weight(1f))
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun CategoryCard(
    usage: CategoryUsage,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val extended = MaterialTheme.extendedColors
    // In the grid, Apps uses primaryContainer so it doesn't match Audio.
    val colors = if (usage.category == FileCategory.APP) {
        ColorPair(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
    } else {
        extended.category(usage.category)
    }
    val name = stringResource(usage.category.pluralLabelRes())
    val count = pluralStringResource(R.plurals.file_count, usage.fileCount, usage.fileCount)
    // Tapping filters the recent list; the selected tile gets an outline.
    Surface(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = "$name, $count" },
        shape = ShapeTokens.CategoryCard,
        color = colors.container,
        contentColor = colors.onContainer,
        border = if (selected) BorderStroke(Dimens.FocusBorder, colors.onContainer) else null,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.m + Spacing.xs / 2),
            verticalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            Icon(painterResource(usage.category.iconRes()), contentDescription = null)
            Column {
                Text(name, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(count, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

@Composable
private fun RecentFileRow(
    file: StoredFile,
    position: GroupPosition,
    actions: FileRowActions,
    modifier: Modifier = Modifier,
    /** Null when not selecting. */
    checked: Boolean? = null,
) {
    val selectLabel = stringResource(R.string.action_select)
    GroupedItem(
        position = position,
        // While selecting, a tap checks or unchecks the file instead of opening its details.
        onClick = {
            if (checked != null) actions.onToggleSelected(file.downloadId) else actions.onDetails(file.downloadId)
        },
        onLongClick = if (checked == null) ({ actions.onSelect(file.downloadId) }) else null,
        onLongClickLabel = selectLabel,
        checked = checked,
        // Long press isn't available to every input method: offer it as an action too.
        modifier = modifier.semantics {
            if (checked == null) {
                customActions = listOf(
                    CustomAccessibilityAction(selectLabel) {
                        actions.onSelect(file.downloadId)
                        true
                    },
                )
            }
        },
    ) {
        Row(
            modifier = Modifier.padding(start = Spacing.m + Spacing.xs / 2, end = Spacing.s, top = Spacing.m, bottom = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m + Spacing.xs / 2),
        ) {
            FileTile(file.category, thumbnailOf(file.downloadId, file.uri, file.category, file.sizeBytes, file.completedAt), size = Dimens.CategoryTileSmall)
            Column(modifier = Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${bytesText(file.sizeBytes)} · ${whenText(file.completedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (checked != null) {
                // Shows the state only; the whole row is the checkbox.
                Box(modifier = Modifier.size(Dimens.MinTouchTarget), contentAlignment = Alignment.Center) {
                    Checkbox(checked = checked, onCheckedChange = null)
                }
                return@Row
            }
            IconButton(onClick = { actions.onOpen(file) }) {
                Icon(
                    painterResource(R.drawable.ic_open_in_new),
                    contentDescription = stringResource(R.string.action_open_item, file.name),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(
                        painterResource(R.drawable.ic_more_vert),
                        contentDescription = stringResource(R.string.action_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    MenuItem(R.string.action_share, R.drawable.ic_share) {
                        menu = false
                        actions.onShare(file)
                    }
                    MenuItem(R.string.compute_hash, R.drawable.ic_verified_user) {
                        menu = false
                        actions.onComputeHash(file)
                    }
                    MenuItem(R.string.action_delete, R.drawable.ic_delete) {
                        menu = false
                        actions.onDelete(file)
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(label: Int, icon: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
        onClick = onClick,
    )
}

private const val GRID_COLUMNS = 3

// region Previews

@ScreenPreviews
@Composable
private fun FilesPreview() {
    PreviewTheme {
        FilesScreen(
            state = buildFilesUiState(SampleData.storage, SampleData.storedFiles(), ""),
            onQueryChange = {},
            actions = FileRowActions(),
        )
    }
}

@Preview(name = "No files", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun FilesEmptyPreview() {
    PreviewTheme {
        FilesScreen(
            state = buildFilesUiState(StorageSummary(41_000_000_000, 128_000_000_000, emptyList()), emptyList(), ""),
            onQueryChange = {},
            actions = FileRowActions(),
        )
    }
}

// endregion
