package com.tailrace.app.ui.browser

import com.tailrace.app.ui.components.OwnScreenColor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import com.tailrace.app.R
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import java.time.Instant
import kotlin.math.sign

/** What the Browser tab shows. [url] is the open page; null means the start screen. */
data class BrowserUiState(
    val url: String? = null,
    /** What the open page calls itself. */
    val title: String? = null,
    val loading: Boolean = false,
    /** 0..1 while [loading]. */
    val progress: Float = 0f,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    /** The page couldn't be opened: why. */
    val failure: PageFailure? = null,
    val history: List<HistoryEntry> = emptyList(),
    /** The videos the open page offers. */
    val videos: List<PageVideo> = emptyList(),
    /** What the page's video is called (its title): the name of those of [videos] that have none of their own. */
    val videoTitle: String? = null,
    /** The list of [videos] is open. */
    val videosShown: Boolean = false,
    /** Several of [videos] are being selected in the list. */
    val selection: VideoSelection? = null,
    /** Those of [videos] that are among the downloads already. */
    val videosHave: Set<String> = emptySet(),
    /** A video is being read, and nothing can be offered yet. */
    val videoChecking: Boolean = false,
    /** The round button was asked to look for the page's videos again. */
    val looking: Boolean = false,
    /** The video in the page's player can't be saved: why. */
    val refused: StreamRefusal? = null,
    /** The sheet that says so is open. */
    val refusedShown: Boolean = false,
    /** What checking each address of [videos] said. */
    val videoDetails: Map<String, VideoDetails> = emptyMap(),
    /** Which of [videos] the page's player is on, and at which quality. */
    val playback: Playback = Playback(),
    /** The page's videos are being looked at again (the sheet is open and refreshing). */
    val videosRefreshing: Boolean = false,
    /** The bookmarks, newest first (the start screen lists them above the history). */
    val bookmarks: List<HistoryEntry> = emptyList(),
    /** The open page is one of [bookmarks]. */
    val bookmarked: Boolean = false,
    /** The shown tab asks for desktop pages. */
    val desktop: Boolean = false,
    /** The ad blocker is on, and what it stopped on this page. */
    val adBlock: Boolean = false,
    val adsBlocked: Int = 0,
    /** New windows from the open page's site are refused. */
    val popupsBlocked: Boolean = false,
    /** Ad blocking is paused for the open page's site. */
    val adsAllowed: Boolean = false,
    /** Find in page: the match shown (from 1) and how many there are; null before the first search. */
    val findMatch: Pair<Int, Int>? = null,
    /** Pulling the page down to reload: 0 (not pulling) to 1 (let go now to reload), a little more when stretched. */
    val pull: Float = 0f,
    /** A reload started by pulling is under way. */
    val pullRefreshing: Boolean = false,
    /** How many tabs are open (the number on the tabs button). */
    val tabCount: Int = 0,
    /** The shown tab, and the ones before and after it in the switcher's order (a sideways swipe on the bar goes to them). */
    val tabId: Long? = null,
    val previousTab: TabInfo? = null,
    val nextTab: TabInfo? = null,
    /** The shown tab is a private one, and how many of them are open. */
    val private: Boolean = false,
    val privateCount: Int = 0,
    /** The page is shown although its certificate is wrong: the user chose to go on. */
    val badCertificate: Boolean = false,
    /** A tab closed before can be brought back. */
    val canReopen: Boolean = false,
    /** Where a search from the address box goes. */
    val searchEngine: SearchEngine = SearchEngine.DUCKDUCKGO,
) {
    val pageOpen: Boolean get() = url != null

    /** How the page got here, for the sign beside its address; null where there is nothing to say (no page, or none yet). */
    val connection: Connection?
        get() = when {
            url == null -> null
            badCertificate -> Connection.ACCEPTED
            url.startsWith("https://", ignoreCase = true) -> Connection.SECURE
            url.startsWith("http://", ignoreCase = true) -> Connection.INSECURE
            else -> null
        }
}

/** Whether others on the way can read or change what goes between the phone and a page's site. */
enum class Connection {
    SECURE,
    INSECURE,

    /** The site's certificate is wrong, and the user went on. */
    ACCEPTED,
}

