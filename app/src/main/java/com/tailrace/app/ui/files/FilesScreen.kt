package com.tailrace.app.ui.files

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.SortOrder
import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.CollectEffects
import com.tailrace.app.ui.components.DeleteDownloadDialog
import com.tailrace.app.ui.components.DeleteSelectedDialog
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.ListCacheWindow
import com.tailrace.app.ui.components.LocalBottomChromePadding
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.components.SelectionBar
import com.tailrace.app.ui.components.ShowMainNavAtTop
import com.tailrace.app.ui.components.SortMenuButton
import com.tailrace.app.ui.components.lastShown
import com.tailrace.app.ui.components.pluralLabelRes
import com.tailrace.app.ui.components.rememberBatchDeleteHandler
import com.tailrace.app.ui.components.rememberConsentLauncher
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.components.showNow
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import kotlinx.coroutines.launch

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
    // By its id: the question is still there after a rotation, and gone with the file.
    var confirmDelete by rememberSaveable { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    var confirmDeleteSelected by rememberSaveable { mutableStateOf(false) }
    val onBatchDelete = rememberBatchDeleteHandler(snackbarHostState, files, viewModel::consentGiven)

    // Selecting ends when the tab is left, but not when the screen is only recreated (rotation).
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.exitSelection() }
    }
    // Consent is only ever asked for deleting the file itself (pending target lives in ViewModel across rotation).
    val askConsent = rememberConsentLauncher { viewModel.onConsentApproved() }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is FilesEffect.Deleted -> if (effect.fileLeftOnDevice) {
                files.reportLeftOnDevice(resources.getString(R.string.file_left_single, effect.name))
            } else {
                val message = if (effect.fileKept) R.string.removed_download else R.string.file_deleted
                // Not waited for: what comes next (Android's question about another file) can't wait until it is gone.
                scope.launch { snackbarHostState.showNow(resources.getString(message, effect.name)) }
            }
            is FilesEffect.RequestConsent -> askConsent(effect.request)
            is FilesEffect.BatchDelete -> onBatchDelete(effect.effect)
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
            onDelete = { confirmDelete = it.downloadId },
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
                val chosen = ready.recent.filter { it.downloadId in ready.selection.orEmpty() }
                viewModel.exitSelection()
                // One file goes out as one: some apps take a single file only when it is sent as such.
                chosen.singleOrNull()?.let { files.share(it.uri, it.name, it.mimeType) }
                    ?: files.shareMany(chosen.mapNotNull { f -> f.uri?.let { Triple(it, f.name, f.mimeType) } })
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
    val toDelete = confirmDelete?.let { id -> ready?.searchResults?.firstOrNull { it.downloadId == id } }
    // The file is gone meanwhile: there is nothing left to ask, now or if it comes back.
    LaunchedEffect(ready != null, toDelete == null) { if (ready != null && toDelete == null) confirmDelete = null }
    toDelete?.let { file ->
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
                                // The list says what it is of: with a category picked, that, and how to have them all back.
                                Box(Modifier.weight(1f)) { SectionHeader(stringResource(state.selectedCategory?.pluralLabelRes() ?: R.string.recent)) }
                                state.selectedCategory?.let { category ->
                                    TextButton(onClick = { onToggleCategory(category) }, enabled = !selecting) { Text(stringResource(R.string.files_show_all)) }
                                }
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
                        itemsIndexed(state.recent, key = { _, file -> file.downloadId }, contentType = { _, _ -> "file" }) { index, file ->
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
            lastShown(ready?.takeIf { it.selecting })?.let { shown ->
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
internal const val DISABLED_ALPHA = 0.38f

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
