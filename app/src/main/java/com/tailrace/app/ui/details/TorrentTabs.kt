package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.TorrentLive
import com.tailrace.app.domain.model.TorrentPeer
import com.tailrace.app.domain.model.TorrentTracker
import com.tailrace.app.domain.model.TrackerState
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.folderText
import com.tailrace.app.ui.components.CategoryTile
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.FittingButtonRow
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.StatTile
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.dateTimeText
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.durationText
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.settings.seedGoalText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.ui.theme.shape
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.util.Formatters
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import java.util.Locale

// A torrent's details as tabs, like other torrent apps: Status, Info, Files, Trackers (web sources first), Peers, Pieces.

/** The tabs, in order. */
enum class TorrentTab(val title: Int) {
    STATUS(R.string.torrent_tab_status),
    INFO(R.string.torrent_tab_info),
    FILES(R.string.torrent_tab_files),
    TRACKERS(R.string.torrent_tab_trackers),
    PEERS(R.string.torrent_tab_peers),
    PIECES(R.string.torrent_tab_pieces),
}

/** What a torrent's tabs can ask for, beyond [DetailsEvent]s. */
@Immutable
internal data class TorrentTabActions(
    val onOpenFile: () -> Unit = {},
    val onOpenTorrentFile: (TorrentFile) -> Unit = {},
    val onCopy: (String, Int) -> Unit = { _, _ -> },
    val onDownloadLimit: () -> Unit = {},
    val onUploadLimit: () -> Unit = {},
    val onMove: () -> Unit = {},
    val onSaveTorrent: () -> Unit = {},
    val onShareMagnet: (String) -> Unit = {},
)

@Composable
internal fun TorrentTabsContent(
    download: Download,
    live: TorrentLive?,
    onEvent: (DetailsEvent) -> Unit,
    actions: TorrentTabActions,
    /** The tab shown first (design captures). */
    initialTab: TorrentTab = TorrentTab.STATUS,
) {
    val tabs = TorrentTab.entries
    val pager = rememberPagerState(initialPage = initialTab.ordinal) { tabs.size }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().widthIn(max = Dimens.MaxContentWidth)) {
        DetailsHero(download, Modifier.padding(horizontal = Dimens.ScreenGutter, vertical = Spacing.s))
        // The tab tapped (or swiped to) is the chosen one at once, not once the page is half way in.
        TabRow(tabs, selected = pager.targetPage) { i -> scope.launch { pager.goTo(i) } }
        // Each page is built once and then kept: a tab gone back to costs nothing to show. The one
        // shown first is built at once; the others one by one while nothing else happens, or as
        // soon as one is picked.
        val built = remember { mutableStateSetOf(initialTab.ordinal) }
        LaunchedEffect(pager) {
            for (page in buildOrder(initialTab.ordinal, tabs.size)) {
                delay(BUILD_GAP_MS)
                // Never while the pages move: building one then would hold up the slide.
                snapshotFlow { pager.isScrollInProgress }.first { !it }
                built += page
            }
        }
        val inputs = PageInputs(download, live, onEvent, actions)
        HorizontalPager(state = pager, modifier = Modifier.weight(1f), beyondViewportPageCount = tabs.size - 1, key = { tabs[it] }) { page ->
            val shown = page == pager.targetPage || page == pager.currentPage
            if (!shown && page !in built) return@HorizontalPager
            if (shown) SideEffect { built += page }
            // Out of sight, a page keeps what it last showed: redrawn every second for nobody, the
            // pages beside the one shown made switching tabs stutter.
            val now = heldUnless(shown, inputs)
            CompositionLocalProvider(LocalPageShown provides shown) {
                if (tabs[page] == TorrentTab.FILES) {
                    TorrentFilesPage(
                        download = now.download,
                        onPriority = { file, priority -> now.onEvent(DetailsEvent.TorrentFile(file.index, priority)) },
                        onOpenFile = now.actions.onOpenTorrentFile,
                        onAddWebLink = { now.onEvent(DetailsEvent.OpenWebLink(it.index)) },
                        onFolderPriority = { files, priority -> now.onEvent(DetailsEvent.TorrentFiles(files.map { it.index }, priority)) },
                        contentPadding = tabPadding(),
                    )
                } else TabPage {
                    when (tabs[page]) {
                        TorrentTab.STATUS -> StatusTab(now.download, now.live, now.onEvent, now.actions)
                        TorrentTab.FILES -> Unit // Above: a list of its own.
                        TorrentTab.TRACKERS -> TrackersTab(now.download, now.live, now.onEvent, now.actions)
                        TorrentTab.PEERS -> PeersTab(now.download, now.live, now.onEvent)
                        TorrentTab.PIECES -> PiecesMapCard(now.download)
                        TorrentTab.INFO -> InfoTab(now.download, now.live, now.onEvent, now.actions)
                    }
                }
            }
        }
    }
}

