package com.tailrace.app.ui.downloads

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.DeleteDownloadDialog
import com.tailrace.app.ui.components.DeleteSelectedDialog
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.ListCacheWindow
import com.tailrace.app.ui.components.LocalBottomChromePadding
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.components.SelectionAction
import com.tailrace.app.ui.components.SelectionBar
import com.tailrace.app.ui.components.ShowMainNavAtTop
import com.tailrace.app.ui.components.rememberBatchDeleteHandler
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import java.time.Instant
import java.time.ZoneId

@Composable
fun DownloadsRoute(
    onOpenDetails: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onNewDownload: () -> Unit,
    /** The copied link's button was tapped: what is on the clipboard. */
    onCopiedLink: (String) -> Unit,
    snackbarHostState: SnackbarHostState,
    selectedId: Long? = null,
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recentSpeeds by viewModel.recentSpeeds.collectAsStateWithLifecycle()
    // The app is open once the list shows, not when its first (empty) frame does: what the start-up benchmark measures.
    ReportDrawnWhen { state is DownloadsUiState.Ready }
    val resources = LocalResources.current
    val files = rememberFileActions(snackbarHostState)
    val scope = rememberCoroutineScope()
    var confirmDeleteSelected by rememberSaveable { mutableStateOf(false) }
    // Reports the result, or first asks the system's consent for files the app no longer owns.
    val onBatchDelete = rememberBatchDeleteHandler(snackbarHostState, files) { remaining ->
        viewModel.onEvent(DownloadsEvent.ConsentGiven(remaining))
    }

    // Selecting ends when the screen is left, but not when it's only recreated (rotation).
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.onEvent(DownloadsEvent.ExitSelection) }
    }
    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is DownloadsEffect.BatchDelete -> onBatchDelete(effect.effect)
            }
        }
    }
    DownloadsScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onOpenDetails = onOpenDetails,
        onOpenSettings = onOpenSettings,
        onNewDownload = onNewDownload,
        onOpenFile = {
            // A torrent with a folder of files: its details have them all, to choose from.
            if (it.torrent?.rootFolder != null) onOpenDetails(it.id) else files.open(it.fileLocation, it.fileName, it.mimeType, it.url)
        },
        selectedId = selectedId,
        copiedLink = rememberCopiedLink(onCopiedLink),
        recentSpeeds = recentSpeeds,
        onDeleteSelected = { confirmDeleteSelected = true },
        onShareSelected = {
            val chosen = (state as? DownloadsUiState.Ready)?.selectedDownloads.orEmpty().filter { it.canShareFile }
            viewModel.onEvent(DownloadsEvent.ExitSelection)
            // One file goes out as one: some apps take a single file only when it is sent as such.
            chosen.singleOrNull()?.let { files.share(it.fileLocation, it.fileName, it.mimeType) }
                ?: files.shareMany(chosen.mapNotNull { d -> d.fileLocation?.let { Triple(it, d.fileName, d.mimeType) } })
        },
    )

    val ready = state as? DownloadsUiState.Ready
    val selection = ready?.selection
    val deleteRequest by viewModel.deleteRequest.collectAsStateWithLifecycle()
    deleteRequest?.let { id ->
        val target = ready?.sections?.flatMap { it.items }?.firstOrNull { it.id == id }
        if (target == null) {
            // The row is gone (finished its removal elsewhere, or a list not loaded yet): nothing to ask.
            LaunchedEffect(id, ready != null) { if (ready != null) viewModel.onEvent(DownloadsEvent.CancelDeleteRequest) }
        } else {
            DeleteDownloadDialog(
                fileName = target.fileName,
                savedFile = target.fileLocation != null,
                quarantined = target.status == DownloadStatus.QUARANTINED,
                onConfirm = { deleteFile -> viewModel.onEvent(DownloadsEvent.DeleteOne(id, deleteFile)) },
                onDismiss = { viewModel.onEvent(DownloadsEvent.CancelDeleteRequest) },
            )
        }
    }
    LaunchedEffect(ready != null, selection) {
        if (ready != null && confirmDeleteSelected && selection.isNullOrEmpty()) {
            confirmDeleteSelected = false
        }
    }
    if (confirmDeleteSelected && ready != null && !selection.isNullOrEmpty()) {
        val chosen = ready.sections.flatMap { it.items }.filter { it.id in selection }
        val saved = chosen.count { it.fileLocation != null }
        DeleteSelectedDialog(
            savedFiles = saved,
            unfinished = chosen.size - saved,
            onConfirm = { deleteFiles ->
                confirmDeleteSelected = false
                viewModel.onEvent(DownloadsEvent.DeleteSelected(deleteFiles))
            },
            onDismiss = { confirmDeleteSelected = false },
        )
    }
}

