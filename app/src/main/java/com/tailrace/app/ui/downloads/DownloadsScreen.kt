package com.tailrace.app.ui.downloads

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import com.tailrace.app.ui.components.CookieShape
import androidx.compose.ui.platform.LocalContext
import android.provider.Settings
import android.content.Intent
import com.tailrace.app.ui.components.ListCacheWindow
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.rememberBatchDeleteHandler
import com.tailrace.app.ui.components.SelectionAction
import com.tailrace.app.ui.components.SelectionBar
import com.tailrace.app.ui.components.DeleteDownloadDialog
import com.tailrace.app.ui.components.DeleteSelectedDialog
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.layout.size
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import kotlinx.coroutines.launch
import com.tailrace.app.ui.components.ShowMainNavAtTop
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.rememberLazyListState
import com.tailrace.app.ui.components.rememberHaptics
import com.tailrace.app.ui.components.LocalBottomChromePadding
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tailrace.app.R
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.SortOrder
import com.tailrace.app.ui.components.SortMenuButton
import com.tailrace.app.ui.components.FileTile
import com.tailrace.app.ui.components.RetryButton
import com.tailrace.app.ui.components.RowText
import com.tailrace.app.ui.components.SpeedGraph
import com.tailrace.app.ui.components.rowText
import com.tailrace.app.ui.components.thumbnail
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.layout.Layout
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.TailraceFilterChip
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.PauseResumeButton
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.components.LocalSpeedFormat
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.durationText
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.ui.theme.shape
import com.tailrace.app.util.Formatters
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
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

private fun DownloadFilter.labelRes(): Int = when (this) {
    DownloadFilter.ALL -> R.string.filter_all
    DownloadFilter.ACTIVE -> R.string.filter_active
    DownloadFilter.DONE -> R.string.filter_done
    DownloadFilter.FAILED -> R.string.filter_failed
}

@Composable
private fun DownloadsHeader(
    searching: Boolean,
    query: String,
    onSearchingChange: (Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onOpenSettings: () -> Unit,
    /** Opens the Queue sheet; null while fewer than two downloads wait (no order to choose). */
    onOpenQueue: (() -> Unit)? = null,
    /** Covered by the selection bar: its buttons must not peek out below it, or be reachable. */
    selecting: Boolean = false,
) {
    val hidden = Modifier
        .graphicsLayer { alpha = if (selecting) 0f else 1f }
        .then(if (selecting) Modifier.clearAndSetSemantics { } else Modifier)
    AnimatedContent(
        targetState = searching,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "header",
    ) { isSearching ->
        if (isSearching) {
            val focus = remember { FocusRequester() }
            val focusManager = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            // Only as it opens: the list lets go of its header when scrolled away, and coming back to it
            // would bring the keyboard up again.
            var asked by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                if (!asked) focus.requestFocus()
                asked = true
            }
            LabeledField(
                value = query,
                onValueChange = onQueryChange,
                label = stringResource(R.string.downloads_search),
                placeholder = stringResource(R.string.downloads_search_hint),
                leadingIcon = R.drawable.ic_search,
                enabled = !selecting,
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                onKeyboardAction = {
                    keyboard?.hide()
                    focusManager.clearFocus()
                },
                trailing = {
                    IconButton(onClick = { onSearchingChange(false) }, enabled = !selecting) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.downloads_close_search))
                    }
                },
                modifier = Modifier
                    .then(hidden)
                    .padding(horizontal = Dimens.ScreenGutter, vertical = Spacing.s)
                    .focusRequester(focus),
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.xxl, end = Spacing.l, top = Spacing.xxl, bottom = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                // One line always: with every button showing (the Queue one too) the title gets
                // smaller rather than breaking into "Download / s".
                val titleStyle = MaterialTheme.typography.headlineLargeEmphasized
                BasicText(
                    text = stringResource(R.string.downloads_title),
                    style = titleStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                    maxLines = 1,
                    softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = TitleMinSize, maxFontSize = titleStyle.fontSize, stepSize = 1.sp),
                    modifier = Modifier
                        .weight(1f)
                        // Its lower edge would show under the selection bar (Arabic letters reach further down).
                        .graphicsLayer { alpha = if (selecting) 0f else 1f }
                        .semantics { heading() },
                )
                IconButton(onClick = { onSearchingChange(true) }, enabled = !selecting, modifier = hidden) {
                    Icon(
                        painterResource(R.drawable.ic_search),
                        contentDescription = stringResource(R.string.downloads_search),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onOpenQueue == null) {
                    // The only thing the menu would have: one tap instead of two.
                    IconButton(onClick = onOpenSettings, enabled = !selecting, modifier = hidden) {
                        Icon(painterResource(R.drawable.ic_tune), stringResource(R.string.settings_open), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else DownloadsMenu(onOpenSettings, onOpenQueue, enabled = !selecting, modifier = hidden)
            }
        }
    }
}