/** Whether the page drawing this is the one shown: one out of sight keeps still (no wave moving). */
internal val LocalPageShown = compositionLocalOf { true }

/** What every page is drawn from, held as one while its page is out of sight. */
private class PageInputs(
    val download: Download,
    val live: TorrentLive?,
    val onEvent: (DetailsEvent) -> Unit,
    val actions: TorrentTabActions,
)

/** [value] while [current]; otherwise the one it had when it last was. */
@Composable
private fun <T> heldUnless(current: Boolean, value: T): T {
    val held = remember { arrayOf<Any?>(value) }
    if (current) held[0] = value
    @Suppress("UNCHECKED_CAST")
    return held[0] as T
}

/** The pages to build after [first], nearest first, alternating sides: 0 → 1, 2, 3…; 2 → 1, 3, 0, 4… */
internal fun buildOrder(first: Int, count: Int): List<Int> =
    (1 until count).flatMap { d -> listOf(first - d, first + d) }.filter { it in 0 until count }

/** The wait before each page built ahead: the screen opens, and taps get in between. */
private const val BUILD_GAP_MS = 250L

/**
 * The tabs: all side by side when their titles fit, so the row never moves. A row that scrolls
 * moves itself to the tab picked, and a tap while it moves only stops it (the tab isn't picked,
 * and the next one has moved from under the finger): quick taps through the tabs were lost.
 * Only when the titles don't fit (a narrow screen, large text) does the row scroll.
 */
@Composable
private fun TabRow(tabs: List<TorrentTab>, selected: Int, onPick: (Int) -> Unit) {
    val titles = tabs.map { stringResource(it.title) }
    val style = MaterialTheme.typography.titleSmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widest = remember(titles, style, density) { titles.maxOf { measurer.measure(it, style, maxLines = 1).size.width } }
        val fits = with(density) { widest.toDp() } + FixedTabPadding * 2 <= maxWidth / tabs.size
        if (fits) {
            PrimaryTabRow(selectedTabIndex = selected, containerColor = MaterialTheme.colorScheme.surface) {
                titles.forEachIndexed { i, title ->
                    Tab(selected = selected == i, onClick = { onPick(i) }, modifier = Modifier.heightIn(min = TabHeight)) {
                        Text(title, style = style, maxLines = 1, softWrap = false)
                    }
                }
            }
        } else {
            PrimaryScrollableTabRow(
                selectedTabIndex = selected,
                edgePadding = Dimens.ScreenGutter,
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                titles.forEachIndexed { i, title ->
                    // Titles only: counts in them changed their widths as peers came and went,
                    // and the scrolling row drew one over another. Each tab says its count itself.
                    Tab(selected = selected == i, onClick = { onPick(i) }, text = { Text(title, maxLines = 1) })
                }
            }
        }
    }
}

/** The room on each side of a title in the fixed row, and the row's height (M3's for text tabs). */
private val FixedTabPadding = 6.dp
private val TabHeight = 48.dp