@Composable
fun DownloadsScreen(
    state: DownloadsUiState,
    onEvent: (DownloadsEvent) -> Unit,
    onOpenDetails: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onNewDownload: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenFile: (Download) -> Unit = {},
    selectedId: Long? = null,
    /** Set while another app's copied link is there to download. */
    copiedLink: CopiedLink? = null,
    /** The speeds of all downloads together over the last minute, for the speed card. */
    recentSpeeds: List<Long> = emptyList(),
    onDeleteSelected: () -> Unit = {},
    onShareSelected: () -> Unit = {},
) {
    val ready = state as? DownloadsUiState.Ready
    val selecting = ready?.selecting == true
    var showQueue by rememberSaveable { mutableStateOf(false) }
    val queue = ready?.queue.orEmpty()
    LaunchedEffect(queue.size) {
        if (showQueue && queue.size < 2) showQueue = false
    }
    // Nothing left to put in order (they started, or were removed): the sheet goes.
    if (showQueue && queue.size >= 2) {
        QueueSheet(queue, onReorder = { onEvent(DownloadsEvent.Reorder(it)) }, onDismiss = { showQueue = false })
    }
    var searching by rememberSaveable { mutableStateOf(false) }
    // Back leaves selecting first, then closes search before leaving the screen.
    BackHandler(enabled = selecting || searching) {
        if (selecting) {
            onEvent(DownloadsEvent.ExitSelection)
        } else {
            searching = false
            onEvent(DownloadsEvent.SetQuery(""))
        }
    }
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val chromePadding = LocalBottomChromePadding.current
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
                bottom = insets.calculateBottomPadding() + chromePadding,
            ),
        ) {
            item(key = "header", contentType = "header") {
                DownloadsHeader(
                    searching = searching,
                    query = (state as? DownloadsUiState.Ready)?.query.orEmpty(),
                    onSearchingChange = { open ->
                        searching = open
                        if (!open) onEvent(DownloadsEvent.SetQuery(""))
                    },
                    onQueryChange = { onEvent(DownloadsEvent.SetQuery(it)) },
                    onOpenSettings = onOpenSettings,
                    onOpenQueue = { showQueue = true }.takeIf { (ready?.queue?.size ?: 0) >= 2 },
                    selecting = selecting,
                )
            }
            when (state) {
                DownloadsUiState.Loading -> item(key = "loading") {
                    val label = stringResource(R.string.loading_downloads)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.xxl * 2)
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) { AppLoadingIndicator() }
                }
                is DownloadsUiState.Ready -> readyContent(
                    state = state,
                    onEvent = onEvent,
                    onOpenDetails = onOpenDetails,
                    onNewDownload = onNewDownload,
                    onOpenFile = onOpenFile,
                    selectedId = selectedId,
                    onCloseSearch = { searching = false },
                    copiedLink = copiedLink.takeUnless { selecting || searching },
                    recentSpeeds = recentSpeeds,
                )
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
                    onClose = { onEvent(DownloadsEvent.ExitSelection) },
                    onToggleAll = { onEvent(DownloadsEvent.ToggleSelectAll) },
                    onDelete = onDeleteSelected,
                    actions = selectionActions(shown.selectedDownloads, onEvent, onShareSelected),
                )
            }
        }
    }
}

/** What the checked downloads can do; each only while at least one of them can. */
private fun selectionActions(
    chosen: List<Download>,
    onEvent: (DownloadsEvent) -> Unit,
    onShare: () -> Unit,
): List<SelectionAction> = buildList {
    if (chosen.any { it.status.canPause }) add(SelectionAction(R.string.pause, R.drawable.ic_pause) { onEvent(DownloadsEvent.PauseSelected) })
    if (chosen.any { it.canResumeSelected }) add(SelectionAction(R.string.resume, R.drawable.ic_play_arrow) { onEvent(DownloadsEvent.ResumeSelected) })
    // Only when that is all there is to resume: it uploads, which nobody expects of "Resume" on downloads.
    if (chosen.isNotEmpty() && chosen.all { it.isTorrent && it.status == DownloadStatus.COMPLETED }) {
        add(SelectionAction(R.string.torrent_share_again, R.drawable.ic_play_arrow) {
            chosen.forEach { onEvent(DownloadsEvent.StartSharing(it.id)) }
            onEvent(DownloadsEvent.ExitSelection)
        })
    }
    if (chosen.any { it.canShareFile }) add(SelectionAction(R.string.action_share, R.drawable.ic_share, onShare))
}

