package com.tailrace.app.ui.downloads

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import com.tailrace.app.R
import com.tailrace.app.domain.model.SortOrder
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.SortMenuButton
import com.tailrace.app.ui.components.TailraceFilterChip
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing

private fun DownloadFilter.labelRes(): Int = when (this) {
    DownloadFilter.ALL -> R.string.filter_all
    DownloadFilter.ACTIVE -> R.string.filter_active
    DownloadFilter.DONE -> R.string.filter_done
    DownloadFilter.FAILED -> R.string.filter_failed
}

@Composable
internal fun DownloadsHeader(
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

/** The filters with how many downloads each has, and the order of the list at their end. */
@Composable
internal fun FilterRow(state: DownloadsUiState.Ready, onSelect: (DownloadFilter) -> Unit, onSortChange: (SortOrder) -> Unit) {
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

private val TitleMinSize = 18.sp
