package com.tailrace.app.ui.browser

import android.content.res.Resources
import android.os.SystemClock
import android.webkit.WebView
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tailrace.app.R
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.ui.components.Haptics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

/** What [tab]'s round button does with the videos of its page: finds them, says why one can't be saved, downloads the one that is meant, or lists them. */
@Stable
internal class PageVideoButton(
    val tab: BrowserTab?,
    private val viewModel: BrowserViewModel,
    /** The WebView on screen. */
    private val view: () -> WebView?,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
    private val resources: () -> Resources,
    private val haptics: Haptics,
    private val onDownload: (String, BrowserSession) -> Unit,
    listShown: MutableState<Boolean>,
    refusedShown: MutableState<Boolean>,
    ticked: MutableState<VideoSelection?>,
) {
    /** The list of the page's videos is open. */
    var listShown by listShown

    /** The sheet on why the video can't be saved is open. */
    var refusedShown by refusedShown

    /** Several of the list's videos, ticked to start together. */
    var ticked by ticked

    /** A video is being read, and that takes a moment: pages name small files all the time, and a ring flashing for each says nothing. */
    var checking by mutableStateOf(false)

    /** The page is being looked at again because the button asked for it. */
    var looking by mutableStateOf(false)
        private set
    private var lookingSince = 0L

    /** It was pressed meanwhile, or the page is looked at again: it goes on once the reading is done. */
    var awaited by mutableStateOf(false)
        private set

    /** The page is being asked which video it is on: a second press meanwhile is the same press. */
    private var finding = false

    private val pace = ScanPace()

    /** Reads the page's videos, title and what its player shows; [then] runs once that is known (or at once with no page). */
    fun scan(answerWithinMs: Long = SCAN_ANSWER_MS, then: () -> Unit = {}) {
        val view = view()
        // Only the tab whose page this is hears what it said.
        val tab = tab?.takeIf { view != null && it.view === view }
        if (view == null || tab == null) return then()
        // A page too busy to answer (or one that never does) still lets the button work, a moment later.
        var done = false
        val once = { if (!done) { done = true; then() } }
        view.postDelayed(once, answerWithinMs)
        view.evaluateJavascript(VideoSources.SCAN_SCRIPT) { raw ->
            val scan = VideoSources.readScan(raw)
            pace.heard(scan)
            tab.videoTitleFound(scan.title)
            tab.detector.fromScan(scan, tab.url)
            tab.videoShown(scan)
            once()
        }
    }

    /** Looks through the page now and then, while it is on screen. */
    suspend fun watch(): Nothing {
        while (true) {
            scan()
            withTimeoutOrNull(pace.waitMs) { (tab ?: awaitCancellation()).news.receive() } ?: continue
            pace.again()
            // The page's scripts have a moment first; and one full of news isn't looked through without a pause.
            delay(NEWS_MS)
        }
    }

    /** The New download sheet for [video], with what was found out about it. */
    fun download(video: PageVideo) {
        val pick = viewModel.pick(tab ?: return, video)
        onDownload(pick.link, pick.session)
    }

    /** What the button is for: why the video can't be saved, the one that is meant, or the list. False with none. */
    private fun showFound(tab: BrowserTab): Boolean {
        val meant = PageVideos.meant(tab.pageVideos.value, tab.playback.value)
        when {
            tab.refused.value != null -> refusedShown = true
            meant != null -> download(meant)
            tab.pageVideos.value.isNotEmpty() || listShown -> listShown = true
            else -> return false
        }
        return true
    }

    fun pressed() {
        val tab = tab ?: return
        if (tab.pageVideos.value.isEmpty() && tab.refused.value == null) {
            // Still being read: the page is asked meanwhile, and the answer goes on by itself.
            awaited = true
            scan()
        } else if (!finding) {
            finding = true
            // A playlist that couldn't be read before is read again (a one-time token, a bad moment).
            tab.detector.retryFailed()
            // The page is asked what its player is on, briefly: the button shouldn't seem to hang on a busy page.
            scan(BUTTON_ANSWER_MS) {
                finding = false
                if (viewModel.current.value === tab) showFound(tab)
            }
        }
    }

    /** Looks for the page's videos from the start: what was refused or failed is asked about again, and its scripts read again. */
    fun lookAgain() {
        val tab = tab ?: return
        if (looking) return
        looking = true
        lookingSince = SystemClock.uptimeMillis()
        haptics.tick()
        tab.lookAgain()
        view()?.evaluateJavascript(VideoSources.FORGET_SCAN_SCRIPT, null)
        scan { awaited = true }
    }

    /** Goes on with a press that had to wait. */
    suspend fun answer() {
        if (tab != null) {
            withTimeoutOrNull(AWAITED_MS) {
                combine(tab.refreshing, tab.pageVideos, tab.refused) { reading, found, no -> !reading || found.isNotEmpty() || no != null }.first { it }
            }
            // Long enough to be seen doing it.
            if (looking) delay(lookingSince + LOOKING_SHOWN_MS - SystemClock.uptimeMillis())
            looking = false
            // Nothing to save after all: said, and what may help, as players often load their video only once played.
            if (!showFound(tab)) scope.launch { messages.showSnackbar(resources().getString(R.string.browser_no_video_found)) }
        }
        looking = false
        awaited = false
    }

    /** The page is looked at again (what the player is on, videos found only now), then every video is checked again: nothing found before is kept. */
    fun refresh() {
        val tab = tab ?: return
        tab.markRefreshing()
        tab.detector.retryFailed()
        scan { tab.refreshVideos(tab.videos.value) }
    }

    /** Ticks several (null: no more). Starting to: with the quality the settings ask for. */
    fun tick(now: VideoSelection?) {
        ticked = if (now != null && ticked == null) now.copy(maxHeight = viewModel.startingHeight.value) else now
    }

    /** Starts those ticked, at a time or (null) now; [allowed] runs it once the app may save them. */
    fun startTicked(at: Instant?, then: () -> Unit, allowed: (() -> Unit) -> Unit) {
        val tab = tab ?: return
        val chosen = ticked ?: return
        allowed {
            viewModel.startVideos(tab, tab.pageVideos.value.filter { it.id in chosen.ids }, chosen.maxHeight, at)
            then()
        }
    }

    companion object {
        /** How long after something happened on the page it is looked through. */
        private const val NEWS_MS = 300L

        /** How long a video is read before the round button shows it. */
        const val CHECKING_SHOWN_AFTER_MS = 400L

        /** How long a press waits for a video that is still being read. */
        private const val AWAITED_MS = 10_000L

        /** How long the round button turns, at least, when it looks for videos again. */
        private const val LOOKING_SHOWN_MS = 1_000L

        /** How long a refresh of the list waits for the page to say what its player shows. */
        private const val SCAN_ANSWER_MS = 600L

        /** ...and when only the round button was pressed, which needs nothing but which video is playing. */
        private const val BUTTON_ANSWER_MS = 250L

        /** The ticks survive a turned phone; what is starting is the view model's. */
        val TickedSaver = Saver<VideoSelection?, List<String>>(
            save = { it?.let { now -> listOf(now.maxHeight?.toString().orEmpty()) + now.ids } ?: emptyList() },
            restore = { all -> all.firstOrNull()?.let { VideoSelection(ids = all.drop(1).toSet(), maxHeight = it.toIntOrNull()) } },
        )
    }
}