private fun androidx.compose.foundation.lazy.LazyListScope.readyContent(
    state: DownloadsUiState.Ready,
    onEvent: (DownloadsEvent) -> Unit,
    onOpenDetails: (Long) -> Unit,
    onNewDownload: () -> Unit,
    onOpenFile: (Download) -> Unit,
    selectedId: Long?,
    onCloseSearch: () -> Unit,
    copiedLink: CopiedLink?,
    recentSpeeds: List<Long>,
) {
    item(key = "hero", contentType = "hero") {
        // Keep the last summary while the card animates out.
        var lastHero by remember { mutableStateOf(state.hero) }
        if (state.hero != null) lastHero = state.hero
        // Everything paused: it stays and says so, instead of the list jumping up under the finger.
        val paused = if (state.hero == null) state.sections.sumOf { s -> s.items.count { it.status == DownloadStatus.PAUSED && !it.staysWithFinished } } else 0
        AnimatedVisibility(
            visible = state.hero != null || (lastHero != null && paused > 0),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            lastHero?.let { hero -> HeroCard(hero, recentSpeeds, paused = paused, onPauseAll = { onEvent(DownloadsEvent.PauseAll) }.takeIf { hero.canPauseAll && !state.selecting && state.hero != null }) }
        }
    }
    item(key = "copied", contentType = "copied") { CopiedLinkCard(copiedLink) }
    if (state.vpnWaiting > 0) {
        item(key = "vpn", contentType = "vpn") { VpnBanner(state.vpnWaiting, Modifier.animateItem()) }
    }
    if (state.hasNoDownloads) {
        item(key = "empty") {
            EmptyState(
                icon = R.drawable.ic_download,
                title = stringResource(R.string.empty_title),
                body = stringResource(R.string.empty_body),
            ) {
                Button(onClick = onNewDownload, modifier = Modifier.height(Dimens.MainButton)) {
                    Icon(painterResource(R.drawable.ic_add), contentDescription = null)
                    Text(
                        stringResource(R.string.action_new_download),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.padding(start = Spacing.s),
                    )
                }
            }
        }
        return
    }
    item(key = "filters", contentType = "filters") {
        FilterRow(state, onSelect = { onEvent(DownloadsEvent.SetFilter(it)) }, onSortChange = { onEvent(DownloadsEvent.SetSort(it)) })
    }
    if (state.sections.isEmpty()) {
        item(key = "filtered-empty") {
            EmptyState(
                icon = R.drawable.ic_tune,
                title = stringResource(R.string.empty_filtered_title),
                body = if (state.query.isNotBlank()) {
                    stringResource(R.string.empty_search_body, state.query.trim())
                } else {
                    stringResource(R.string.empty_filtered_body)
                },
            ) {
                TextButton(onClick = {
                    onEvent(DownloadsEvent.SetFilter(DownloadFilter.ALL))
                    onEvent(DownloadsEvent.SetQuery(""))
                    onCloseSearch()
                }) { Text(stringResource(R.string.action_show_all)) }
            }
        }
        return
    }
    val queueIds = if (state.queue.size >= 2 && !state.selecting) state.queue.map { it.id } else emptyList()
    state.sections.forEach { section ->
        item(key = "section-${section.kind}", contentType = "section") {
            if (section.kind == SectionKind.IN_PROGRESS) {
                InProgressHeader(
                    onPauseAll = { onEvent(DownloadsEvent.PauseAll) }.takeIf { state.canPauseAll && !state.selecting },
                    onResumeAll = { onEvent(DownloadsEvent.ResumeAll) }.takeIf { state.canResumeAll && !state.selecting },
                    modifier = Modifier.animateItem(),
                )
            } else {
                SectionHeader(text = stringResource(section.kind.titleRes()), modifier = Modifier.animateItem())
            }
        }
        itemsIndexed(section.items, key = { _, item -> item.id }, contentType = { _, _ -> "download" }) { index, item ->
            DownloadItem(
                download = item,
                today = state.today,
                position = groupPosition(index, section.items.size),
                onEvent = onEvent,
                onOpen = { onOpenDetails(item.id) },
                onOpenFile = { onOpenFile(item) },
                selected = item.id == selectedId && !state.selecting,
                checked = state.selection?.let { item.id in it },
                queueIds = if (item.status == DownloadStatus.QUEUED) queueIds else emptyList(),
                modifier = Modifier
                    .padding(horizontal = Dimens.ScreenGutter)
                    .padding(bottom = Dimens.GroupGap)
                    .animateItem(),
            )
        }
    }
}

