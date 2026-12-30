package com.tailrace.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.ui.browser.BrowserActions
import com.tailrace.app.ui.browser.BrowserScreen
import com.tailrace.app.ui.browser.BrowserUiState
import com.tailrace.app.ui.browser.TabInfo
import com.tailrace.app.ui.browser.TabSwitcher
import com.tailrace.app.ui.browser.PageVideo
import com.tailrace.app.ui.browser.VideoSource
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import com.tailrace.app.ui.components.LocalNavFab
import com.tailrace.app.ui.components.NavFabState
import com.tailrace.app.ui.components.PreviewTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.tailrace.app.ui.browser.VideoDetails
import androidx.compose.ui.test.assertIsNotEnabled
import java.time.Instant

/** The Browser tab's screens, with a plain box where the WebView goes. */
@OptIn(ExperimentalTestApi::class)
class BrowserScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val history = listOf(
        HistoryEntry("https://www.example.com/files", "Example files", "www.example.com", Instant.now()),
        HistoryEntry("https://mirror.example.org/iso", "Mirror downloads", "mirror.example.org", Instant.now()),
    )

    private fun show(state: BrowserUiState, actions: BrowserActions = BrowserActions()) {
        compose.setContent {
            PreviewTheme {
                BrowserScreen(state, actions) { Box(it.testTag("page")) }
            }
        }
    }

    @Test
    fun theStartScreenListsTheSitesVisitedAndHasNoWebView() {
        show(BrowserUiState(history = history))
        compose.onNodeWithText("Example files").assertExists()
        compose.onNodeWithText("Mirror downloads").assertExists()
        compose.onNodeWithText("example.com/files").assertExists()
        compose.onNodeWithTag("page").assertDoesNotExist()
        compose.onNodeWithContentDescription("Reload page").assertDoesNotExist()
    }

    @Test
    fun withoutHistoryTheStartScreenSaysSo() {
        show(BrowserUiState())
        compose.onNodeWithText("How to download from a page").assertExists()
        // Cookies can outlive the history, so the button stays.
        compose.onNodeWithText("Clear browsing data").assertExists()
    }

    @Test
    fun tappingASiteOpensItAndTheCrossRemovesIt() {
        var opened: String? = null
        var removed: String? = null
        show(BrowserUiState(history = history), BrowserActions(onOpenHistory = { opened = it }, onRemoveHistory = { removed = it }))
        compose.onNodeWithText("Example files").performClick()
        assertEquals("https://www.example.com/files", opened)
        compose.onNodeWithContentDescription("Remove Mirror downloads from history").performClick()
        assertEquals("https://mirror.example.org/iso", removed)
    }

    @Test
    fun clearDataAsksTheScreensOwner() {
        var asked = 0
        show(BrowserUiState(history = history), BrowserActions(onClearData = { asked++ }))
        compose.onNodeWithText("Clear browsing data").performClick()
        assertEquals(1, asked)
    }

    @Test
    fun typingFiltersTheSitesAndSubmitSearchesOrOpens() {
        var submitted: String? = null
        show(BrowserUiState(history = history), BrowserActions(onSubmit = { submitted = it }))
        val box = compose.onNodeWithContentDescription("Search or type a link")
        box.performTextInput("mirror")
        compose.onNodeWithText("Mirror downloads").assertExists()
        compose.onNodeWithText("Example files").assertDoesNotExist()
        box.performImeAction()
        assertEquals("mirror", submitted)
    }

    @Test
    fun anOpenPageShowsItsBarAndItsMenuClosesTheTab() {
        var closed = 0
        show(BrowserUiState(url = "https://www.example.com/files"), BrowserActions(onClose = { closed++ }))
        compose.onNodeWithTag("page").assertExists()
        compose.onNodeWithText("example.com/files").assertExists()
        compose.onNodeWithText("History").assertDoesNotExist()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Close tab").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun aNewPrivateTabIsOneTapAwayWithAndWithoutAPage() {
        var opened = 0
        var state by mutableStateOf(BrowserUiState())
        compose.setContent { PreviewTheme { BrowserScreen(state, BrowserActions(onNewPrivateTab = { opened++ })) { Box(it) } } }
        compose.onNodeWithContentDescription("New private tab").performClick()
        state = BrowserUiState(url = "https://www.example.com/files")
        compose.onNodeWithContentDescription("New private tab").performClick()
        assertEquals(2, opened)
    }

    @Test
    fun whileLoadingTheBoxOffersStopInsteadOfReload() {
        var stops = 0
        show(BrowserUiState(url = "https://example.com", loading = true, progress = 0.3f), BrowserActions(onStop = { stops++ }))
        compose.onNodeWithContentDescription("Reload page").assertDoesNotExist()
        compose.onNodeWithContentDescription("Stop loading").performClick()
        assertEquals(1, stops)
    }

    @Test
    fun theTabsButtonCountsTheTabsAndOpensThem() {
        var shown = 0
        show(BrowserUiState(url = "https://example.com", tabCount = 3), BrowserActions(onShowTabs = { shown++ }))
        compose.onNodeWithContentDescription("3 tabs open").performClick()
        assertEquals(1, shown)
    }

    @Test
    fun theStartScreenAlwaysHasTheTabsButton() {
        var shown = 0
        var state by mutableStateOf(BrowserUiState(history = history))
        compose.setContent { PreviewTheme { BrowserScreen(state, BrowserActions(onShowTabs = { shown++ })) { Box(it) } } }
        // No tab yet: the tabs can still be opened, to start one from there.
        compose.onNodeWithContentDescription("0 tabs open").performClick()
        assertEquals(1, shown)
        compose.runOnUiThread { state = BrowserUiState(history = history, tabCount = 1) }
        compose.onNodeWithContentDescription("1 tab open").assertExists()
    }

    @Test
    fun aNewTabIsNamedSoInTheSwitcher() {
        var picked: Long? = null
        compose.setContent {
            PreviewTheme {
                TabSwitcher(listOf(TabInfo(5, null, null, null, blank = true)), currentId = 5, onSelect = { picked = it }, onClose = {}, onNewTab = {}, onCloseAll = {}, onBack = {})
            }
        }
        compose.onNodeWithText("New tab").performClick()
        assertEquals(5L, picked)
    }

    @Test
    fun withNoTabsTheSwitcherOffersANewOne() {
        var newTabs = 0
        compose.setContent {
            PreviewTheme { TabSwitcher(emptyList(), currentId = null, onSelect = {}, onClose = {}, onNewTab = { newTabs++ }, onCloseAll = {}, onBack = {}) }
        }
        compose.onNodeWithText("0 tabs").assertExists()
        compose.onNodeWithText("No open tabs").assertExists()
        compose.onNodeWithText("New tab").performClick()
        assertEquals(1, newTabs)
    }

    @Test
    fun thePageMenuOpensANewTab() {
        var opened = 0
        show(BrowserUiState(url = "https://example.com", tabCount = 1), BrowserActions(onNewTab = { opened++ }))
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("New tab").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun theSwitcherShowsEachTabAndPicksOrClosesOne() {
        var picked: Long? = null
        var closed: Long? = null
        var newTabs = 0
        val tabs = listOf(
            TabInfo(1, "https://www.example.com/files", "Example files", null),
            TabInfo(2, "https://mirror.example.org/iso", null, null),
        )
        compose.setContent {
            PreviewTheme {
                TabSwitcher(tabs, currentId = 1, onSelect = { picked = it }, onClose = { closed = it }, onNewTab = { newTabs++ }, onCloseAll = {}, onBack = {})
            }
        }
        compose.onNodeWithText("2 tabs").assertExists()
        compose.onNodeWithText("Example files").assertIsSelected()
        // A tab with no title yet is named by its address.
        compose.onNodeWithText("mirror.example.org/iso").performClick()
        assertEquals(2L, picked)
        compose.onNodeWithContentDescription("Close Example files").performClick()
        assertEquals(1L, closed)
        compose.onNodeWithContentDescription("New tab").performClick()
        assertEquals(1, newTabs)
    }

    @Test
    fun pullingTheAddressBarDownOpensTheTabs() {
        var shown = 0
        show(BrowserUiState(url = "https://example.com", tabCount = 2), BrowserActions(onShowTabs = { shown++ }))
        compose.onNodeWithContentDescription("Search or type a link").performTouchInput { swipeDown(endY = bottom + 300f) }
        compose.waitForIdle()
        assertEquals(1, shown)
        // A drag is not a tap: the box was not opened for typing.
        compose.onNodeWithContentDescription("Search or type a link").assertIsNotFocused()
    }

    @Test
    fun swipingTheAddressBarSidewaysGoesToTheTabBeside() {
        var swipedTo: Long? = null
        var started = 0
        show(
            BrowserUiState(
                url = "https://example.com",
                tabCount = 3,
                tabId = 2,
                previousTab = TabInfo(1, "https://a.example/", "A", null),
                nextTab = TabInfo(3, "https://c.example/", "C", null),
            ),
            BrowserActions(onSwipeToTab = { swipedTo = it }, onSwipeStart = { started++ }),
        )
        // The finger goes left: the tab after comes in from the right.
        compose.onNodeWithContentDescription("Search or type a link").performTouchInput { swipeLeft(startX = right, endX = left - 200f) }
        compose.waitUntil(3_000) { swipedTo != null }
        assertEquals(3L, swipedTo)
        assertEquals(1, started)
        compose.onNodeWithContentDescription("Search or type a link").assertIsNotFocused()
    }

    @Test
    fun swipingTowardNoTabPutsThePageBack() {
        var swipedTo: Long? = null
        show(
            BrowserUiState(url = "https://example.com", tabCount = 1, tabId = 1),
            BrowserActions(onSwipeToTab = { swipedTo = it }),
        )
        compose.onNodeWithContentDescription("Search or type a link").performTouchInput { swipeRight(startX = left, endX = right + 200f) }
        compose.waitForIdle()
        assertEquals(null, swipedTo)
    }

    @Test
    fun swipingACardSidewaysClosesItsTab() {
        var closed: Long? = null
        var picked: Long? = null
        val tabs = listOf(
            TabInfo(1, "https://www.example.com/files", "Example files", null),
            TabInfo(2, "https://mirror.example.org/iso", "Mirror", null),
        )
        compose.setContent {
            PreviewTheme {
                TabSwitcher(tabs, currentId = 1, onSelect = { picked = it }, onClose = { closed = it }, onNewTab = {}, onCloseAll = {}, onBack = {})
            }
        }
        compose.onNodeWithText("Mirror").performTouchInput { swipeLeft(startX = centerX, endX = left - 400f) }
        compose.waitUntil(3_000) { closed != null }
        assertEquals(2L, closed)
        assertEquals(null, picked)
    }

    private val navFab = NavFabState()

    private fun showWithNavFab(state: BrowserUiState, actions: BrowserActions = BrowserActions()) {
        compose.setContent {
            PreviewTheme {
                CompositionLocalProvider(LocalNavFab provides navFab) {
                    BrowserScreen(state, actions) { Box(it.testTag("page")) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun video(url: String, name: String? = null) = PageVideo(listOf(VideoSource(url, "https://example.com/watch")), name)

    @Test
    fun aVideoTurnsTheNavigationsRoundButtonIntoItsDownload() {
        var pressed = 0
        val video = video("https://cdn.example.com/clip.mp4")
        showWithNavFab(
            BrowserUiState(url = "https://example.com/watch", videos = listOf(video), videoDetails = mapOf(video.id to VideoDetails(sizeBytes = 5_000_000))),
            BrowserActions(onVideoButton = { pressed++ }),
        )
        assertEquals("Download video", navFab.action?.label)
        compose.runOnUiThread { navFab.action!!.onClick() }
        compose.waitForIdle()
        assertEquals(1, pressed)
        // No list by itself: whether one is needed is decided once the page has been asked.
        compose.onNodeWithText("Choose a video").assertDoesNotExist()
    }

    @Test
    fun severalVideosAreChosenFromTheList() {
        var downloaded: PageVideo? = null
        val videos = listOf(video("https://cdn.example.com/second.mp4", "Second"), video("https://cdn.example.com/first.webm", "First"))
        showWithNavFab(BrowserUiState(url = "https://example.com/watch", videos = videos, videosShown = true), BrowserActions(onDownloadVideo = { downloaded = it }))
        assertEquals("Download video (2)", navFab.action?.label)
        compose.onNodeWithText("2 on this page").assertExists()
        compose.onNodeWithText("First").performClick()
        assertEquals(videos[1], downloaded)
    }

    @Test
    fun theListShowsItIsLookingAgainAndCanBeAskedToAgain() {
        var refreshed = 0
        val video = video("https://cdn.example.com/clip.mp4")
        var state by mutableStateOf(BrowserUiState(url = "https://example.com/watch", videos = listOf(video), videosShown = true, videosRefreshing = true))
        compose.setContent {
            PreviewTheme {
                CompositionLocalProvider(LocalNavFab provides navFab) {
                    BrowserScreen(state, BrowserActions(onRefreshVideos = { refreshed++ })) { Box(it) }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Looking at the page again…").assertExists()
        compose.onNodeWithText("Checking…", substring = true).assertExists()
        compose.onNodeWithContentDescription("Look again").assertIsNotEnabled()
        compose.runOnUiThread { state = state.copy(videosRefreshing = false, videoDetails = mapOf(video.id to VideoDetails(sizeBytes = 2_000_000))) }
        compose.onNodeWithText("1 on this page").assertExists()
        compose.onNodeWithText("2.0 MB", substring = true).assertExists()
        compose.onNodeWithContentDescription("Look again").performClick()
        assertEquals(1, refreshed)
    }

    @Test
    fun withoutAVideoTheRoundButtonLooksAgain() {
        var looked = 0
        showWithNavFab(BrowserUiState(url = "https://example.com"), BrowserActions(onLookAgain = { looked++ }))
        assertEquals("Look for videos again", navFab.action?.label)
        compose.runOnUiThread { navFab.action?.onClick?.invoke() }
        assertEquals(1, looked)
        compose.onNodeWithText("Download video").assertDoesNotExist()
    }

    @Test
    fun lookingAgainTurnsTheButton() {
        showWithNavFab(BrowserUiState(url = "https://example.com", looking = true))
        assertEquals(true, navFab.action?.spin)
    }

    @Test
    fun theStartScreenLeavesTheRoundButtonAlone() {
        showWithNavFab(BrowserUiState())
        assertEquals(null, navFab.action)
    }

    @Test
    fun closingTheSiteGivesTheRoundButtonBack() {
        var state by mutableStateOf(BrowserUiState(url = "https://example.com/watch", videos = listOf(video("https://cdn.example.com/clip.mp4"))))
        compose.setContent {
            PreviewTheme { CompositionLocalProvider(LocalNavFab provides navFab) { BrowserScreen(state, BrowserActions()) { Box(it) } } }
        }
        compose.waitForIdle()
        assertTrue(navFab.action != null)
        compose.runOnUiThread { state = BrowserUiState() }
        compose.waitForIdle()
        assertEquals(null, navFab.action)
    }

    @Test
    fun bookmarksAreListedAboveTheHistory() {
        var removed: String? = null
        val marks = listOf(HistoryEntry("https://news.example.org/", "Morning news", "news.example.org", Instant.now()))
        compose.setContent {
            PreviewTheme { BrowserScreen(BrowserUiState(bookmarks = marks), BrowserActions(onRemoveBookmark = { removed = it })) { Box(it) } }
        }
        compose.onNodeWithText("Bookmarks").assertExists()
        compose.onNodeWithText("Morning news").assertExists()
        compose.onNodeWithContentDescription("Options for Morning news").performClick()
        compose.onNodeWithText("Remove bookmark").performClick()
        assertEquals("https://news.example.org/", removed)
    }

    @Test
    fun aFolderOpensAndABookmarkGoesIntoANewOne() {
        val marks = listOf(
            HistoryEntry("https://news.example.org/", "Morning news", "news.example.org", Instant.now()),
            HistoryEntry("https://iso.example.org/", "Images", "iso.example.org", Instant.now(), folder = "Work"),
        )
        var moved: Pair<String, String?>? = null
        compose.setContent {
            PreviewTheme { BrowserScreen(BrowserUiState(bookmarks = marks), BrowserActions(onMoveBookmark = { url, to -> moved = url to to })) { Box(it) } }
        }
        compose.onNodeWithText("Images").assertDoesNotExist()
        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("Images").assertExists()
        compose.onNodeWithContentDescription("Options for Morning news").performClick()
        compose.onNodeWithText("Move to folder").performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Papers")
        compose.onNodeWithText("Move").performClick()
        assertEquals("https://news.example.org/" to "Papers", moved)
    }

    @Test
    fun theMenuBookmarksFindsAndAsksForTheDesktopSite() {
        var bookmarked = 0
        var desktop = 0
        val found = mutableListOf<String>()
        var state by mutableStateOf(BrowserUiState(url = "https://example.com/page"))
        compose.setContent {
            PreviewTheme {
                BrowserScreen(state, BrowserActions(onToggleBookmark = { bookmarked++ }, onToggleDesktop = { desktop++ }, onFind = { found += it })) { Box(it) }
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithContentDescription("Add bookmark").performClick()
        assertEquals(1, bookmarked)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Desktop site").performClick()
        assertEquals(1, desktop)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Find in page").performClick()
        compose.onNodeWithText("Find in page").performTextInput("cat")
        compose.waitForIdle()
        assertEquals("cat", found.last())
        compose.runOnUiThread { state = state.copy(findMatch = 2 to 7) }
        compose.onNodeWithText("2/7").assertExists()
    }

    private val film = PageVideo(listOf(VideoSource("https://cdn.example.com/film.mp4", "https://example.com/page")), "The film")
    private val clip = PageVideo(listOf(VideoSource("https://cdn.example.com/clip.mp4", "https://example.com/page")), "The clip")

    @Test
    fun typingOverAPageOffersPlacesAndSendsNothingBefore() {
        var submitted: String? = null
        var opened: String? = null
        val visited = listOf(HistoryEntry("https://mirror.example.org/", "Mirror downloads", "mirror.example.org", Instant.now()))
        compose.setContent {
            PreviewTheme { BrowserScreen(BrowserUiState(url = "https://example.com/page", history = visited), BrowserActions(onSubmit = { submitted = it }, onOpenHistory = { opened = it })) { Box(it) } }
        }
        compose.onNodeWithTag("addressSuggestions").assertDoesNotExist()
        val box = compose.onNodeWithContentDescription("Search or type a link")
        box.performClick()
        compose.onNodeWithTag("addressSuggestions").assertExists()
        box.performTextInput("mirror")
        compose.onNodeWithText("Search with DuckDuckGo").assertExists()
        assertEquals(null, submitted)
        compose.onNodeWithText("Mirror downloads").performClick()
        assertEquals("https://mirror.example.org/", opened)
        assertEquals(null, submitted)
        compose.waitForIdle()
        compose.onNodeWithTag("addressSuggestions").assertDoesNotExist()
        box.performClick()
        box.performTextInput("mirror")
        compose.onNodeWithText("Search with DuckDuckGo").performClick()
        assertEquals("mirror", submitted)
    }

    @Test
    fun theMenuLeadsToTheVideosAndSeveralStartTogether() {
        var state by mutableStateOf(BrowserUiState(url = "https://example.com/page", videos = listOf(film, clip)))
        var started = 0
        compose.setContent {
            PreviewTheme {
                BrowserScreen(
                    state,
                    BrowserActions(onShowVideos = { state = state.copy(videosShown = it) }, onSelectVideos = { state = state.copy(selection = it) }, onStartVideos = { started = state.selection!!.ids.size }),
                ) { Box(it) }
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Videos on this page").performClick()
        compose.onNodeWithText("Select several").performClick()
        compose.onNodeWithText("The film").performClick()
        compose.onNodeWithText("Download 1").assertExists()
        compose.onNodeWithText("Select all").performClick()
        compose.onNodeWithText("Download 2").performClick()
        assertEquals(2, started)
    }

    @Test
    fun aVideoThatCannotBeSavedSaysWhy() {
        val fab = NavFabState()
        var pasted = 0
        var state by mutableStateOf(BrowserUiState(url = "https://example.com/page", refused = StreamRefusal.LIVE))
        fab.newDownload = { pasted++ }
        compose.setContent {
            CompositionLocalProvider(LocalNavFab provides fab) {
                PreviewTheme { BrowserScreen(state, BrowserActions(onVideoButton = { state = state.copy(refusedShown = true) }, onShowRefused = { state = state.copy(refusedShown = it) })) { Box(it) } }
            }
        }
        compose.waitForIdle()
        assertEquals(true, fab.action?.alert)
        compose.runOnUiThread { fab.action!!.onClick() }
        compose.onNodeWithText("Look again").assertExists()
        compose.onNodeWithText("Paste a link").performClick()
        assertEquals(1, pasted)
        compose.onNodeWithText("Look again").assertDoesNotExist()
    }
}