/** What the screen can ask for. */
data class BrowserActions(
    val onSubmit: (String) -> Unit = {},
    /** Close the shown tab. */
    val onClose: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onForward: () -> Unit = {},
    val onReload: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onCopyLink: () -> Unit = {},
    val onSharePage: () -> Unit = {},
    val onOpenHistory: (String) -> Unit = {},
    /** Open the link that was copied. */
    val onCopiedLink: () -> Unit = {},
    val onRemoveHistory: (String) -> Unit = {},
    val onClearData: () -> Unit = {},
    /** The round button, with videos on the page: the download of the one that is meant, or the list of them. */
    val onVideoButton: () -> Unit = {},
    /** Open or close the sheet on why the video can't be saved. */
    val onShowRefused: (Boolean) -> Unit = {},
    /** The page is read again: the video that couldn't be saved may be another by now. */
    val onLookAgain: () -> Unit = {},
    /** Open or close the list of the page's videos. */
    val onShowVideos: (Boolean) -> Unit = {},
    /** A video was picked from the list. */
    val onDownloadVideo: (PageVideo) -> Unit = {},
    /** The list's refresh button: look at the page again (what its player is on, videos found only now) and check every video again. */
    val onRefreshVideos: () -> Unit = {},
    /** Select several videos in the list, or (null) no more. */
    val onSelectVideos: (VideoSelection?) -> Unit = {},
    /** Start the selected ones, at a time or (null) now. */
    val onStartVideos: (Instant?, then: () -> Unit) -> Unit = { _, _ -> },
    /** One of the pictures the page has of its videos. */
    val loadPicture: suspend (String) -> ImageBitmap? = { null },
    /** Show the open tabs. */
    val onShowTabs: () -> Unit = {},
    val onToggleBookmark: () -> Unit = {},
    val onRemoveBookmark: (String) -> Unit = {},
    /** Puts the bookmark [url] in a folder (null: in none). */
    val onMoveBookmark: (url: String, folder: String?) -> Unit = { _, _ -> },
    val onRenameFolder: (folder: String, name: String) -> Unit = { _, _ -> },
    /** Takes a folder away, its bookmarks kept. */
    val onRemoveFolder: (String) -> Unit = {},
    /** Find in page: look for [String] (empty clears), go to the next or previous match, stop. */
    val onFind: (String) -> Unit = {},
    val onFindNext: (forward: Boolean) -> Unit = {},
    val onFindClose: () -> Unit = {},
    val onToggleDesktop: () -> Unit = {},
    val onToggleAdBlock: () -> Unit = {},
    val onPopupsBlocked: (Boolean) -> Unit = {},
    val onAdsAllowed: (Boolean) -> Unit = {},
    /** Clears the open page's site: its cookies and storage. */
    val onClearSiteData: () -> Unit = {},
    /** The start screen, to open something in a new tab (the page stays open in its own). */
    val onNewTab: () -> Unit = {},
    val onNewPrivateTab: () -> Unit = {},
    /** Closes every private tab and goes back to where private browsing was turned on. */
    val onClosePrivateTabs: () -> Unit = {},
    /** Brings back the tab closed last, and shows it. */
    val onReopenTab: () -> Unit = {},
    /** A sideways swipe on the bar has begun: the page is about to slide (a picture of it is taken first). */
    val onSwipeStart: () -> Unit = {},
    /** The swipe ended on another tab: show it. */
    val onSwipeToTab: (Long) -> Unit = {},
    /** Where the page is in the window (the tab switcher's zoom goes to and from there). */
    val onPageArea: (Rect) -> Unit = {},
)

/**
 * The Browser tab. Without a page it is the start screen (also the new-tab page): the address box,
 * its buttons, the bookmarks and the pages visited. With one, the page fills the screen under the bar.
 * A private tab has colours of its own ([PrivateTheme]). [page] draws the WebView, which only exists
 * while a page is open.
 */
@Composable
fun BrowserScreen(
    state: BrowserUiState,
    actions: BrowserActions,
    modifier: Modifier = Modifier,
    // What changes with every frame or request is asked for where it is drawn, not handed through the whole screen.
    pullProgress: () -> Float = { state.pull },
    loadProgress: () -> Float = { state.progress },
    adsBlocked: () -> Int = { state.adsBlocked },
    page: @Composable (Modifier) -> Unit,
) {
    OwnScreenColor(PrivateSurface.takeIf { state.private })
    PrivateTheme(state.private) {
        // Text on it, and what is behind the status bar, are the theme's: the app's own surface is under this screen.
        Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            BrowserContent(state, actions, pullProgress, loadProgress, adsBlocked, page)
        }
    }
}

