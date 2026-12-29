package com.tailrace.app.ui.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.LocalBottomChromePadding
import com.tailrace.app.ui.components.SectionHeader
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.inLanguage
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.sign

/** Without a page: the bookmarks and what was visited, narrowed by what is typed in the box; or what this tab is for. */
@Composable
internal fun StartScreen(
    history: List<HistoryEntry>,
    filter: String,
    actions: BrowserActions,
    modifier: Modifier = Modifier,
    bookmarks: List<HistoryEntry> = emptyList(),
    /** A new private tab: it says what it is instead of listing the history. */
    private: Boolean = false,
    go: AddressSuggestions.Go? = null,
    engine: SearchEngine = SearchEngine.DUCKDUCKGO,
    copiedLink: Boolean = false,
    onGo: (String) -> Unit = {},
    onCopiedLink: () -> Unit = {},
) {
    fun List<HistoryEntry>.matching(): List<HistoryEntry> {
        val needle = filter.trim()
        return if (needle.isEmpty()) this else filter { it.title.contains(needle, ignoreCase = true) || it.url.contains(needle, ignoreCase = true) }
    }
    val shown = remember(history, filter) { history.matching() }
    val today = remember(history) { LocalDate.now() }
    // By day, unless something is looked for: then all that matches is one list.
    val days = remember(shown, today, filter.isBlank()) { if (filter.isBlank()) historyByDay(shown, today) else listOf(HistoryDay(null, shown)) }
    var openFolders by rememberSaveable { mutableStateOf(listOf<String>()) }
    val marks = remember(bookmarks, filter, openFolders) { bookmarkRows(bookmarks.matching(), openFolders, searching = filter.isNotBlank()) }
    val folders = remember(bookmarks) { foldersOf(bookmarks) }
    var moving by remember { mutableStateOf<HistoryEntry?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    moving?.let { entry ->
        MoveBookmarkDialog(
            current = entry.folder,
            folders = folders,
            onMove = {
                moving = null
                actions.onMoveBookmark(entry.url, it)
            },
            onDismiss = { moving = null },
        )
    }
    renaming?.let { folder ->
        RenameFolderDialog(
            folder = folder,
            folders = folders,
            onRename = { name ->
                renaming = null
                // An open folder stays open under its new name.
                openFolders = openFolders.map { if (it == folder) name else it }.distinct()
                actions.onRenameFolder(folder, name)
            },
            onDismiss = { renaming = null },
        )
    }
    LazyColumn(
        modifier = modifier.widthIn(max = Dimens.MaxContentWidth).fillMaxWidth(),
        // Room for the floating navigation. The keyboard isn't added: it covers the end of the list.
        contentPadding = PaddingValues(
            // A heading has room of its own above it; a row right under the box doesn't.
            top = if (go != null || copiedLink) Spacing.s else 0.dp,
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalBottomChromePadding.current,
        ),
    ) {
        goItems(go, engine, copiedLink, onGo, onCopiedLink)
        if (private) {
            item(key = "private") {
                EmptyState(
                    icon = R.drawable.ic_private,
                    title = stringResource(R.string.browser_private_title),
                    body = stringResource(R.string.browser_private_body),
                )
            }
        }
        if (marks.isNotEmpty()) {
            item(key = "bookmarksHeader") {
                Text(
                    stringResource(R.string.browser_bookmarks),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(start = Spacing.xxl, end = Spacing.s, top = Spacing.l, bottom = Spacing.s)
                        .semantics { heading() },
                )
            }
            bookmarkItems(
                rows = marks,
                actions = actions,
                onToggleFolder = { name -> openFolders = if (name in openFolders) openFolders - name else openFolders + name },
                onMove = { moving = it },
                onRenameFolder = { renaming = it },
            )
        }
        if (private) return@LazyColumn
        if (history.isEmpty()) {
            // Nothing to list yet: what this tab is for instead. While typing it would only be in the way.
            if (filter.isBlank()) {
                item(key = "hint") { DownloadHint(Modifier.padding(horizontal = Dimens.ScreenGutter)) }
                // Cookies and sign-ins can outlive the history.
                item(key = "clear") {
                    Box(Modifier.fillMaxWidth().padding(top = Spacing.s, end = Spacing.s), contentAlignment = Alignment.CenterEnd) { ClearDataButton(actions.onClearData) }
                }
            }
            return@LazyColumn
        }
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.xxl, end = Spacing.s, top = Spacing.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.browser_history),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                ClearDataButton(actions.onClearData)
            }
        }
        if (shown.isEmpty()) {
            item(key = "nomatch") {
                Text(
                    stringResource(R.string.browser_history_no_match),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.xxl),
                )
            }
        }
        days.forEach { day -> dayItems(day, today, actions) }
    }
}