/** To [page]: from further than the next page, a jump to its neighbour first, so only one page slides by. */
private suspend fun PagerState.goTo(page: Int) {
    val from = targetPage
    if (abs(page - from) > 1) scrollToPage(if (page > from) page - 1 else page + 1)
    animateScrollToPage(page)
}

/** One tab's page: scrolls on its own, the cards spaced as on the rest of the screen. */
@Composable
private fun TabPage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(tabPadding()),
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
        content = content,
    )
}

/** The room around a tab's page. */
@Composable
private fun tabPadding() = PaddingValues(
    start = Dimens.ScreenGutter,
    end = Dimens.ScreenGutter,
    top = Spacing.l,
    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + Spacing.xxl,
)

// region Status

@Composable
private fun StatusTab(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit, actions: TorrentTabActions) {
    TorrentStatusCard(download, onEvent)
    TransferCard(download, live)
}

/** What went both ways: bytes, ratio, the swarm, pieces, and how long it has run and shared. */
@Composable
private fun TransferCard(download: Download, live: TorrentLive?) {
    val torrent = download.torrent ?: return
    TailraceCard {
        CardHeader(icon = R.drawable.ic_swap_vert, title = stringResource(R.string.torrent_transfer))
        TileRow(
            first = { StatTile(stringResource(R.string.torrent_stat_downloaded), bytesText(download.downloadedBytes), it) },
            second = { StatTile(stringResource(R.string.torrent_stat_uploaded), bytesText(torrent.uploadedBytes), it) },
        )
        TileRow(
            first = { StatTile(stringResource(R.string.torrent_share_ratio), Formatters.ratio(download.shareRatio), it) },
            second = {
                StatTile(
                    stringResource(R.string.torrent_availability),
                    live?.availability?.let { a -> Formatters.ratio(a) } ?: "—",
                    it,
                )
            },
        )
        TileRow(
            first = { StatTile(stringResource(R.string.torrent_stat_seeds), swarmText(torrent.seeds, torrent.swarmSeeds), it) },
            second = { StatTile(stringResource(R.string.torrent_stat_peers), swarmText(torrent.peers - torrent.seeds, torrent.swarmPeers), it) },
        )
        TileRow(
            first = {
                StatTile(
                    stringResource(R.string.torrent_pieces),
                    if (torrent.pieceCount > 0) stringResource(R.string.bytes_of_total, numberText(torrent.piecesDone), numberText(torrent.pieceCount)) else "—",
                    it,
                )
            },
            second = { StatTile(stringResource(R.string.torrent_piece_size), if (torrent.pieceSize > 0) bytesText(torrent.pieceSize) else "—", it) },
        )
        if (live != null && live.activeSeconds > 0) {
            TileRow(
                first = { StatTile(stringResource(R.string.torrent_active_time), durationText(live.activeSeconds), it) },
                second = { StatTile(stringResource(R.string.torrent_sharing_time), if (live.seedingSeconds > 0) durationText(live.seedingSeconds) else "—", it) },
            )
        }
    }
}

/** "4 (of 120)": connected, and in the swarm as the trackers count it. */
@Composable
private fun swarmText(connected: Int, swarm: Int?): String =
    if (swarm != null && swarm > 0) stringResource(R.string.torrent_swarm_count, connected.coerceAtLeast(0), swarm) else numberText(connected.coerceAtLeast(0))

// endregion

// region Trackers