@Composable
private fun BrowserContent(
    state: BrowserUiState,
    actions: BrowserActions,
    pullProgress: () -> Float,
    loadProgress: () -> Float,
    adsBlocked: () -> Int,
    page: @Composable (Modifier) -> Unit,
) {
    // Names the page from the first frame (the screen is built again on coming back from the tab switcher).
    val text = rememberTextFieldState(state.url?.let(BrowserAddress::display).orEmpty())
    var focused by remember { mutableStateOf(false) }
    var finding by rememberSaveable(state.tabId) { mutableStateOf(false) }
    BackHandler(enabled = finding) {
        finding = false
        actions.onFindClose()
    }

    // Where focus goes when an address is submitted: clearing it alone hands it back to the box.
    val pageFocus = remember { FocusRequester() }
    LaunchedEffect(state.url) {
        if (state.pageOpen) runCatching { pageFocus.requestFocus() }
    }

    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // Out of the address box, as after Go.
    val leaveBox = {
        keyboard?.hide()
        focusManager.clearFocus()
    }
    BackHandler(enabled = focused && state.pageOpen) { leaveBox() }
    val copiedLink = rememberCopiedLink(focused)
    // A private tab has no history to offer.
    val places = remember(state.bookmarks, state.history, state.private) {
        lazy(LazyThreadSafetyMode.NONE) { AddressSuggestions.Source(state.bookmarks, if (state.private) emptyList() else state.history) }
    }

    val bar: @Composable (Modifier) -> Unit = { barModifier ->
        BrowserBar(
            state = state,
            text = text,
            focused = focused,
            onFocusChange = { focused = it },
            finding = finding,
            onFindingChange = { finding = it },
            actions = actions,
            loadProgress = loadProgress,
            adsBlocked = adsBlocked,
            modifier = barModifier,
        )
    }

    // The address box is at the top, with the floating navigation left in place at the bottom, as on
    // the other main screens. Neither moves with the keyboard, so the keyboard slides up over the
    // page instead of resizing it (a WebView resized on every frame of the animation stutters).
    if (state.pageOpen) {
        val suggestions: (@Composable (Modifier) -> Unit)? = if (!focused) {
            null
        } else {
            { listModifier ->
                val typed = text.text.toString()
                SuggestionList(
                    suggestions = remember(typed, state.url, places) { places.value.of(typed, state.url) },
                    engine = state.searchEngine,
                    copiedLink = copiedLink,
                    onGo = { leaveBox(); actions.onSubmit(it) },
                    onOpen = { leaveBox(); actions.onOpenHistory(it) },
                    onCopiedLink = { leaveBox(); actions.onCopiedLink() },
                    onLeave = { leaveBox() },
                    page = state.url?.takeIf { it.isNotEmpty() }?.let { ShownPage(it, state.title) },
                    onCopyPage = { leaveBox(); actions.onCopyLink() },
                    onSharePage = { leaveBox(); actions.onSharePage() },
                    modifier = listModifier,
                )
            }
        }
        OpenPage(state, actions, focused || finding, pageFocus, bar, pullProgress, page, suggestions = suggestions)
    } else {
        Column(
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.browser_title),
                style = MaterialTheme.typography.headlineLargeEmphasized,
                modifier = Modifier
                    .widthIn(max = Dimens.MaxContentWidth)
                    .fillMaxWidth()
                    .padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.xxl, bottom = Spacing.s)
                    .semantics { heading() },
            )
            // Pulling the bar down opens the tabs, as on a page.
            bar(Modifier.widthIn(max = Dimens.MaxContentWidth).barGestures(enabled = !focused, sideways = false, onPullDown = actions.onShowTabs))
            StartScreen(
                history = state.history,
                bookmarks = state.bookmarks,
                filter = if (focused) text.text.toString() else "",
                actions = actions,
                go = if (focused) AddressSuggestions.of(text.text.toString(), null, emptyList(), emptyList()).go else null,
                engine = state.searchEngine,
                copiedLink = copiedLink && text.text.isBlank(),
                onGo = { leaveBox(); actions.onSubmit(it) },
                onCopiedLink = { leaveBox(); actions.onCopiedLink() },
                private = state.private,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private val sampleHistory = listOf(
    HistoryEntry("https://www.example.com/files", "Example files", "www.example.com", Instant.now()),
    HistoryEntry("https://mirror.example.org/iso", "Mirror downloads", "mirror.example.org", Instant.now()),
    HistoryEntry("https://videos.example.net/watch", "Videos", "videos.example.net", Instant.now()),
)

@ScreenPreviews
@Composable
private fun BrowserStartPreview() {
    PreviewTheme { BrowserScreen(BrowserUiState(history = sampleHistory), BrowserActions()) { Box(it) } }
}

@Preview(name = "Empty", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun BrowserEmptyPreview() {
    PreviewTheme { BrowserScreen(BrowserUiState(), BrowserActions()) { Box(it) } }
}

@Preview(name = "Page", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun BrowserPagePreview() {
    PreviewTheme {
        BrowserScreen(
            BrowserUiState(
                url = "https://www.example.com/downloads",
                loading = true,
                progress = 0.4f,
                videos = listOf(PageVideo(listOf(VideoSource("https://cdn.example.com/clip.mp4", null)))),
                tabCount = 3,
            ),
            BrowserActions(),
        ) { Box(it) }
    }
}
