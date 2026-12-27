package com.tailrace.app.ui.browser

import com.tailrace.app.R
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.tailrace.app.util.launchAction
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.data.adblock.AdBlocker
import android.webkit.WebResourceResponse
import android.webkit.WebResourceRequest
import android.webkit.ServiceWorkerController
import android.webkit.ServiceWorkerClient
import android.webkit.CookieManager
import com.tailrace.app.data.repository.historyKey
import com.tailrace.app.di.BrowserProxy
import com.tailrace.app.data.repository.BookmarksRepository
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.repository.BrowserHistoryRepository
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.PickedVideos
import com.tailrace.app.data.network.HttpPageReader
import com.tailrace.app.data.network.PagePictures
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.android.PrivateBrowsing
import com.tailrace.app.domain.model.HistoryEntry
import com.tailrace.app.domain.model.PAGE_MADE_LINK
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.engine.stream.StreamLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.combine
import java.time.Instant
import com.tailrace.app.ui.newdownload.SeveralVideos
import com.tailrace.app.ui.newdownload.DownloadNames
import com.tailrace.app.domain.model.DuplicateCheck
import javax.inject.Inject

/** A WebView handed to a screen, and whether it is new (nothing loaded in it yet). */
class AttachedWebView(val view: WebView, val fresh: Boolean)

/** A closed tab, for bringing it back: its address, where it was, and its page while that is kept. */
class ClosedTab internal constructor(
    val url: String,
    val title: String?,
    internal val openerId: Long?,
    internal val index: Int,
    internal val desktop: Boolean,
    internal var page: Bundle?,
    /** It was the one on screen. */
    internal val shown: Boolean,
)

/**
 * What the Browser keeps while its screen is gone (another main tab): the open tabs, each page in
 * its WebView, so coming back neither reloads them nor loses the way back. The screen shows one
 * tab at a time ([current]); null is the start screen (the new-tab page).
 *
 * A WebView is built on the **activity** and never on the application context: autofill (a
 * password manager's suggestions, its unlock step, the save prompt) is wired to the context the
 * WebView is made with. On the application's, Android has to guess which activity it belongs to
 * and results meant for it go astray, so passwords no longer filled in. The price: a WebView
 * belongs to one activity, so when that is destroyed (rotation, folding, a theme change) every
 * tab's page is saved, its WebView dropped, and the tab builds a new one from the saved state
 * when it is shown again.
 *
 * Calls that are about one WebView find its tab by the view, never by which tab is shown: a screen
 * lets go of a tab's view after the next tab's has been attached, and a held view reports its
 * renderer going away while another tab is shown.
 */