@Composable
private fun TrackersTab(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit, actions: TorrentTabActions) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val trackers = live?.trackers.orEmpty()
    TailraceCard {
        CardHeader(icon = R.drawable.ic_lan, title = stringResource(R.string.torrent_peer_sources))
        InsetColumn {
            SourceRow(GroupPosition.First, "DHT", stringResource(R.string.torrent_source_dht), live?.dht == true, live?.isPrivate == true)
            SourceRow(GroupPosition.Middle, "PeX", stringResource(R.string.torrent_source_pex), live?.pex == true, live?.isPrivate == true)
            SourceRow(GroupPosition.Last, "LSD", stringResource(R.string.torrent_source_lsd), live?.lsd == true, live?.isPrivate == true)
        }
    }
    TailraceCard {
        CardHeader(icon = R.drawable.ic_torrent, title = stringResource(R.string.torrent_trackers_title)) {
            StatusPill(pluralStringResource(R.plurals.torrent_trackers, trackers.size, trackers.size))
        }
        if (trackers.isEmpty()) {
            Text(stringResource(R.string.torrent_no_trackers), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            InsetColumn {
                trackers.forEachIndexed { i, tracker ->
                    TrackerRow(
                        tracker = tracker,
                        position = groupPosition(i, trackers.size),
                        onCopy = { actions.onCopy(tracker.url, R.string.link_copied) },
                        onEdit = { editing = tracker.url },
                        onRemove = { onEvent(DetailsEvent.RemoveTracker(tracker.url)) },
                    )
                }
            }
        }
        FittingButtonRow(weights = listOf(1f, 1f), spacing = Spacing.s) {
            TonalAction(R.drawable.ic_add, stringResource(R.string.torrent_add_trackers)) { adding = true }
            TonalAction(R.drawable.ic_refresh, stringResource(R.string.torrent_reannounce), enabled = live?.running == true) { onEvent(DetailsEvent.Reannounce) }
        }
    }
    if (adding) {
        TextInputDialog(
            title = stringResource(R.string.torrent_add_trackers),
            label = stringResource(R.string.torrent_trackers_field),
            hint = stringResource(R.string.torrent_trackers_hint),
            initial = "",
            singleLine = false,
            confirm = stringResource(R.string.action_add),
            onConfirm = { text ->
                adding = false
                onEvent(DetailsEvent.AddTrackers(text.lines().map { it.trim() }.filter { it.isNotEmpty() }))
            },
            onDismiss = { adding = false },
        )
    }
    editing?.let { old ->
        TextInputDialog(
            title = stringResource(R.string.torrent_edit_tracker),
            label = stringResource(R.string.torrent_tracker_field),
            initial = old,
            confirm = stringResource(R.string.action_save),
            onConfirm = { text ->
                editing = null
                if (text.isNotBlank() && text.trim() != old) onEvent(DetailsEvent.RemoveTracker(old, replacement = text.trim()))
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun SourceRow(position: GroupPosition, name: String, body: String, on: Boolean, private: Boolean) {
    InsetItem(position = position) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyLargeEmphasized)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StatusPill(
                stringResource(
                    when {
                        private -> R.string.torrent_source_private
                        on -> R.string.torrent_source_on
                        else -> R.string.torrent_source_off
                    },
                ),
            )
        }
    }
}

@Composable
private fun TrackerRow(tracker: TorrentTracker, position: GroupPosition, onCopy: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        InsetItem(position = position, onClick = { menu = true }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    tracker.url,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                val (stateText, color) = when (tracker.state) {
                    TrackerState.WORKING -> stringResource(R.string.tracker_working) to MaterialTheme.extendedColors.pass.onContainer
                    TrackerState.UPDATING -> stringResource(R.string.tracker_updating) to MaterialTheme.colorScheme.onSurfaceVariant
                    TrackerState.ERROR -> (tracker.message?.takeIf { it.isNotBlank() } ?: stringResource(R.string.tracker_error)) to MaterialTheme.colorScheme.error
                    TrackerState.NOT_CONTACTED -> stringResource(R.string.tracker_not_contacted) to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(stateText, style = MaterialTheme.typography.bodySmallEmphasized, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val counts = buildList {
                    tracker.seeds?.let { add(pluralStringResource(R.plurals.tracker_seeds, it, it)) }
                    tracker.leechers?.let { add(pluralStringResource(R.plurals.tracker_leechers, it, it)) }
                    tracker.downloaded?.let { add(pluralStringResource(R.plurals.tracker_downloaded, it, it)) }
                    tracker.nextAnnounceSeconds?.takeIf { it > 0 && tracker.state != TrackerState.UPDATING }?.let { add(stringResource(R.string.tracker_next, durationText(it))) }
                    add(stringResource(R.string.tracker_tier, tracker.tier + 1))
                }
                Text(counts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.browser_link_copy)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_content_copy), contentDescription = null) },
                onClick = { menu = false; onCopy() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.torrent_edit_tracker)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
                onClick = { menu = false; onEdit() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.torrent_remove_tracker)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}

// endregion

// region Peers

@Composable
private fun PeersTab(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit) {
    var adding by rememberSaveable { mutableStateOf(false) }
    val peers = remember(live?.peers) { live?.peers.orEmpty().sortedByDescending { it.downBytesPerSecond + it.upBytesPerSecond } }
    // Web servers that have the files: they send pieces like peers do (speed, what they sent),
    // first, as the one source here the user adds.
    WebSeedsCard(
        download = download,
        onAdd = { onEvent(DetailsEvent.OpenWebLink()) },
        onRemove = { onEvent(DetailsEvent.RemoveWebSeed(it.id)) },
        onRetry = { onEvent(DetailsEvent.RetryWebSeed(it.id)) },
    )
    TailraceCard {
        CardHeader(icon = R.drawable.ic_lan, title = stringResource(R.string.torrent_tab_peers)) {
            StatusPill(pluralStringResource(R.plurals.torrent_peers, peers.size, peers.size))
        }
        if (peers.isEmpty()) {
            Text(
                stringResource(if (live?.running == true) R.string.torrent_no_peers else R.string.torrent_peers_stopped),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            InsetColumn {
                peers.forEachIndexed { i, peer -> PeerRow(peer, groupPosition(i, peers.size)) }
            }
        }
        TonalAction(R.drawable.ic_add, stringResource(R.string.torrent_add_peer), enabled = live?.running == true, modifier = Modifier.fillMaxWidth()) { adding = true }
    }
    if (adding) {
        TextInputDialog(
            title = stringResource(R.string.torrent_add_peer),
            label = stringResource(R.string.torrent_peer_field),
            hint = stringResource(R.string.torrent_peer_hint),
            initial = "",
            keyboard = KeyboardType.Uri,
            confirm = stringResource(R.string.action_add),
            onConfirm = { text ->
                adding = false
                onEvent(DetailsEvent.AddPeer(text.trim()))
            },
            onDismiss = { adding = false },
        )
    }
}

/** The flag of [country] ("DE"): its two letters as the symbols a font draws as one flag. */
internal fun flagOf(country: String): String =
    country.map { String(Character.toChars(REGIONAL_INDICATOR_A + (it - 'A'))) }.joinToString("")

private const val REGIONAL_INDICATOR_A = 0x1F1E6

@Composable
private fun PeerRow(peer: TorrentPeer, position: GroupPosition) {
    val locale = currentLocale()
    val country = remember(peer.country, locale) { peer.country?.let { Locale("", it).getDisplayCountry(locale) } }
    InsetItem(position = position) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                // The country is named below: the flag alone says nothing to a screen reader.
                peer.country?.let { Text(flagOf(it), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clearAndSetSemantics { }) }
                Text(
                    peer.address,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.percent, Formatters.percent(peer.progress)),
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                listOfNotNull(peer.client.ifBlank { stringResource(R.string.torrent_peer_unknown_client) }, country).joinToString(" · "),
                style = MaterialTheme.typography.bodySmallEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val downSpeed = speedText(peer.downBytesPerSecond)
            val upSpeed = speedText(peer.upBytesPerSecond)
            val flags = buildList {
                if (peer.web) add(stringResource(R.string.peer_flag_web))
                if (peer.seed) add(stringResource(R.string.peer_flag_seed))
                if (peer.encrypted) add(stringResource(R.string.peer_flag_encrypted))
                if (peer.utp) add("µTP")
                if (peer.incoming) add(stringResource(R.string.peer_flag_incoming))
            }
            val line = listOf("↓ $downSpeed", "↑ $upSpeed") + flags
            val spoken = (listOf(
                "${stringResource(R.string.stat_download)} $downSpeed",
                "${stringResource(R.string.stat_upload)} $upSpeed",
            ) + flags).joinToString(", ")
            Text(
                line.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = spoken },
            )
        }
    }
}