/** One day of the history under its name. */
private fun LazyListScope.dayItems(day: HistoryDay, today: LocalDate, actions: BrowserActions) {
    if (day.date != null) {
        item(key = "day ${day.date}", contentType = "day") {
            Text(
                dayName(day.date, today),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.s, bottom = Spacing.s).semantics { heading() },
            )
        }
    }
    itemsIndexed(day.entries, key = { _, entry -> entry.url }, contentType = { _, _ -> "page" }) { index, entry ->
        HistoryRow(
            entry = entry,
            position = groupPosition(index, day.entries.size),
            onOpen = { actions.onOpenHistory(entry.url) },
            modifier = Modifier.padding(horizontal = Dimens.ScreenGutter).padding(bottom = if (index == day.entries.lastIndex) Spacing.s else Dimens.GroupGap),
        ) {
            IconButton(onClick = { actions.onRemoveHistory(entry.url) }) {
                Icon(
                    painterResource(R.drawable.ic_close),
                    contentDescription = stringResource(R.string.browser_history_remove, entry.title),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun dayName(date: LocalDate, today: LocalDate): String {
    val locale = currentLocale()
    return when (date) {
        today -> stringResource(R.string.section_today)
        today.minusDays(1) -> stringResource(R.string.section_yesterday)
        else -> remember(date, today, locale) {
            // The year only where it isn't this one.
            val parts = if (date.year == today.year) "EEEEdMMMM" else "dMMMMy"
            date.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, parts), locale).inLanguage(locale))
        }
    }
}

/** The pages last visited on [date], the last one first; null: of any day. */
internal data class HistoryDay(val date: LocalDate?, val entries: List<HistoryEntry>)

/** [entries], the newest first, by the day each was last visited in [zone]. What a clock set wrong puts after [today] counts as today's. */
internal fun historyByDay(entries: List<HistoryEntry>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<HistoryDay> =
    entries.groupBy { minOf(it.visitedAt.atZone(zone).toLocalDate(), today) }.map { (day, visited) -> HistoryDay(day, visited) }.sortedByDescending { it.date }

@Composable
private fun ClearDataButton(onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(Dimens.IconSmall))
        Text(stringResource(R.string.browser_clear_title), modifier = Modifier.padding(start = Spacing.s))
    }
}

/** How a file or a video gets from a page into Tailrace, in three steps. */
@Composable
private fun DownloadHint(modifier: Modifier = Modifier) {
    val steps = listOf(
        Triple(R.drawable.ic_search, R.string.browser_hint_open, R.string.browser_hint_open_body),
        Triple(R.drawable.ic_download, R.string.browser_hint_file, R.string.browser_hint_file_body),
        Triple(R.drawable.ic_videocam, R.string.browser_hint_video, R.string.browser_hint_video_body),
    )
    Column(modifier) {
        SectionHeader(stringResource(R.string.browser_hint_title))
        GroupedColumn {
            steps.forEachIndexed { index, (icon, title, body) ->
                GroupedItem(groupPosition(index, steps.size)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(Spacing.l),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
                    ) {
                        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** A page of the history or a bookmark; [trailing] is the button at its end. */
@Composable
internal fun HistoryRow(
    entry: HistoryEntry,
    position: com.tailrace.app.ui.theme.GroupPosition,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    GroupedItem(position = position, modifier = modifier.fillMaxWidth(), onClick = onOpen) {
        Row(
            modifier = Modifier.padding(start = Spacing.l, top = Spacing.s, bottom = Spacing.s, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Box(
                modifier = Modifier.size(Dimens.CategoryTile).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                val initial = entry.host.removePrefix("www.").firstOrNull()?.takeIf { it.isLetter() }
                if (initial != null) {
                    Text(
                        initial.uppercase(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                } else {
                    // An address made of numbers has no letter to show.
                    Icon(
                        painterResource(R.drawable.ic_public),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(Dimens.IconMedium),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    BrowserAddress.display(entry.url),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            trailing()
        }
    }
}