/** Keeps [button] going: what a press waits for, the list and the sheet closing by themselves, and what became of the videos started. */
@Composable
internal fun PageVideoButtonEffects(
    button: PageVideoButton,
    videos: List<PageVideo>,
    refused: Boolean,
    refreshing: Boolean,
    /** The page shown, while it may be asked. */
    running: WebView?,
) {
    val none = videos.isEmpty()
    // Another video now: the sheet doesn't come back by itself with the next one.
    LaunchedEffect(button, refused) { if (!refused) button.refusedShown = false }
    LaunchedEffect(button, refreshing, none) {
        button.checking = false
        if (refreshing && none) {
            delay(PageVideoButton.CHECKING_SHOWN_AFTER_MS)
            button.checking = true
        }
    }
    // The page went to another one, without these videos: the list doesn't come back by itself with the next ones.
    LaunchedEffect(button, button.listShown, none, refreshing) { if (none && !refreshing) button.listShown = false }
    // The list closed: next time it opens as a list.
    LaunchedEffect(button, button.listShown) { if (!button.listShown) button.ticked = null }
    LaunchedEffect(button, button.awaited) { if (button.awaited) button.answer() }
    // The page's own videos, found in its scripts now and then (players add them late). Requests find
    // the rest, as they are made.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(button, running, lifecycle) {
        if (running != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { button.watch() }
    }
}

/** Says how the start of several videos went, and marks in [button]'s list those that couldn't. */
@Composable
internal fun StartedVideosEffect(
    viewModel: BrowserViewModel,
    button: () -> PageVideoButton,
    haptics: Haptics,
    messages: SnackbarHostState,
    resources: () -> Resources,
    onShowDownloads: () -> Unit,
) {
    LaunchedEffect(viewModel) {
        viewModel.startedVideos.collect { (of, started, later, left) ->
            button().takeIf { it.tab === of }?.run {
                // The ones that couldn't start stay ticked, saying so.
                if (left.isEmpty()) listShown = false else ticked = ticked?.copy(ids = left, failed = left)
            }
            if (started == 0) return@collect
            haptics.started()
            launch {
                val result = messages.showSnackbar(
                    message = resources().getQuantityString(if (later) R.plurals.videos_later else R.plurals.batch_started, started, started),
                    actionLabel = resources().getString(R.string.browser_download_view),
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) onShowDownloads()
            }
        }
    }
}

@Composable
internal fun rememberVideoListShown(tabId: Long?): MutableState<Boolean> = rememberSaveable(tabId) { mutableStateOf(false) }

@Composable
internal fun rememberTickedVideos(tabId: Long?): MutableState<VideoSelection?> =
    rememberSaveable(tabId, stateSaver = PageVideoButton.TickedSaver) { mutableStateOf(null) }