/** What is needed less often, while there is an order to choose for what waits: that, and the settings. */
@Composable
private fun DownloadsMenu(onOpenSettings: () -> Unit, onOpenQueue: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val choose = { action: () -> Unit ->
        open = false
        action()
    }
    Box(modifier) {
        IconButton(onClick = { open = true }, enabled = enabled) {
            Icon(
                painterResource(R.drawable.ic_more_vert),
                contentDescription = stringResource(R.string.action_more),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.queue_open)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_reorder), contentDescription = null) },
                onClick = { choose(onOpenQueue) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.settings_open)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_tune), contentDescription = null) },
                onClick = { choose(onOpenSettings) },
            )
        }
    }
}

/** What all downloads do together: the speed, how many and how long still, Pause all, and the last minute along the bottom. */
@Composable
private fun HeroCard(hero: HeroSummary, recentSpeeds: List<Long>, paused: Int, onPauseAll: (() -> Unit)?) {
    val extended = MaterialTheme.extendedColors
    val (speed, unit) = if (paused > 0) {
        stringResource(R.string.status_paused) to ""
    } else if (hero.moving) {
        Formatters.speedParts(hero.bytesPerSecond, currentLocale(), LocalSpeedFormat.current)
    } else {
        stringResource(R.string.hero_finishing) to ""
    }
    val active = pluralStringResource(R.plurals.hero_active, hero.activeCount, hero.activeCount)
    val detail = if (paused > 0) pluralStringResource(R.plurals.widget_paused, paused, paused) else hero.etaSeconds?.let { "$active · ${stringResource(R.string.about_time_left, durationText(it))}" } ?: active
    val label = stringResource(R.string.hero_label)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Dimens.ScreenGutter, end = Dimens.ScreenGutter, top = Spacing.s),
        shape = ShapeTokens.Card,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Box {
            if (hero.moving && paused == 0) {
                SpeedGraph(
                    recentSpeeds,
                    line = extended.heroIndicator.copy(alpha = HERO_LINE),
                    fill = extended.heroTrack,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(Dimens.HeroGraph),
                )
            }
            // The button goes under the words where they don't fit side by side (large text).
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.xl, end = Spacing.l, top = Spacing.m, bottom = if (hero.moving) Dimens.HeroGraph else Spacing.l),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier
                        .padding(end = Spacing.s)
                        .semantics(mergeDescendants = true) { contentDescription = listOf(label, "$speed $unit".trim(), detail).joinToString(". ") },
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        Text(speed, style = MaterialTheme.typography.displaySmallEmphasized, softWrap = false, modifier = Modifier.alignByBaseline())
                        if (unit.isNotEmpty()) Text(unit, style = MaterialTheme.typography.titleMedium, modifier = Modifier.alignByBaseline())
                    }
                    Text(detail, style = MaterialTheme.typography.bodyMedium)
                }
                if (onPauseAll != null) {
                    Button(onClick = onPauseAll, modifier = Modifier.heightIn(min = Dimens.TonalButton), contentPadding = PaddingValues(horizontal = Spacing.xl)) {
                        Icon(painterResource(R.drawable.ic_pause), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                        Text(stringResource(R.string.pause_all), style = MaterialTheme.typography.labelLargeEmphasized, modifier = Modifier.padding(start = Spacing.s))
                    }
                }
            }
        }
    }
}