// endregion

// region Info

@Composable
private fun InfoTab(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit, actions: TorrentTabActions) {
    val torrent = download.torrent ?: return
    TorrentInfoCard(
        download = download,
        onCopy = { actions.onCopy(it, R.string.hash_copied) },
        onCopyMagnet = { actions.onCopy(it, R.string.torrent_magnet_copied) },
        onRecheck = { onEvent(DetailsEvent.Recheck) },
        onSequential = { onEvent(DetailsEvent.Sequential(it)) },
        onFirstLast = { onEvent(DetailsEvent.FirstLastFirst(it)) },
        showOrder = false,
    )
    OptionsCard(download, live, onEvent, actions)
    // What the torrent file says of itself, and where it is.
    val rows = buildList<Pair<Int, String>> {
        add(R.string.torrent_info_name to download.fileName)
        download.totalBytes?.let { add(R.string.torrent_info_size to bytesText(it)) }
        if (torrent.hasMetadata) add(R.string.torrent_info_files to numberText(torrent.files.size))
        if (torrent.pieceCount > 0) add(R.string.torrent_pieces to "${numberText(torrent.pieceCount)} × ${bytesText(torrent.pieceSize)}")
        live?.createdBy?.takeIf { it.isNotBlank() }?.let { add(R.string.torrent_info_created_by to it) }
        live?.createdAt?.let { add(R.string.torrent_info_created_on to dateTimeText(it)) }
        live?.comment?.takeIf { it.isNotBlank() }?.let { add(R.string.torrent_info_comment to it) }
        if (live?.isPrivate == true) add(R.string.torrent_info_private to stringResource(R.string.yes))
    }
    val placeRows = buildList<Pair<Int, String>> {
        add(R.string.saved_to to folderText(live?.savePath ?: download.savedTo))
        add(R.string.torrent_info_added to dateTimeText(download.createdAt))
        download.completedAt?.let { add(R.string.torrent_info_finished to dateTimeText(it)) }
    }
    InfoGroup(rows)
    InfoGroup(placeRows)
}

