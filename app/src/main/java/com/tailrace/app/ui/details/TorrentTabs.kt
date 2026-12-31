package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.TorrentLive
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.StatTile
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.durationText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.util.Formatters
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
                } else if (tabs[page] == TorrentTab.PEERS) {
                    PeersPage(now.download, now.live, now.onEvent, tabPadding())
                } else TabPage {
                    when (tabs[page]) {
                        TorrentTab.STATUS -> StatusTab(now.download, now.live, now.onEvent, now.actions)
                        TorrentTab.FILES, TorrentTab.PEERS -> Unit // Above: lists of their own.
                        TorrentTab.TRACKERS -> TrackersTab(now.download, now.live, now.onEvent, now.actions)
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