/** The filters with how many downloads each has, and the order of the list at their end. */
@Composable
private fun FilterRow(state: DownloadsUiState.Ready, onSelect: (DownloadFilter) -> Unit, onSortChange: (SortOrder) -> Unit) {
    val label = stringResource(R.string.filter_label)
    val scroll = rememberLazyListState()
    // The one that is on is seen whole (large text leaves room for two or three).
    LaunchedEffect(state.filter) {
        val index = state.filters.indexOf(state.filter)
        val shown = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        val whole = shown != null && shown.offset >= 0 && shown.offset + shown.size <= scroll.layoutInfo.viewportEndOffset
        if (index >= 0 && !whole) scroll.animateScrollToItem(index)
    }
    Row(modifier = Modifier.padding(top = Spacing.m, end = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(
            state = scroll,
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = label },
            contentPadding = PaddingValues(start = Dimens.ScreenGutter, end = Spacing.s),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            items(state.filters, key = { it.name }) { filter ->
                TailraceFilterChip(
                    selected = filter == state.filter,
                    onClick = { onSelect(filter) },
                    label = stringResource(filter.labelRes()),
                    count = state.counts[filter] ?: 0,
                    alert = filter == DownloadFilter.FAILED,
                    modifier = Modifier.animateItem(),
                )
            }
        }
        SortMenuButton(selected = state.sort, onSelect = onSortChange, enabled = !state.selecting)
    }
}