@Composable
private fun InfoGroup(rows: List<Pair<Int, String>>) {
    if (rows.isEmpty()) return
    GroupedColumn {
        rows.forEachIndexed { i, (label, value) -> InfoRow(groupPosition(i, rows.size), stringResource(label), value) }
    }
}

/** This torrent's own settings: order, limits, how long it shares, and moving or saving it. */
@Composable
private fun OptionsCard(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit, actions: TorrentTabActions) {
    val torrent = download.torrent ?: return
    val finished = download.status == DownloadStatus.COMPLETED || download.status == DownloadStatus.SEEDING
    TailraceCard {
        CardHeader(icon = R.drawable.ic_tune, title = stringResource(R.string.torrent_options))
        if (!finished) {
            OptionSwitch(R.drawable.ic_reorder, stringResource(R.string.torrent_sequential), stringResource(R.string.torrent_sequential_body), torrent.sequential) {
                onEvent(DetailsEvent.Sequential(it))
            }
            OptionSwitch(R.drawable.ic_first_last, stringResource(R.string.torrent_first_last), stringResource(R.string.torrent_first_last_body), torrent.firstLastFirst) {
                onEvent(DetailsEvent.FirstLastFirst(it))
            }
        }
        InsetColumn {
            LimitRow(GroupPosition.First, R.drawable.ic_download, stringResource(R.string.torrent_download_limit), download.speedLimit, actions.onDownloadLimit)
            LimitRow(GroupPosition.Middle, R.drawable.ic_upload, stringResource(R.string.torrent_upload_limit), live?.uploadLimit ?: 0, actions.onUploadLimit)
            SeedGoalRow(GroupPosition.Last, live?.seedGoal) { onEvent(DetailsEvent.SeedGoalChanged(it)) }
        }
        FittingButtonRow(weights = listOf(1f, 1f), spacing = Spacing.s) {
            TonalAction(R.drawable.ic_folder_open, stringResource(R.string.torrent_move), enabled = torrent.hasMetadata, onClick = actions.onMove)
            TonalAction(R.drawable.ic_description, stringResource(R.string.torrent_save_file), enabled = torrent.hasMetadata, onClick = actions.onSaveTorrent)
        }
        torrent.magnet?.let { magnet ->
            TonalAction(R.drawable.ic_share, stringResource(R.string.torrent_share_magnet), modifier = Modifier.fillMaxWidth()) { actions.onShareMagnet(magnet) }
        }
    }
}

