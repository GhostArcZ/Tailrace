package com.tailrace.app.ui.browser

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.MagnetLinks

/**
 * [tab]'s page: its WebView, taken from the view model and given back when it leaves the screen, with
 * [setUp] giving it the clients that serve this screen. [page] hears of its pulls and its place.
 */
@Composable
internal fun PageView(
    tab: BrowserTab,
    page: PageState,
    viewModel: BrowserViewModel,
    /** Names this screen when it takes the WebView from the view model (and gives it back). */
    screenToken: Any,
    setUp: (WebView) -> Unit,
    /** Something on the page was long-pressed. */
    onPressed: (PressedOnPage) -> Unit,
    /** The page scrolled under the finger: the bars around it follow. */
    onScrolled: (Float) -> Unit,
    onAttached: (WebView) -> Unit,
    onReleased: (WebView) -> Unit,
) {
    val density = LocalDensity.current
    val scrolled by rememberUpdatedState(onScrolled)
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            val attached = viewModel.attachWebView(context, screenToken, tab)
            attached.view.apply {
                setUp(this)
                setFindListener { active, count, done ->
                    if (done) page.findMatch = (if (count == 0) 0 else active + 1) to count
                }
                followTouches(page, with(density) { PULL_THRESHOLD.toPx() }) { scrolled(it) }
                setOnLongClickListener { pressed(onPressed) }
                // A page already in the WebView is just shown again; a new one loads once the proxy is known to work.
                if (attached.fresh) viewModel.load(tab, this)
                onAttached(this)
                page.settle(this)
                // Another tab's page may be loading, or done.
                page.pull = 0f
                page.loading = progress < 100 && url != null
                page.progress = progress / 100f
            }
        },
        // Kept, page and all, for when the tab comes back, unless the site was closed.
        onRelease = { view ->
            onReleased(view)
            viewModel.releaseWebView(view, screenToken)
        },
    )
}

/**
 * Pulling the page down at its top reloads it (see [PullToRefresh]), and the bars around it follow the
 * finger, also on a page with nothing to scroll (see [PageDrag]). Only watches the touches: the page
 * still gets every one, clicks included.
 */
@SuppressLint("ClickableViewAccessibility")
private fun WebView.followTouches(page: PageState, pullThreshold: Float, onScrolled: (Float) -> Unit) {
    var pullReady = false
    val pullToRefresh = PullToRefresh(
        thresholdPx = pullThreshold,
        onPull = { distance ->
            val ready = distance >= pullThreshold
            if (ready && !pullReady) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            pullReady = ready
            page.pull = distance / pullThreshold
        },
        onRefresh = {
            page.pullRefreshing = true
            reload()
        },
    )
    // The page itself says when a drag went past its top unused: that, and only that, starts a pull.
    (this as? PageWebView)?.onTopOverscroll = { pullToRefresh.onTopOverscroll() }

    var lastTouch = 0L
    val drag = PageDrag(onScrolled)
    setOnTouchListener { v, event ->
        lastTouch = event.eventTime
        drag.onTouch(
            moving = event.actionMasked == MotionEvent.ACTION_MOVE,
            pointerCount = event.pointerCount,
            x = event.rawX,
            y = event.rawY,
            over = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL,
        )
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> pullToRefresh.onDown(event.rawY, event.rawX, pageAtTop = v.scrollY <= 0)
            MotionEvent.ACTION_MOVE -> pullToRefresh.onMove(event.pointerCount, event.rawY, event.rawX)
            MotionEvent.ACTION_UP -> pullToRefresh.onUp()
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> pullToRefresh.cancel()
        }
        false
    }
    // The page's own scrolling counts too, but only soon after a touch (its fling): a page put
    // back in its place, or one that scrolls itself, leaves the bars be.
    setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
        if (SystemClock.uptimeMillis() - lastTouch < FLING_MS) drag.onPageScrolled((oldScrollY - scrollY).toFloat())
    }
}

/** What was long-pressed, for [then]; false when there is nothing to offer for it (text is the page's to select). */
private fun WebView.pressed(then: (PressedOnPage) -> Unit): Boolean {
    val hit = hitTestResult
    return when (hit.type) {
        WebView.HitTestResult.SRC_ANCHOR_TYPE -> pressedLink(hit.extra)?.let { then(PressedOnPage(link = it, image = null)) } != null
        WebView.HitTestResult.IMAGE_TYPE -> pressedImage(hit.extra)?.let { then(PressedOnPage(link = null, image = it)) } != null
        WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
            // The extra is the image; the link around it comes a moment later, when another tab may be shown.
            val image = pressedImage(hit.extra)
            val message = Handler(Looper.getMainLooper()) { reply ->
                val link = pressedLink(reply.data.getString("url"))
                if ((link != null || image != null) && isAttachedToWindow) then(PressedOnPage(link, image))
                true
            }.obtainMessage()
            requestFocusNodeHref(message)
            true
        }
        else -> false
    }
}

/** A long-pressed link the menu can offer: a web page's or a magnet link. */
private fun pressedLink(link: String?): String? = link?.takeIf { Links.normalize(it) != null || MagnetLinks.isMagnet(it) }

/** A long-pressed image the menu can offer: one with a web address (not one inside the page). */
private fun pressedImage(image: String?): String? = image?.takeIf { Links.normalize(it) != null }

/** How far the indicator has to be pulled (the finger travels twice as far) to reload on letting go. */
private val PULL_THRESHOLD = 72.dp

/** How long after the last touch a scroll still counts as the user's (a fling carries on). */
private const val FLING_MS = 1_500L