@Composable
private fun DownloadItem(
    download: Download,
    /** What a time is told from. Handed in, so a row that stays the same changes at midnight. */
    today: LocalDate,
    position: GroupPosition,
    onEvent: (DownloadsEvent) -> Unit,
    onOpen: () -> Unit,
    onOpenFile: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    /** Null when not selecting. */
    checked: Boolean? = null,
    /** Present for queued rows when two or more downloads wait in the queue. */
    queueIds: List<Long> = emptyList(),
) {
    // Deliberately not saved: the list keeps saved state per download id, and a row that was swiped
    // must never come back already swiped away.
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val dismissState = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    val deleteLabel = stringResource(R.string.action_delete)
    val scope = rememberCoroutineScope()
    val selectLabel = stringResource(R.string.action_select)
    val moveUpLabel = stringResource(R.string.queue_move_up)
    val moveDownLabel = stringResource(R.string.queue_move_down)
    var rowHeight by remember { mutableIntStateOf(0) }
    val queueIndex = if (checked == null && queueIds.size >= 2) queueIds.indexOf(download.id) else -1
    SwipeToDismissBox(
        state = dismissState,
        // No swiping rows away while choosing several.
        gesturesEnabled = checked == null,
        // Swiping and long press aren't available to every input method: offer them as actions.
        modifier = modifier.onSizeChanged { rowHeight = it.height }.semantics {
            if (checked == null) {
                customActions = buildList {
                    if (queueIndex > 0) {
                        add(CustomAccessibilityAction(moveUpLabel) {
                            reorderIds(queueIds, download.id, -1)?.let { onEvent(DownloadsEvent.Reorder(it)) }
                            true
                        })
                    }
                    if (queueIndex in 0 until queueIds.lastIndex) {
                        add(CustomAccessibilityAction(moveDownLabel) {
                            reorderIds(queueIds, download.id, 1)?.let { onEvent(DownloadsEvent.Reorder(it)) }
                            true
                        })
                    }
                    add(CustomAccessibilityAction(deleteLabel) {
                        onEvent(DownloadsEvent.RequestDelete(download.id))
                        true
                    })
                    add(CustomAccessibilityAction(selectLabel) {
                        onEvent(DownloadsEvent.StartSelection(download.id))
                        true
                    })
                }
            }
        },
        backgroundContent = {
            val toEnd = dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            // Only while it is swiped: under a row at rest its edge shone through as a thin red line.
            if (dismissState.dismissDirection != SwipeToDismissBoxValue.Settled) Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.errorContainer, position.shape())
                    .padding(horizontal = Spacing.xxl),
                contentAlignment = if (toEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Icon(
                    painterResource(R.drawable.ic_delete),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        },
        // Swiping asks what to delete; the row springs back and stays until the answer is Delete.
        onDismiss = {
            onEvent(DownloadsEvent.RequestDelete(download.id))
            scope.launch { dismissState.reset() }
        },
    ) {
        DownloadRow(
            download = download,
            today = today,
            position = position,
            onEvent = onEvent,
            onOpen = onOpen,
            onOpenFile = onOpenFile,
            selected = selected,
            checked = checked,
            queueIds = if (queueIndex >= 0) queueIds else emptyList(),
            rowHeight = { rowHeight },
        )
    }
}

@Composable
private fun DownloadRow(
    download: Download,
    today: LocalDate,
    position: GroupPosition,
    onEvent: (DownloadsEvent) -> Unit,
    onOpen: () -> Unit,
    onOpenFile: () -> Unit,
    selected: Boolean,
    checked: Boolean?,
    queueIds: List<Long> = emptyList(),
    /** The row's height in pixels, once laid out. */
    rowHeight: () -> Int = { 0 },
) {
    val status = download.status
    val scheme = MaterialTheme.colorScheme
    GroupedItem(
        position = position,
        // While selecting, a tap checks or unchecks the row instead of opening it.
        onClick = if (checked != null) ({ onEvent(DownloadsEvent.ToggleSelected(download.id)) }) else onOpen,
        selected = selected,
        onLongClick = if (checked == null) ({ onEvent(DownloadsEvent.StartSelection(download.id)) }) else null,
        onLongClickLabel = stringResource(R.string.action_select),
        checked = checked,
    ) {
        Row(
            modifier = Modifier.padding(start = RowPadding, top = RowPadding, bottom = RowPadding, end = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RowPadding),
        ) {
            FileTile(download.category, download.thumbnail(), badge = if (download.isTorrent) R.drawable.ic_torrent else null)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
            ) {
                Text(
                    text = download.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // A finished torrent's sharing bar comes and goes with Resume and Pause: it slides,
                // so the row grows and shrinks rather than jumps.
                val finishedTorrent = download.isFinishedTorrent
                AnimatedVisibility(
                    visible = status.showsProgress() && (!finishedTorrent || status == DownloadStatus.SEEDING),
                    enter = if (finishedTorrent) expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) else EnterTransition.None,
                    exit = if (finishedTorrent) shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()) else ExitTransition.None,
                ) {
                    // No data moves while the parts are joined: a full bar would say nothing, a moving one says it's working.
                    val progress = if (status == DownloadStatus.PROCESSING) null else download.progress
                    val paused = status == DownloadStatus.PAUSED || status.isWaitingForCondition
                    if (progress != null) {
                        DownloadProgressBar(
                            progress = progress,
                            // A sharing torrent has all it wanted: the full bar in the sharing colour
                            // (also while it slides away).
                            color = when {
                                paused -> scheme.outline
                                finishedTorrent || status == DownloadStatus.SEEDING -> scheme.tertiary
                                else -> scheme.primary
                            },
                            trackColor = if (paused) scheme.surfaceContainerHigh else scheme.secondaryContainer,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(Dimens.ThinProgress),
                            trackColor = scheme.secondaryContainer,
                        )
                    }
                }
                RowTextLine(
                    rowText(download, now = today.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant()),
                    color = if (status.isProblem) scheme.error else scheme.onSurfaceVariant,
                )
            }
            AnimatedContent(
                targetState = checked,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                contentAlignment = Alignment.Center,
                label = "trailing",
            ) { isChecked ->
                if (isChecked != null) {
                    // Shows the state only; the whole row is the checkbox.
                    Box(modifier = Modifier.size(Dimens.ActionButton), contentAlignment = Alignment.Center) {
                        Checkbox(checked = isChecked, onCheckedChange = null)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (queueIds.size >= 2) {
                            QueueDragHandle(
                                downloadId = download.id,
                                fileName = download.fileName,
                                queueIds = queueIds,
                                rowHeight = rowHeight,
                                onReorder = { onEvent(DownloadsEvent.Reorder(it)) },
                            )
                        }
                        TrailingAction(download, onEvent, onOpenFile)
                    }
                }
            }
        }
    }
}