@Composable
private fun OptionSwitch(icon: Int, title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        CheckSwitch(checked = checked, onCheckedChange = null)
    }
}

/** How long this torrent shares once finished: as Settings says, or its own; picked from a menu. */
@Composable
private fun SeedGoalRow(position: GroupPosition, goal: SeedGoal?, onPick: (SeedGoal?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        InsetItem(position = position, onClick = { menu = true }) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.l),
            ) {
                Icon(painterResource(R.drawable.ic_swap_vert), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.torrent_own_seed_goal), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(
                    if (goal == null) stringResource(R.string.seed_default) else seedGoalText(goal),
                    style = MaterialTheme.typography.bodyMediumEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            (listOf<SeedGoal?>(null) + SeedGoal.entries).forEach { option ->
                DropdownMenuItem(
                    text = { Text(if (option == null) stringResource(R.string.seed_default_long) else seedGoalText(option)) },
                    trailingIcon = { if (option == goal) Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
                    onClick = {
                        menu = false
                        onPick(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun LimitRow(position: GroupPosition, icon: Int, label: String, bytesPerSecond: Long, onClick: () -> Unit) {
    InsetItem(position = position, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                if (bytesPerSecond > 0) speedText(bytesPerSecond) else stringResource(R.string.upload_limit_none),
                style = MaterialTheme.typography.bodyMediumEmphasized,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

// endregion

/** Rows inside a card, grouped as the file list is: inset surfaces with small gaps. */
@Composable
private fun InsetColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap), content = content)
}

@Composable
private fun InsetItem(position: GroupPosition, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val color = MaterialTheme.extendedColors.cardInset
    if (onClick != null) {
        Surface(onClick = onClick, shape = position.shape(), color = color, modifier = Modifier.fillMaxWidth(), content = content)
    } else {
        Surface(shape = position.shape(), color = color, modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun TonalAction(icon: Int, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = Dimens.TonalButton),
        contentPadding = PaddingValues(horizontal = Spacing.m),
    ) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
        Text(label, style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.padding(start = Spacing.s), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A dialog with one field: trackers to add (one per line), a tracker to change, a peer to connect to. */
@Composable
private fun TextInputDialog(
    title: String,
    label: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    hint: String? = null,
    singleLine: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Uri,
) {
    val state = rememberTextFieldState(initial)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                com.tailrace.app.ui.components.LabeledField(
                    state = state,
                    label = label,
                    lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(minHeightInLines = 3),
                    keyboardType = keyboard,
                    onKeyboardAction = if (singleLine) {
                        {
                            val text = state.text.toString()
                            if (text.isNotBlank()) onConfirm(text)
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        confirmButton = {
            val text = state.text.toString()
            TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