/** "In progress", with Pause all and Resume all at its end; they go under the title where it is too narrow for them. */
@Composable
private fun InProgressHeader(onPauseAll: (() -> Unit)?, onResumeAll: (() -> Unit)?, modifier: Modifier = Modifier) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(end = Spacing.l),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.Bottom,
    ) {
        SectionHeader(text = stringResource(SectionKind.IN_PROGRESS.titleRes()))
        if (onPauseAll != null || onResumeAll != null) {
            Row(modifier = Modifier.padding(start = Spacing.m)) {
                if (onPauseAll != null) TextButton(onClick = onPauseAll) { Text(stringResource(R.string.pause_all)) }
                if (onResumeAll != null) TextButton(onClick = onResumeAll) { Text(stringResource(R.string.resume_all)) }
            }
        }
    }
}

private fun SectionKind.titleRes(): Int = when (this) {
    SectionKind.IN_PROGRESS -> R.string.section_in_progress
    SectionKind.TODAY -> R.string.section_today
    SectionKind.YESTERDAY -> R.string.section_yesterday
    SectionKind.EARLIER -> R.string.section_earlier
    SectionKind.COMPLETED -> R.string.section_completed
}

// region Previews

private fun previewState(filter: DownloadFilter = DownloadFilter.ALL): DownloadsUiState =
    buildDownloadsUiState(SampleData.downloads(), filter, "", Instant.now(), ZoneId.systemDefault())

/** Selecting: two finished downloads checked. */
@ScreenPreviews
@Composable
private fun DownloadsSelectingPreview() {
    val downloads = SampleData.downloads()
    val finished = downloads.filter { it.status == DownloadStatus.COMPLETED }.take(2).map { it.id }.toSet()
    PreviewTheme {
        DownloadsScreen(
            state = buildDownloadsUiState(downloads, DownloadFilter.DONE, "", Instant.now(), ZoneId.systemDefault(), selected = finished),
            onEvent = {},
            onOpenDetails = {},
            onOpenSettings = {},
            onNewDownload = {},
        )
    }
}

@ScreenPreviews
@Composable
private fun DownloadsScreenPreview() {
    PreviewTheme {
        DownloadsScreen(state = previewState(), onEvent = {}, onOpenDetails = {}, onOpenSettings = {}, onNewDownload = {})
    }
}

@Preview(name = "Empty", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun DownloadsEmptyPreview() {
    PreviewTheme {
        DownloadsScreen(
            state = buildDownloadsUiState(emptyList(), DownloadFilter.ALL, "", Instant.now(), ZoneId.systemDefault()),
            onEvent = {},
            onOpenDetails = {},
            onOpenSettings = {},
            onNewDownload = {},
        )
    }
}

@Preview(name = "Filtered, no matches", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun DownloadsFilteredEmptyPreview() {
    PreviewTheme {
        val done = SampleData.downloads().filter { it.status == DownloadStatus.COMPLETED }
        DownloadsScreen(
            state = buildDownloadsUiState(done, DownloadFilter.FAILED, "", Instant.now(), ZoneId.systemDefault()),
            onEvent = {},
            onOpenDetails = {},
            onOpenSettings = {},
            onNewDownload = {},
        )
    }
}

@Preview(name = "Loading", widthDp = 390, heightDp = 400, showBackground = true)
@Composable
private fun DownloadsLoadingPreview() {
    PreviewTheme {
        DownloadsScreen(state = DownloadsUiState.Loading, onEvent = {}, onOpenDetails = {}, onOpenSettings = {}, onNewDownload = {})
    }
}

// endregion