/** The two ends of [text] on one line; the second goes under the first where they don't fit (large text, a long language). */
@Composable
private fun RowTextLine(text: RowText, color: Color) {
    val style = MaterialTheme.typography.bodySmall
    val gap = Spacing.s
    Layout(
        content = {
            Text(text.start, style = style, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
            text.end?.let { Text(it, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { parts, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val first = parts[0].measure(loose)
        val second = parts.getOrNull(1)?.measure(loose)
        val width = constraints.maxWidth
        val beside = second == null || first.width + gap.roundToPx() + second.width <= width
        layout(width, if (beside) maxOf(first.height, second?.height ?: 0) else first.height + second.height) {
            first.placeRelative(0, 0)
            second?.placeRelative(if (beside) width - second.width else 0, if (beside) 0 else first.height)
        }
    }
}

@Composable
private fun QueueDragHandle(
    downloadId: Long,
    fileName: String,
    queueIds: List<Long>,
    rowHeight: () -> Int,
    onReorder: (List<Long>) -> Unit,
) {
    val currentQueue by rememberUpdatedState(queueIds)
    val currentReorder by rememberUpdatedState(onReorder)
    val currentRowHeight by rememberUpdatedState(rowHeight)
    val gapPx = with(LocalDensity.current) { Dimens.GroupGap.toPx() }
    val haptics = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .size(width = 32.dp, height = Dimens.ActionButton)
            .pointerInput(downloadId) {
                var accumulated = 0f
                // The order as dragged so far. The saved one follows a moment later: worked out from
                // that, a quick drag would undo its own last steps.
                var order = emptyList<Long>()
                detectVerticalDragGestures(
                    onDragStart = {
                        accumulated = 0f
                        order = currentQueue
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        accumulated += dragAmount
                        val stepPx = currentRowHeight() + gapPx
                        val steps = (accumulated / stepPx).toInt()
                        if (steps != 0) {
                            // Without the ones that started downloading meanwhile.
                            order = order.filter { it in currentQueue }
                            val next = reorderIds(order, downloadId, steps)
                            if (next != null) {
                                // Past the first or last place the finger has to come back first.
                                accumulated -= (next.indexOf(downloadId) - order.indexOf(downloadId)) * stepPx
                                order = next
                                currentReorder(next)
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_drag_handle),
            contentDescription = stringResource(R.string.queue_drag, fileName),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Torrents wait for a VPN (Settings → Torrents → Only over a VPN): says so, with the way to turn one on. */
@Composable
private fun VpnBanner(count: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.extendedColors.warn
    Column(
        modifier = modifier
            .padding(horizontal = Dimens.ScreenGutter, vertical = Spacing.s)
            .fillMaxWidth()
            .background(colors.container, ShapeTokens.Card)
            .padding(start = Spacing.l, top = Spacing.l, end = Spacing.s, bottom = Spacing.xs),
    ) {
        Row(
            modifier = Modifier.padding(end = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Box(
                modifier = Modifier
                    .size(Dimens.CategoryTile)
                    .background(colors.onContainer.copy(alpha = 0.12f), CookieShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_vpn_lock), contentDescription = null, tint = colors.onContainer)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(stringResource(R.string.vpn_banner_title), style = MaterialTheme.typography.titleSmallEmphasized, color = colors.onContainer)
                Text(
                    pluralStringResource(R.plurals.vpn_banner_body, count, count),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onContainer,
                )
            }
        }
        TextButton(
            onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
            modifier = Modifier.align(Alignment.End),
        ) {
            Text(stringResource(R.string.vpn_open_settings), style = MaterialTheme.typography.labelLargeEmphasized, color = colors.onContainer)
        }
    }
}

private enum class RowAction { PAUSE_RESUME, RETRY, OPEN, SHARING, NONE }

/** A finished torrent opens like any finished download (sharing it again is in its details, and in the menu of a selection); while it shares it can be paused. */
private fun Download.rowAction(): RowAction = status.rowAction()

private fun DownloadStatus.rowAction(): RowAction = when (this) {
    DownloadStatus.DOWNLOADING,
    DownloadStatus.CONNECTING,
    DownloadStatus.WAITING_FOR_NETWORK,
    DownloadStatus.WAITING_FOR_CHARGER,
    DownloadStatus.WAITING_FOR_BATTERY,
    DownloadStatus.WAITING_FOR_HOURS,
    DownloadStatus.WAITING_FOR_VPN,
    DownloadStatus.QUEUED,
    DownloadStatus.SCHEDULED,
    DownloadStatus.PAUSED,
    -> RowAction.PAUSE_RESUME
    DownloadStatus.SEEDING -> RowAction.SHARING
    DownloadStatus.FAILED -> RowAction.RETRY
    DownloadStatus.COMPLETED -> RowAction.OPEN
    DownloadStatus.PROCESSING, DownloadStatus.VERIFYING, DownloadStatus.PUBLISHING, DownloadStatus.QUARANTINED -> RowAction.NONE
}

/**
 * Pause/resume, retry or open, by status. Switching kinds cross-fades; pause and resume are the
 * same button, which morphs its shape instead.
 */
@Composable
private fun TrailingAction(download: Download, onEvent: (DownloadsEvent) -> Unit, onOpenFile: () -> Unit) {
    AnimatedContent(
        targetState = download.rowAction(),
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        contentAlignment = Alignment.Center,
        label = "rowAction",
    ) { action ->
        TrailingActionContent(action, download, onEvent, onOpenFile)
    }
}

@Composable
private fun TrailingActionContent(
    action: RowAction,
    download: Download,
    onEvent: (DownloadsEvent) -> Unit,
    onOpenFile: () -> Unit,
) {
    val name = download.fileName
    when (action) {
        RowAction.PAUSE_RESUME -> {
            // A scheduled download gets the same play button: it starts now instead of later.
            val scheduled = download.status == DownloadStatus.SCHEDULED
            val paused = download.status == DownloadStatus.PAUSED || scheduled
            val haptics = rememberHaptics()
            PauseResumeButton(
                paused = paused,
                onClick = {
                    if (paused) haptics.resumed() else haptics.paused()
                    onEvent(if (paused) DownloadsEvent.Resume(download.id) else DownloadsEvent.Pause(download.id))
                },
                contentDescription = stringResource(
                    when {
                        scheduled -> R.string.action_start_item
                        paused -> R.string.action_resume_item
                        else -> R.string.action_pause_item
                    },
                    name,
                ),
            )
        }
        RowAction.RETRY -> RetryButton(
            contentDescription = stringResource(R.string.action_retry_item, name),
            onClick = { onEvent(DownloadsEvent.Retry(download.id)) },
        )
        RowAction.SHARING -> {
            val haptics = rememberHaptics()
            PauseResumeButton(
                paused = false,
                onClick = {
                    haptics.paused()
                    onEvent(DownloadsEvent.StopSharing(download.id))
                },
                contentDescription = stringResource(R.string.action_stop_sharing_item, name),
            )
        }
        RowAction.OPEN -> {
            val label = stringResource(R.string.action_open_item, name)
            TextButton(onClick = onOpenFile, modifier = Modifier.semantics { contentDescription = label }) {
                Text(stringResource(R.string.action_open), style = MaterialTheme.typography.labelLargeEmphasized)
            }
        }
        RowAction.NONE -> Unit
    }
}

private fun DownloadStatus.showsProgress(): Boolean = when (this) {
    DownloadStatus.DOWNLOADING,
    DownloadStatus.CONNECTING,
    DownloadStatus.PAUSED,
    DownloadStatus.WAITING_FOR_NETWORK,
    DownloadStatus.WAITING_FOR_CHARGER,
    DownloadStatus.WAITING_FOR_BATTERY,
    DownloadStatus.WAITING_FOR_HOURS,
    DownloadStatus.WAITING_FOR_VPN,
    DownloadStatus.SEEDING,
    DownloadStatus.PROCESSING,
    DownloadStatus.VERIFYING,
    -> true
    else -> false
}

private val RowPadding = Spacing.m + Spacing.xs / 2
private const val HERO_LINE = 0.55f
private val TitleMinSize = 18.sp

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