@HiltViewModel
class BrowserViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val saved: SavedStateHandle,
    private val history: BrowserHistoryRepository,
    @param:BrowserProxy private val streams: StreamLoader,
    @param:BrowserProxy private val prober: LinkProber,
    private val bookmarkStore: BookmarksRepository,
    /** The ad blocker: the Browser's requests to the hosts its server lists are answered with nothing. */
    val adBlocker: AdBlocker,
    private val settings: SettingsRepository,
    private val torrentFiles: com.tailrace.app.engine.torrent.TorrentFileFetcher,
    private val relay: com.tailrace.app.data.network.BrowserRelay,
    private val routing: com.tailrace.app.data.network.ProxyRouting,
    private val privateBrowsing: PrivateBrowsing,
    private val downloads: DownloadRepository,
    private val picked: PickedVideos,
    private val pictures: PagePictures,
    private val reader: HttpPageReader,
    private val several: SeveralVideos,
    private val kept: com.tailrace.app.engine.http.KeptPageData,
) : ViewModel() {

    /** Whether private tabs can be opened here (see [PrivateBrowsing.supported]). */
    val privateTabs: Boolean get() = privateBrowsing.supported

    /** WebView proxy override readiness & revision so initial loads wait and proxy switches reload tabs. */
    val browserProxyApplied: StateFlow<com.tailrace.app.data.network.BrowserProxyState> = routing.browserProxyApplied

    /** Tracks (view, host) pairs that already tried proxy auth on the current page load to prevent 407 loops. */
    private val proxyAuthTried = java.util.WeakHashMap<WebView, MutableSet<String>>()

    /** Resets the 407 retry guard when a view starts a fresh navigation or is held. */
    fun clearProxyAuthAttempt(view: WebView) {
        synchronized(proxyAuthTried) { proxyAuthTried.remove(view) }
    }

    /**
     * Answers an HTTP 407 challenge for the configured Browser proxy or [BrowserRelay].
     * Returns true if handled (proceeded or cancelled on repeated failure), false if [host] is not
     * the configured proxy (caller may handle site auth or cancel).
     */
    fun handleProxyAuth(view: WebView, handler: android.webkit.HttpAuthHandler, host: String, realm: String?): Boolean {
        val login = proxyLogin(host, realm) ?: return false
        val key = "${host.lowercase()}|${realm.orEmpty()}"
        val firstAttempt = synchronized(proxyAuthTried) {
            proxyAuthTried.getOrPut(view) { HashSet() }.add(key)
        }
        if (!firstAttempt && !handler.useHttpAuthUsernamePassword()) {
            handler.cancel()
            return true
        }
        handler.proceed(login.first, login.second)
        return true
    }

    /**
     * The user name and password for [host] when it is the Browser's local relay asking for its
     * per-process sign-in, null for any other site: all authenticated Browser proxies (HTTP and
     * SOCKS5) go through [BrowserRelay], so upstream credentials never touch `onReceivedHttpAuthRequest`.
     */
    fun proxyLogin(host: String, realm: String?): Pair<String, String>? = relay.loginFor(host, realm)

    /**
     * What [request] gets when the Browser is to use a proxy and this phone's WebView can't: a page
     * that says so, and nothing is sent. Null otherwise. Any thread.
     */
    fun refused(request: WebResourceRequest): WebResourceResponse? {
        if (!routing.browserProxyApplied.value.unsupported) return null
        if (!request.isForMainFrame) return AdBlockPage.blockedPart()
        return AdBlockPage.blockedPage(
            appContext.getString(R.string.browser_proxy_unsupported_title),
            appContext.getString(R.string.browser_proxy_unsupported_body),
        )
    }

    /** Sites shown although their certificate is wrong, those of the private tabs apart. */
    private val badCertificates = MutableStateFlow(emptySet<Pair<String, Boolean>>())
    val certificateExceptions: StateFlow<Set<Pair<String, Boolean>>> = badCertificates.asStateFlow()

    /** The user went on to [host] past the warning; the WebView asks no more for it until it is forgotten. */
    fun acceptCertificate(host: String, private: Boolean) {
        badCertificates.update { it + (host.lowercase() to private) }
    }

    /** Whether the ad blocker is on (Settings, or the page menu). */
    val adBlock: StateFlow<Boolean> = settings.settings.map { it.adBlock }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Search engine used for address-bar queries. */
    val searchEngine: StateFlow<SearchEngine> = settings.settings.map { it.searchEngine }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, SearchEngine.DUCKDUCKGO)

    private val pendingAdsBlocked = AtomicLong(0L)
    private val flushScheduled = AtomicBoolean(false)

    /** True when ad blocking is paused for [pageUrl]'s host. Thread-safe for WebView network threads. */
    fun adsAllowedOn(pageUrl: String?): Boolean {
        val host = pageUrl?.toHttpUrlOrNull()?.host?.lowercase() ?: return false
        return host in adsAllowed.value
    }

    /**
     * Checks whether [requestUrl] should be blocked for a page at [pageUrl], respecting the
     * per-site allowlist and recording blocked requests for Statistics.
     */
    fun shouldBlockAd(requestUrl: String, pageUrl: String?): Boolean {
        if (adsAllowedOn(pageUrl)) return false
        if (!adBlocker.blocks(requestUrl)) return false
        pendingAdsBlocked.incrementAndGet()
        if (flushScheduled.compareAndSet(false, true)) {
            viewModelScope.launch {
                delay(ADS_FLUSH_DELAY_MS)
                flushScheduled.set(false)
                flushAdsBlocked()
            }
        }
        return true
    }

    private suspend fun flushAdsBlocked() {
        val delta = pendingAdsBlocked.getAndSet(0L)
        if (delta > 0L) runCatching { settings.addAdsBlocked(delta) }
    }

    /** Turns the ad blocker on or off, and loads the page again so it shows the change. */
    fun setAdBlock(on: Boolean) {
        adBlocker.configure(on, adBlocker.server)
        viewModelScope.launchAction("turn the ad blocker ${if (on) "on" else "off"}") { settings.setAdBlock(on) }
        shown.value?.view?.let { view ->
            // What the page loaded already sits in the WebView's memory and would be used again
            // without asking: forgotten (in memory only), so the reload goes by the new choice.
            view.clearCache(false)
            view.reload()
        }
    }

    private val open = mutableListOf<BrowserTab>()
    private var nextId = 1L
    private var showCounter = 0L

    private val tabList = MutableStateFlow<List<TabInfo>>(emptyList())

    /** The open tabs, in order, as the tab switcher shows them. */
    val tabs: StateFlow<List<TabInfo>> = tabList

    private val shown = MutableStateFlow<BrowserTab?>(null)

    /** The tab on screen, or null for the start screen. */
    val current: StateFlow<BrowserTab?> = shown

    /** WebViews no tab owns any more (closed, or their renderer gone) while a screen still shows them: destroyed when it lets go. */
    private val doomed = mutableListOf<WebView>()

    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityDestroyed(activity: Activity) {
            open.filter { it.viewActivity === activity }.forEach(::letGoOfView)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    /**
     * What a site's service worker asks for. Those requests never reach a WebView's own client
     * (BrowserRoute's shouldInterceptRequest), so on a site with one, its player's playlists would
     * go unseen. They have no tab of their own: they go to the tab on screen, when it is of the same
     * kind (private or not, whose service workers are apart).
     */
    private inner class ServiceWorkers(private val private: Boolean) : ServiceWorkerClient() {
        override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
            refused(request)?.let { return it }
            val tab = shown.value?.takeIf { it.private == private }
            val pageUrl = request.requestHeaders["Referer"] ?: tab?.url
            if (shouldBlockAd(request.url.toString(), pageUrl)) {
                tab?.adBlocked()
                return AdBlockPage.blockedPart()
            }
            if (tab != null && request.method == "GET") {
                tab.requested(
                    request.url.toString(),
                    request.requestHeaders["Referer"] ?: tab.url,
                    mediaLoad = VideoSources.isMediaLoad(request.requestHeaders),
                )
            }
            return null
        }
    }

    init {
        (appContext as Application).registerActivityLifecycleCallbacks(activityCallbacks)
        // No WebView on the device: no service workers either.
        runCatching { ServiceWorkerController.getInstance().setServiceWorkerClient(ServiceWorkers(private = false)) }
        privateBrowsing.removeLeftovers()
        // After process death the tabs come back as addresses, each loaded again when shown.
        val restored = TabPolicy.restore(saved[URLS_KEY], saved[TITLES_KEY], saved[CURRENT_KEY])
        restored.urls.forEachIndexed { index, url -> open += newTab(url.ifEmpty { null }, restored.titles[index], null) }
        shown.value = open.getOrNull(restored.current)
        publish()
        // A proxy switched on, off, or changed to another server with tabs open. Waits for ProxySync
        // to confirm WebView's proxy override is active before reloading, so the reload never leaks.
        viewModelScope.launch {
            var seenReady = false
            routing.browserProxyApplied.collect { state ->
                if (!state.ready) return@collect
                val subsequentChange = seenReady
                seenReady = true
                open.mapNotNull { it.view as? PageWebView }.forEach { view ->
                    val toggled = view.blockWebRtc(state.proxied) or view.refuseNetwork(state.unsupported)
                    val shouldReload = if (subsequentChange) state.proxied || toggled else state.proxied && view.url != null
                    if (shouldReload) {
                        clearProxyAuthAttempt(view)
                        view.reload()
                    }
                }
            }
        }
    }

    private fun newTab(url: String?, title: String?, openerId: Long?, private: Boolean = false) =
        BrowserTab(nextId++, url, title, openerId, viewModelScope, streams, prober, private, reader, kept, ::publish)

    /** The tabs changed: tell the screen, and save them for after process death. */
    private fun publish() {
        tabList.value = open.map { it.info() }
        // A new tab is kept too (as an empty address), so the tabs come back as they were.
        // A private one is never written down: it goes with the process.
        val kept = open.filter { !it.private && (it.url != null || it.isBlank) }
        saved[URLS_KEY] = ArrayList(TabPolicy.urlsToSave(kept.map { it.url.orEmpty() }))
        saved[TITLES_KEY] = ArrayList(kept.map { TabPolicy.titleToSave(it.title) })
        saved[CURRENT_KEY] = kept.indexOf(shown.value)
    }

    private fun tabOf(view: WebView): BrowserTab? = open.firstOrNull { it.view === view }

    fun tab(id: Long): BrowserTab? = open.firstOrNull { it.id == id }

    /** The WebViews of private tabs that aren't destroyed yet. */
    private val privateViews = HashSet<WebView>()

    /** Takes [view] off whatever shows it and destroys it. */
    private fun destroy(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        if (view in privateViews) view.clearCache(true)
        view.destroy()
        privateViews -= view
        endPrivateIfOver()
    }

    /** Clears what the private tabs kept once the last one is closed and no WebView of theirs is left. */
    private fun endPrivateIfOver() {
        if (privateViews.isEmpty() && open.none { it.private }) {
            privateBrowsing.end()
            badCertificates.update { all -> all.filterNotTo(HashSet()) { it.second } }
        }
    }

    /** A WebView for [tab], with the hook that reports the playlists its page's player reads (see [StreamHook]). */
    private fun newView(activity: Activity, tab: BrowserTab): WebView = BrowserWebView.create(
        activity,
        cookies = { if (tab.private) checkNotNull(privateBrowsing.cookies) else CookieManager.getInstance() },
        first = { view ->
            if (tab.private) {
                tab.privateSession = privateBrowsing.use(view, ServiceWorkers(private = true))
                view.private = true
                privateViews += view
            }
        },
    ).also { view ->
        // Decided before anything loads in it, also for a tab restored as the app starts.
        (view as? PageWebView)?.blockWebRtc(routing.browserProxied())
        (view as? PageWebView)?.refuseNetwork(routing.browserProxyApplied.value.unsupported)
        tab.files.install(view)
        StreamHook.install(view) { report -> tab.reported(report.copy(page = report.page ?: tab.url)) }
    }

    /** The page on screen, or null on the start screen. Survives process death, where the WebView doesn't. */
    val openUrl: String? get() = shown.value?.url

    /**
     * Opens [url] in a new tab (null: a page's new window, which its opener fills), after the tab it
     * was opened from. [select] shows it; otherwise it waits as an address until it is first shown.
     * What a private tab opens is private too.
     */
    fun openTab(url: String?, select: Boolean, opener: BrowserTab? = null, private: Boolean = opener?.private == true): BrowserTab {
        val tab = newTab(url, null, opener?.id, private && privateTabs)
        open.add(TabPolicy.insertAt(open.map { TabPolicy.Entry(it.id, it.openerId) }, opener?.id), tab)
        if (select) select(tab) else publish()
        return tab
    }

    /**
     * A page asked for a new window (a link with `target="_blank"`, `window.open` on a tap): a new
     * tab with its WebView made now, for the page to fill (the window keeps its opener, so a sign-in
     * window can answer the page that opened it). It is shown by the caller.
     */
    fun openWindow(activity: Activity, opener: BrowserTab?): BrowserTab {
        val tab = openTab(null, select = false, opener = opener)
        val view = newView(activity, tab)
        tab.view = view
        tab.viewActivity = activity
        tab.lastShown = ++showCounter
        hold(tab, view)
        trimLiveViews(keep = tab.id)
        return tab
    }

    /** Shows [tab] (null: the start screen); a tab closed meanwhile is not shown. */
    fun select(tab: BrowserTab?) {
        if (tab != null && tab !in open) return
        val before = shown.value
        if (before != null && before !== tab) before.pageSnapshot = null
        shown.value = tab
        publish()
    }

    fun select(id: Long) = select(tab(id))

    /** Back to the start screen, the tab kept (Back from a page with no way back). */
    fun showStartScreen() = select(null)

    /** A new, empty tab at the end, shown: the start screen, counted among the tabs (New tab, as in Chrome). */
    fun newTab(private: Boolean = false): BrowserTab = openTab(null, select = true, private = private)

    /**
     * Closes [tab]. A view still on a screen is destroyed when the screen lets go of it; the screen
     * then shows the tab it was opened from, if open, or the start screen ([TabPolicy.afterClosing]).
     * Returns what [reopen] needs to bring it back; null for one there is nothing to bring back of
     * (a new tab, a private one).
     */
    fun closeTab(tab: BrowserTab): ClosedTab? {
        val index = open.indexOf(tab)
        if (index < 0) return null
        val closed = remember(tab, index)
        open.removeAt(index)
        tab.view?.let { view ->
            if (tab.owner != null || view.parent != null) doomed += view else destroy(view)
        }
        tab.view = null
        tab.viewActivity = null
        tab.owner = null
        tab.bundle = null
        tab.close()
        if (!closingAll) forgetOldClosed(MAX_CLOSED)
        if (shown.value === tab) {
            shown.value = TabPolicy.afterClosing(tab.openerId, open.map { it.id })?.let(::tab)
        }
        publish()
        endPrivateIfOver()
        return closed
    }

    fun closeTab(id: Long): ClosedTab? = tab(id)?.let(::closeTab)

    /** The tabs closed, the last one last; in memory only. */
    private val closedTabs = ArrayDeque<ClosedTab>()
    private val closedCount = MutableStateFlow(0)

    private var closingAll = false

    private fun forgetOldClosed(keep: Int) {
        while (closedTabs.size > keep) closedTabs.removeFirst()
        closedCount.value = closedTabs.size
    }

    /** Whether [reopen] has a tab to bring back. */
    val canReopen: StateFlow<Boolean> = closedCount.map { it > 0 }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private fun remember(tab: BrowserTab, index: Int): ClosedTab? {
        val url = tab.url
        if (tab.private || url == null) return null
        val page = tab.bundle ?: tab.view?.let { view -> Bundle().also { view.saveState(it) } }
        val closed = ClosedTab(url, tab.title, tab.openerId, index, tab.desktop, page, shown = shown.value === tab)
        closedTabs += closed
        // A page's saved state can be large: only the last few keep theirs, the others load their address.
        if (closedTabs.size > MAX_CLOSED_PAGES) closedTabs[closedTabs.size - 1 - MAX_CLOSED_PAGES].page = null
        closedCount.value = closedTabs.size
        return closed
    }

    /** Brings back the tab closed last, where it was. Not shown unless [select] says so. */
    fun reopen(select: Boolean): BrowserTab? = closedTabs.lastOrNull()?.let { reopen(listOf(it), select).singleOrNull() }

    /** Brings back [closed] (as [closeTab] gave them), each where it was; those already back are left out. */
    fun reopen(closed: List<ClosedTab>, select: Boolean): List<BrowserTab> {
        // The last one closed first: its place is right once those closed after it are back.
        val back = closed.reversed().filter { closedTabs.remove(it) }.map { entry ->
            val tab = newTab(entry.url, entry.title, entry.openerId?.takeIf { id -> open.any { it.id == id } })
            tab.desktop = entry.desktop
            tab.bundle = entry.page
            open.add(entry.index.coerceAtMost(open.size), tab)
            if (entry.shown && shown.value == null || select) shown.value = tab
            tab
        }
        closedCount.value = closedTabs.size
        publish()
        return back
    }

    /** A page closed its own window (`window.close()`). */
    fun closeTabOf(view: WebView) {
        tabOf(view)?.let(::closeTab)
    }

    /** Closes every tab, or every private one. */
    fun closeAllTabs(onlyPrivate: Boolean = false): List<ClosedTab> {
        // All of them can come back, however many they were.
        closingAll = true
        val closed = open.filter { it.private || !onlyPrivate }.mapNotNull(::closeTab)
        closingAll = false
        forgetOldClosed(maxOf(MAX_CLOSED, closed.size))
        if (!onlyPrivate) shown.value = null
        publish()
        return closed
    }

    /**
     * The WebView of [tab] (the shown one by default, one made for it when there is none) for a
     * screen to show; [token] names the screen. The result is [AttachedWebView.fresh] when nothing
     * is loaded in it: the caller loads the address.
     */
    fun attachWebView(context: Context, token: Any, tab: BrowserTab? = shown.value): AttachedWebView {
        val target = tab?.takeIf { it in open } ?: openTab(null, select = true)
        val activity = context.findActivity()
        // One from another activity can't be used (autofill belongs to the activity it was made on).
        if (target.view != null && target.viewActivity !== activity) letGoOfView(target)
        val existing = target.view
        val view = existing ?: newView(activity, target).also {
            target.view = it
            target.viewActivity = activity
            if (target.desktop) BrowserWebView.applyDesktop(it, true)
        }
        (view.parent as? ViewGroup)?.removeView(view)
        target.owner = token
        target.lastShown = ++showCounter
        // Drawn again (it stays blank until touched otherwise). It runs again when the screen says it has
        // settled (see [setRunning]): resuming a heavy page is work that would stutter the slide in.
        view.post { view.invalidate() }
        val restored = if (existing == null) target.bundle?.let { view.restoreState(it) } else null
        target.bundle = null
        trimLiveViews(keep = target.id)
        return AttachedWebView(view, fresh = existing == null && restored == null)
    }

    /**
     * Lets the page run (timers, animations, drawing) or holds it. A page with a lot going on takes
     * the main thread's time while the Browser slides in or out, so the screen holds it for the slide
     * and lets it run once it is still.
     */
    fun setRunning(view: WebView, running: Boolean) {
        if (running) view.onResume() else view.onPause()
    }

    /** The Browser is on screen, so its pages' timers run. */
    private var timersWanted = true

    /**
     * Pausing a WebView holds its drawing and media, not its scripts: those of every page went on with
     * the app in the background, using the battery. Their timers stop for all WebViews together, so
     * only when the Browser as a whole is out of sight, and not while a page still hands over a file.
     */
    fun runTimers(view: WebView, run: Boolean) {
        timersWanted = run
        if (run || saving.value == null) applyTimers(view)
    }

    private fun applyTimers(view: WebView) {
        if (timersWanted) view.resumeTimers() else view.pauseTimers()
    }

    /** What a held view runs with: keeps proxy auth, ad blocking, address/title, and renderer-gone safety. */
    private inner class HoldingClient(private val tab: BrowserTab) : WebViewClient() {
        /** Between a page's start and its end, its address only settles (see [BrowserTab.addressIs]). */
        private var loading = false

        override fun onReceivedHttpAuthRequest(view: WebView, handler: android.webkit.HttpAuthHandler, host: String, realm: String?) {
            if (!handleProxyAuth(view, handler, host, realm)) super.onReceivedHttpAuthRequest(view, handler, host, realm)
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            refused(request)?.let { return it }
            if (request.isForMainFrame) tab.detector.mainFrameRequested()
            val pageUrl = if (request.isForMainFrame) request.url.toString() else tab.url
            if (shouldBlockAd(request.url.toString(), pageUrl)) {
                tab.adBlocked()
                return AdBlockPage.blockedPart()
            }
            if (request.method == "GET") {
                tab.requested(
                    request.url.toString(),
                    request.requestHeaders["Referer"] ?: tab.url,
                    mediaLoad = VideoSources.isMediaLoad(request.requestHeaders),
                )
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            clearProxyAuthAttempt(view)
            loading = true
            if (view === tab.view) tab.newPage(url)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            loading = false
            if (view === tab.view) tab.pageNavigated(view.url, view.title)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            if (view !== tab.view) return
            tab.addressIs(url, loaded = loading)
            tab.pageNavigated(view.url, view.title)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            renderGone(view)
            return true
        }
    }

    /** Nothing of a screen is called while [view] waits. */
    @SuppressLint("ClickableViewAccessibility") // only takes the screen's touch watcher off
    private fun hold(tab: BrowserTab, view: WebView) {
        clearProxyAuthAttempt(view)
        view.setFindListener(null)
        view.clearMatches()
        view.webViewClient = HoldingClient(tab)
        view.webChromeClient = null
        view.setDownloadListener(null)
        view.setOnLongClickListener(null)
        view.setOnScrollChangeListener(null)
        view.setOnTouchListener(null)
        (view as? PageWebView)?.onTopOverscroll = null
        view.onPause()
    }

    /**
     * [view]'s renderer is gone (it crashed, or the system ended it for memory, which is likely for
     * a page held while another tab is shown; every WebView of the app shares one renderer, so
     * every tab with a WebView hears of it). The view can't be used again: it is dropped, and the
     * tab builds a new one when shown, which loads its address again. False when its tab was
     * closed instead: a second loss of the same tab within a short while.
     */
    fun renderGone(view: WebView): Boolean {
        val tab = tabOf(view)
        if (tab == null) {
            // A view already let go of; nothing else refers to it.
            if (view.parent == null && view !in doomed) destroy(view)
            return false
        }
        tab.view = null
        tab.viewActivity = null
        tab.owner = null
        tab.bundle = null
        tab.pageSnapshot = null
        tab.forgetPage()
        if (view.parent == null) destroy(view) else doomed += view
        // A page that takes its renderer down as it loads would do it again and again: the second
        // time in a short while, the tab is closed instead of loaded once more.
        val now = SystemClock.elapsedRealtime()
        val again = now - tab.lastRenderGone < RENDER_GONE_AGAIN_MS
        tab.lastRenderGone = now
        if (again) closeTab(tab)
        return !again
    }

    /** The screen showing [view] is going away: its tab keeps it for later, or it is destroyed if its tab is gone. */
    fun releaseWebView(view: WebView, token: Any) {
        if (doomed.remove(view)) {
            destroy(view)
            return
        }
        // A view no tab owns and no one is waiting to destroy was destroyed already (its activity went).
        val tab = tabOf(view) ?: return
        if (tab.owner === token) {
            tab.owner = null
            (view.parent as? ViewGroup)?.removeView(view)
            hold(tab, view)
        }
        trimLiveViews(keep = shown.value?.id)
    }

    /** Lets go of the WebViews beyond [TabPolicy.MAX_LIVE_VIEWS], least recently shown first. */
    private fun trimLiveViews(keep: Long?) {
        val live = open.filter { it.view != null }.map { TabPolicy.Live(it.id, it.lastShown, onScreen = it.owner != null) }
        TabPolicy.toLetGo(live, keep).mapNotNull(::tab).forEach(::letGoOfView)
    }

    /** Keeps [tab]'s page as saved state and drops its WebView (its activity is gone, or too many are open). */
    private fun letGoOfView(tab: BrowserTab) {
        val view = tab.view ?: return
        tab.bundle = Bundle().also { view.saveState(it) }
        tab.view = null
        tab.viewActivity = null
        tab.pageSnapshot = null
        tab.forgetPage()
        if (tab.owner != null) {
            // Still on a screen (its activity is being destroyed): the screen lets go of it next.
            doomed += view
            tab.owner = null
        } else {
            destroy(view)
        }
    }

    override fun onCleared() {
        (appContext as Application).unregisterActivityLifecycleCallbacks(activityCallbacks)
        runCatching { ServiceWorkerController.getInstance().setServiceWorkerClient(null) }
        val tabs = open.toList()
        open.clear()
        for (tab in tabs) {
            tab.view?.let(::destroy)
            tab.view = null
            tab.close()
        }
        doomed.toList().forEach(::destroy)
        doomed.clear()
        endPrivateIfOver()
    }

    val historyEntries: StateFlow<List<HistoryEntry>> =
        history.entries.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    /** [url] is to be shown: in the shown tab, or a new one from the start screen. */
    fun pageShown(url: String) {
        val tab = shown.value
        if (tab == null) openTab(url, select = true) else tab.load(url)
    }

    /** Closes the shown tab. */
    fun closePage() {
        shown.value?.let(::closeTab)
    }

    /** A picture the shown page has of a video; null when there is none to be had. */
    suspend fun picture(url: String): ImageBitmap? = pictures.load(url, session(null))

    /** [video] of [tab] was picked: the New download sheet finds there what is known of it. */
    fun pick(tab: BrowserTab, video: PageVideo): BrowserTab.Pick = tab.pick(video).also { picked.put(it.link, it.video) }

    /** Several videos of a tab's list were to start: how many did (at a time set, when [later]), and which ones couldn't. */
    data class StartedVideos(val tab: BrowserTab, val started: Int, val later: Boolean, val left: Set<String>)

    private val startingChannel = Channel<StartedVideos>(Channel.BUFFERED)
    val startedVideos: Flow<StartedVideos> = startingChannel.receiveAsFlow()

    /** The tab whose videos are being checked and added; null when none are. */
    private val startingState = MutableStateFlow<BrowserTab?>(null)
    val startingVideos: StateFlow<BrowserTab?> = startingState

    /** Starts [videos] of [tab] together (see [SeveralVideos]); [startedVideos] says how it went. */
    fun startVideos(tab: BrowserTab, videos: List<PageVideo>, maxHeight: Int?, startAt: Instant?) {
        if (startingState.value != null || videos.isEmpty()) return
        startingState.value = tab
        val picks = videos.map { tab.pick(it).video }
        viewModelScope.launch {
            var started = List(videos.size) { false }
            try {
                started = several.start(picks, maxHeight, startAt)
            } finally {
                startingState.value = null
                startingChannel.trySend(StartedVideos(tab, started.count { it }, startAt != null, videos.filterIndexed { i, _ -> !started[i] }.mapTo(HashSet()) { it.id }))
            }
        }
    }

    /** The quality several videos start with: what the settings ask for, else the best. */
    val startingHeight: StateFlow<Int?> = settings.settings.map { it.videoQuality.maxHeight }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Which of the page's videos are among the downloads already. */
    fun alreadyHere(tab: BrowserTab): Flow<Set<String>> {
        // Only what tells a download from another: they change all the time while they run.
        val here = downloads.downloads.distinctUntilChanged { a, b -> a.size == b.size && a.indices.all { a[it].id == b[it].id && a[it].url == b[it].url && a[it].fileName == b[it].fileName } }
        return combine(here, tab.pageVideos) { all, videos ->
            videos.filter { video ->
                video.sources.any { source ->
                    val session = tab.session(source.referer)
                    val name = PageVideos.title(video, videos.size, null)?.let { DownloadNames.ofTitle(it) }.orEmpty()
                    DuplicateCheck.findVideo(all, source.url, session.referer, name, only = videos.size == 1) != null
                }
            }.mapTo(HashSet()) { it.id }
        }.distinctUntilChanged()
    }

    /** How the shown page asks for things (see [BrowserTab.session]). */
    fun session(referer: String?): BrowserSession =
        shown.value?.session(referer) ?: BrowserSession.of(BrowserWebView.browserUserAgent(""), referer, null)

    /**
     * A `.torrent` file the page links to, fetched as the page would (cookies and all): its local
     * `file://` link for the Add torrent sheet, or null when the link served something else.
     */
    suspend fun fetchTorrent(url: String, session: BrowserSession): String? = torrentFiles.fetch(url, session)

    /** What saving a file needs to know first: the default folder, and whether notifications were explained. Null until read. */
    val startSettings: StateFlow<Pair<String, Boolean>?> = settings.settings
        .map { it.defaultFolder to it.notificationPromptShown }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun markNotificationPromptShown() {
        viewModelScope.launch { settings.setNotificationPromptShown() }
    }

    /** The name of the page's file being saved now, or null. */
    val savingFile: StateFlow<String?> get() = saving
    private val saving = MutableStateFlow<String?>(null)

    /** How a save ended: the file's name, and whether it was saved. Kept until the screen, which may be gone meanwhile, says so. */
    val savedFiles: Flow<Pair<String, Boolean>> get() = saves.receiveAsFlow()
    private val saves = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)

    /**
     * Saves [file], which the page at [page] made, as a finished download called [name]. It goes on
     * when the screen is left: see [savingFile] and [savedFiles].
     */
    fun savePageFile(file: PageFile, name: String, page: String?) {
        viewModelScope.launch {
            saving.value = name
            val saved = try {
                save(file, name, page)
            } finally {
                saving.compareAndSet(name, null)
                if (!timersWanted) open.firstNotNullOfOrNull { it.view }?.let(::applyTimers)
                file.release()
            }
            saves.send(name to saved)
        }
    }

    private suspend fun save(file: PageFile, name: String, page: String?): Boolean {
        val dir = File(appContext.cacheDir, PAGE_FILES)
        val id = java.util.UUID.randomUUID()
        val copy = File(dir, "$id")
        return try {
            withContext(Dispatchers.IO) {
                // Left by an app that was ended while it saved one.
                val old = System.currentTimeMillis() - PAGE_FILE_KEEP_MS
                dir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
                dir.mkdirs()
            }
            file.writeTo(copy)
            val site = page?.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}/" }.orEmpty()
            downloads.addFile(copy, name, file.mimeType, "$PAGE_MADE_LINK$site$id", page, settings.settings.first().defaultFolder)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Tailrace", "Couldn't save a page's file", e)
            false
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { copy.delete() }
        }
    }

    /** Removes every site's cookies, storage and cached files, those of the private tabs too. */
    suspend fun clearAllSiteData() {
        BrowserWebView.clearSiteData(appContext)
        privateBrowsing.clear()
        privateViews.firstOrNull()?.run {
            clearCache(true)
            clearSslPreferences()
        }
        badCertificates.value = emptySet()
    }

    /** [tab]'s page is [url]: noted in the history, unless the tab is private. */
    fun visited(tab: BrowserTab, url: String, title: String?) {
        if (tab.private) return
        // The ad blocker's page for a blocked site is no visit.
        if (adBlocker.knownBlocked(url)) return
        if (!tab.notesVisit(url, title)) return
        viewModelScope.launch { history.record(url, title) }
    }

    fun removeFromHistory(url: String) {
        viewModelScope.launch { history.remove(url) }
    }

    /** Clears the history; the closed tabs that could be brought back are part of it. */
    suspend fun clearHistory() {
        closedTabs.clear()
        closedCount.value = 0
        history.clear()
    }

    /** Clears the cookies and storage of [url]'s site, those of the private tabs when the shown tab is one. */
    fun clearSiteData(url: String) {
        val cookies = privateBrowsing.cookies
        val storage = privateBrowsing.storage
        if (shown.value?.private != true) {
            BrowserWebView.clearSiteData(url)
        } else if (cookies != null && storage != null) {
            BrowserWebView.clearSiteData(url, cookies, storage)
        }
    }

    val bookmarks: StateFlow<List<HistoryEntry>> =
        bookmarkStore.bookmarks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    /** Sites whose new windows are refused. */
    val popupBlocked: StateFlow<Set<String>> =
        bookmarkStore.popupBlocked.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Sites where ad blocking is paused. */
    val adsAllowed: StateFlow<Set<String>> =
        bookmarkStore.adsAllowed.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Bookmarks the page, or takes the bookmark away when it has one. */
    fun toggleBookmark(url: String, title: String?) {
        val key = historyKey(url) ?: return
        viewModelScope.launch {
            if (bookmarks.value.any { it.url == key }) bookmarkStore.remove(key) else bookmarkStore.add(url, title)
        }
    }

    fun removeBookmark(url: String) {
        viewModelScope.launch { bookmarkStore.remove(url) }
    }

    fun moveBookmark(url: String, folder: String?) {
        viewModelScope.launch { bookmarkStore.setFolder(url, folder) }
    }

    fun renameFolder(folder: String, name: String) {
        viewModelScope.launch { bookmarkStore.renameFolder(folder, name) }
    }

    fun removeFolder(folder: String) {
        viewModelScope.launch { bookmarkStore.removeFolder(folder) }
    }

    fun setPopupsBlocked(host: String, blocked: Boolean) {
        viewModelScope.launch { bookmarkStore.setPopupsBlocked(host, blocked) }
    }

    fun setAdsAllowed(host: String, allowed: Boolean) {
        val tab = shown.value
        viewModelScope.launch {
            bookmarkStore.setAdsAllowed(host, allowed)
            // The page asks [adsAllowedOn] for everything it loads: it loads again once that knows.
            withTimeoutOrNull(ADS_CHOICE_WAIT_MS) { adsAllowed.first { (host.lowercase() in it) == allowed } }
            tab?.view?.let { view ->
                view.clearCache(false)
                view.reload()
            }
        }
    }

    /** The shown tab as a desktop browser, or as the phone's again; the page loads again. */
    fun setDesktop(on: Boolean) {
        val tab = shown.value ?: return
        tab.desktop = on
        tab.view?.let { view ->
            BrowserWebView.applyDesktop(view, on)
            view.reload()
        }
        publish()
    }

    private companion object {
        const val URLS_KEY = "tab_urls"
        const val TITLES_KEY = "tab_titles"
        const val CURRENT_KEY = "tab_current"
        /** Closed tabs that can be brought back, and how many of them with their page and its way back. */
        const val MAX_CLOSED = 100
        const val MAX_CLOSED_PAGES = 10
        const val PAGE_FILES = "page-files"
        const val PAGE_FILE_KEEP_MS = 60 * 60 * 1000L
        const val STOP_TIMEOUT_MS = 5_000L
        const val RENDER_GONE_AGAIN_MS = 15_000L
        const val ADS_FLUSH_DELAY_MS = 2_000L
        /** Longest wait for a site's ad choice to be saved before its page loads again. */
        const val ADS_CHOICE_WAIT_MS = 1_000L
    }
}

/** The activity behind a context (a theme or other wrapper may sit in between). */
private fun Context.findActivity(): Activity {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    error("The Browser tab needs an activity")
}
