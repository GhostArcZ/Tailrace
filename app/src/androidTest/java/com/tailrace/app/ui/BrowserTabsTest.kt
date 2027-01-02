package com.tailrace.app.ui

import androidx.compose.ui.test.hasContentDescription
import android.os.Build
import android.os.Process
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.browser.BrowserRoute
import com.tailrace.app.ui.browser.BrowserTab
import com.tailrace.app.ui.browser.BrowserViewModel
import com.tailrace.app.ui.browser.TabPolicy
import com.tailrace.app.ui.components.PreviewTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** The Browser's tabs: each keeps its own page and WebView, within limits, and pages can open new ones. */
class BrowserTabsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var model: BrowserViewModel? = null
    private val downloads = FakeDownloadRepository()
    private val history = FakeBrowserHistory()
    private val privateBrowsing = com.tailrace.app.engine.android.PrivateBrowsing()

    private fun newModel(saved: SavedStateHandle = SavedStateHandle()): BrowserViewModel =
        BrowserViewModel(
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext,
            saved,
            history,
            com.tailrace.app.engine.stream.StreamLoader(okhttp3.OkHttpClient()),
            FakeLinkProber(),
            FakeBookmarks(),
            testAdBlocker(),
            testSettings(InstrumentationRegistry.getInstrumentation().targetContext),
            com.tailrace.app.engine.torrent.TorrentFileFetcher(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext, okhttp3.OkHttpClient(), com.tailrace.app.data.network.ProxyRouting()),
            com.tailrace.app.data.network.BrowserRelay(),
            com.tailrace.app.data.network.ProxyRouting(),
            privateBrowsing,
            downloads,
            com.tailrace.app.data.repository.PickedVideos(),
            com.tailrace.app.data.network.PagePictures(okhttp3.OkHttpClient()),
            com.tailrace.app.data.network.HttpPageReader(okhttp3.OkHttpClient()),
            com.tailrace.app.ui.newdownload.SeveralVideos(FakeLinkProber(), downloads, testSettings(InstrumentationRegistry.getInstrumentation().targetContext)),
            com.tailrace.app.engine.http.KeptPageData(null),
        ).also { model = it }

    @After
    fun clear() {
        compose.runOnUiThread { model?.let { it::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(it) } }
    }

    /** Loads a small page in [view] (with an https address, so it has a history entry) and waits for it. */
    private fun loadPage(view: WebView, html: String = "<p>page</p>", url: String = "https://example.com/") {
        // The page says when it has loaded (progress alone may still be the page before's).
        var loaded = false
        compose.runOnUiThread { view.loadDataWithBaseURL(url, html, "text/html", "utf-8", url) }
        compose.waitUntil(60_000) {
            compose.runOnUiThread {
                view.evaluateJavascript("document.readyState == 'complete' && location.href") { loaded = it.trim('"') == url }
            }
            loaded
        }
    }

    @Test
    fun eachTabKeepsItsOwnWebView() {
        val vm = newModel()
        compose.runOnUiThread {
            val first = vm.openTab("https://a.example/", select = true)
            val screen = Any()
            val a = vm.attachWebView(compose.activity, screen)
            vm.releaseWebView(a.view, screen)
            val second = vm.openTab("https://b.example/", select = true)
            val b = vm.attachWebView(compose.activity, screen)
            assertNotSame(a.view, b.view)
            assertTrue(b.fresh)
            vm.releaseWebView(b.view, screen)
            // Back to the first: its own view, page and all.
            vm.select(first)
            val again = vm.attachWebView(compose.activity, screen)
            assertSame(a.view, again.view)
            assertEquals(false, again.fresh)
            assertEquals(listOf(first.id, second.id), vm.tabs.value.map { it.id })
        }
    }

    @Test
    fun closingTheShownTabShowsTheOneItWasOpenedFromAndItsViewGoesWhenTheScreenLetsGo() {
        val vm = newModel()
        compose.runOnUiThread {
            val page = vm.openTab("https://a.example/", select = true)
            val other = vm.openTab("https://c.example/", select = false)
            val link = vm.openTab("https://b.example/", select = true, opener = page)
            // Right after the page it came from.
            assertEquals(listOf(page.id, link.id, other.id), vm.tabs.value.map { it.id })
            val screen = Any()
            val shown = vm.attachWebView(compose.activity, screen).view
            vm.closeTab(link)
            assertSame(page, vm.current.value)
            assertEquals(listOf(page.id, other.id), vm.tabs.value.map { it.id })
            vm.releaseWebView(shown, screen)
            assertNull(shown.parent)
            // A tab opened from the start screen goes back there.
            vm.closeTab(page)
            assertNull(vm.current.value)
            assertNull(vm.openUrl)
        }
    }

    @Test
    fun onlyAFewTabsKeepAWebViewAndTheRestComeBackFromTheirSavedPage() {
        val vm = newModel()
        val opened = mutableListOf<BrowserTab>()
        repeat(TabPolicy.MAX_LIVE_VIEWS + 2) { index ->
            lateinit var view: WebView
            val screen = Any()
            compose.runOnUiThread {
                opened += vm.openTab("https://example.com/$index", select = true)
                view = vm.attachWebView(compose.activity, screen).view
            }
            loadPage(view, url = "https://example.com/$index")
            compose.runOnUiThread { vm.releaseWebView(view, screen) }
        }
        compose.runOnUiThread {
            val live = opened.count { liveView(it) != null }
            assertEquals(TabPolicy.MAX_LIVE_VIEWS, live)
            // The two shown first were let go of, and come back from their saved page.
            assertNull(liveView(opened[0]))
            assertNull(liveView(opened[1]))
            vm.select(opened[0])
            val back = vm.attachWebView(compose.activity, Any())
            assertEquals("restored, not loaded as new", false, back.fresh)
            assertEquals(TabPolicy.MAX_LIVE_VIEWS, opened.count { liveView(it) != null })
        }
    }

    @Test
    fun oneRendererLossReachesEveryTabWithAWebViewAndClosesNone() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val vm = newModel()
        val pid = Process.myPid()
        lateinit var held: WebView
        lateinit var shown: WebView
        var shownGone: Boolean? = null
        val screen = Any()
        compose.runOnUiThread {
            vm.openTab("https://example.com/", select = true)
            held = vm.attachWebView(compose.activity, screen).view
        }
        loadPage(held)
        // Another tab is shown: this one's view is held, with no screen.
        compose.runOnUiThread { vm.releaseWebView(held, screen) }
        compose.runOnUiThread {
            vm.openTab("https://example.com/", select = true)
            shown = vm.attachWebView(compose.activity, Any()).view
            compose.activity.setContentView(FrameLayout(compose.activity).apply { addView(shown) })
            shown.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    shownGone = vm.renderGone(view)
                    return true
                }
            }
        }
        loadPage(shown)
        // One renderer for the app: ending it through either view ends it for both.
        compose.runOnUiThread { assertTrue(shown.webViewRenderProcess!!.terminate()) }
        compose.waitUntil(60_000) { shownGone != null }
        assertEquals(true, shownGone)
        compose.runOnUiThread { assertEquals(2, vm.tabs.value.size) }
        assertEquals(pid, Process.myPid())
    }

    @Test
    fun tabsComeBackAfterProcessDeath() {
        val saved = SavedStateHandle()
        compose.runOnUiThread {
            val vm = newModel(saved)
            vm.openTab("https://a.example/", select = false)
            vm.openTab("https://b.example/", select = true)
        }
        clear()
        compose.runOnUiThread {
            val again = newModel(saved)
            assertEquals(listOf("https://a.example/", "https://b.example/"), again.tabs.value.map { it.url })
            assertEquals("https://b.example/", again.openUrl)
        }
    }

    @Test
    fun aNewTabIsATabOfItsOwnAndWhatIsTypedLoadsInIt() {
        val saved = SavedStateHandle()
        compose.runOnUiThread {
            val vm = newModel(saved)
            vm.openTab("https://a.example/", select = true)
            val fresh = vm.newTab()
            // Counted and shown (the start screen), with no page yet.
            assertEquals(2, vm.tabs.value.size)
            assertSame(fresh, vm.current.value)
            assertTrue(fresh.isBlank)
            assertTrue(vm.tabs.value.last().blank)
            assertNull(vm.openUrl)
            // Another new tab is another tab.
            val another = vm.newTab()
            assertEquals(3, vm.tabs.value.size)
            // What is typed loads in the new tab, not a further one.
            vm.pageShown("https://b.example/")
            assertEquals(3, vm.tabs.value.size)
            assertEquals("https://b.example/", another.url)
            assertEquals(false, another.isBlank)
            assertEquals(true, fresh.isBlank)
        }
        clear()
        compose.runOnUiThread {
            // A new tab comes back after process death as a new tab.
            val again = newModel(saved)
            assertEquals(listOf(false, true, false), again.tabs.value.map { it.blank })
            assertEquals("https://b.example/", again.openUrl)
        }
    }

    private fun liveView(tab: BrowserTab): WebView? = tab.view

    /** The Browser screen itself, on a page given by [html], with this test's model. */
    private fun showBrowser(vm: BrowserViewModel, html: String): WebView {
        compose.runOnUiThread { vm.pageShown("about:blank") }
        compose.setContent { PreviewTheme { BrowserRoute(onDownload = { _, _ -> }, snackbarHostState = SnackbarHostState(), viewModel = vm) } }
        compose.waitForIdle()
        var view: WebView? = null
        compose.runOnUiThread { view = vm.current.value!!.view }
        loadPage(view!!, html)
        return view!!
    }

    /** Taps the middle of the screen (the page, which fills it) with a real touch, which a page counts as the user's. */
    private fun tapPage() {
        compose.onRoot().performTouchInput { click(center) }
    }

    @Test
    fun aLinkOpeningANewWindowOpensANewTabAndBackComesBack() {
        val vm = newModel()
        showBrowser(vm, FULL_LINK.format("""<a href="https://example.com/#two" target="_blank" style="$FILL">open</a>"""))
        val first = vm.current.value!!
        tapPage()
        compose.waitUntil(60_000) { vm.tabs.value.size == 2 && vm.current.value !== first }
        val window = vm.current.value!!
        assertEquals(first.id, window.openerId)
        compose.waitForIdle()
        // No way back in the new tab: Back closes it and shows the page that opened it.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(5_000) { vm.tabs.value.size == 1 }
        assertSame(first, vm.current.value)
    }

    @Test
    fun aWindowThePageOpensAndClosesItselfGoesBackToThePage() {
        val vm = newModel()
        val popup = "<body style=margin:0><button style=width:100vw;height:100vh onclick=window.close()>close</button></body>"
        showBrowser(
            vm,
            FULL_LINK.format("""<button style="$FILL" onclick="var w = window.open('', '_blank'); w.document.write('$popup'); w.document.close()">open</button>"""),
        )
        val first = vm.current.value!!
        tapPage()
        compose.waitUntil(60_000) { vm.tabs.value.size == 2 && vm.current.value !== first }
        val window = vm.current.value!!
        assertEquals(first.id, window.openerId)
        compose.waitUntil(60_000) {
            var ready = false
            compose.runOnUiThread { ready = window.view?.isAttachedToWindow == true && window.view?.progress == 100 }
            ready
        }
        compose.waitForIdle()
        tapPage()
        compose.waitUntil(60_000) { vm.tabs.value.size == 1 }
        assertSame(first, vm.current.value)
    }

    @Test
    fun anAddressTypedInANewTabOpensInItAsAPage() {
        val vm = newModel()
        compose.setContent { PreviewTheme { BrowserRoute(onDownload = { _, _ -> }, snackbarHostState = SnackbarHostState(), viewModel = vm) } }
        compose.waitForIdle()
        // Two new tabs, one after the other, from the start screen.
        compose.runOnUiThread { vm.newTab() }
        compose.waitForIdle()
        lateinit var second: BrowserTab
        compose.runOnUiThread { second = vm.newTab() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("2 tabs open").assertExists()
        val box = compose.onNodeWithContentDescription("Search or type a link")
        box.performClick()
        box.performTextInput("127.0.0.1:9/typed")
        box.performImeAction()
        compose.waitForIdle()
        assertEquals("http://127.0.0.1:9/typed", second.url)
        assertEquals(2, vm.tabs.value.size)
        // The page is shown (its bar loads it again, or stops it), not the start screen.
        compose.onNode(hasContentDescription("Reload page") or hasContentDescription("Stop loading")).assertExists()
    }

    @Test
    fun aPageCannotOpenAWindowWithoutATap() {
        val vm = newModel()
        showBrowser(vm, FULL_LINK.format("""<script>window.open('https://example.com/#popup', '_blank')</script><p>page</p>"""))
        Thread.sleep(1_500)
        compose.runOnUiThread { assertEquals(1, vm.tabs.value.size) }
    }

    /** What [script] gives in [view]'s page. */
    private fun ask(view: WebView, script: String): String {
        var answer: String? = null
        compose.runOnUiThread { view.evaluateJavascript(script) { answer = it } }
        compose.waitUntil(60_000) { answer != null }
        return answer!!.trim('"')
    }

    @Test
    fun aClosedTabComesBackWhereItWas() {
        val vm = newModel()
        compose.runOnUiThread {
            val a = vm.openTab("https://a.example/", select = false)
            val b = vm.openTab("https://b.example/", select = true)
            val c = vm.openTab("https://c.example/", select = false)
            assertEquals(false, vm.canReopen.value)
            vm.closeTab(b)
            val back = vm.reopen(select = true)!!
            assertEquals(listOf("https://a.example/", "https://b.example/", "https://c.example/"), vm.tabs.value.map { it.url })
            assertSame(back, vm.current.value)
            assertNull(vm.reopen(select = true))
            // All of them, in their old order.
            val closed = vm.closeAllTabs()
            assertEquals(3, closed.size)
            assertEquals(emptyList<Long>(), vm.tabs.value.map { it.id })
            vm.reopen(closed, select = false)
            assertEquals(listOf("https://a.example/", "https://b.example/", "https://c.example/"), vm.tabs.value.map { it.url })
            assertTrue(a.id != c.id)
        }
    }

    @Test
    fun turningPrivateBrowsingOffGoesBackToThePageBefore() {
        val vm = newModel()
        assumeTrue("needs a WebView with profiles", vm.privateTabs)
        compose.runOnUiThread {
            val page = vm.openTab("https://a.example/", select = true)
            vm.openTab("https://b.example/", select = false)
            vm.newTab(private = true)
            vm.openTab("https://c.example/", select = true, private = true)
            vm.closeAllTabs(onlyPrivate = true)
            assertEquals(listOf("https://a.example/", "https://b.example/"), vm.tabs.value.map { it.url })
            assertEquals(page.id, vm.current.value?.id)
            // Turned on from the start screen: back there.
            vm.showStartScreen()
            vm.newTab(private = true)
            vm.closeAllTabs(onlyPrivate = true)
            assertNull(vm.current.value)
        }
    }

    @Test
    fun privateTabsKeepNothing() {
        val saved = SavedStateHandle()
        val vm = newModel(saved)
        assumeTrue("needs a WebView with profiles", vm.privateTabs)
        val screen = Any()
        lateinit var plain: WebView
        lateinit var hidden: WebView
        compose.runOnUiThread {
            vm.openTab("https://example.com/", select = true)
            plain = vm.attachWebView(compose.activity, screen).view
        }
        loadPage(plain)
        ask(plain, "document.cookie = 'who=plain; path=/'; localStorage.setItem('who', 'plain'); 1")
        lateinit var tab: BrowserTab
        compose.runOnUiThread {
            vm.releaseWebView(plain, screen)
            tab = vm.openTab("https://example.com/", select = true, private = true)
            hidden = vm.attachWebView(compose.activity, screen).view
        }
        loadPage(hidden)
        // Neither sees what the other keeps.
        assertEquals("null", ask(hidden, "document.cookie.match(/who=plain/) || localStorage.getItem('who')"))
        ask(hidden, "document.cookie = 'who=hidden; path=/'; localStorage.setItem('who', 'hidden'); 1")
        assertTrue(ask(plain, "document.cookie").contains("who=plain"))
        assertTrue(ask(hidden, "document.cookie").contains("who=hidden"))
        compose.runOnUiThread {
            assertTrue(vm.tabs.value.last().private)
            vm.visited(tab, "https://example.com/secret", "Secret")
            vm.releaseWebView(hidden, screen)
            // Closed: it can't be brought back, and its cookies are gone with it.
            assertNull(vm.closeTab(tab))
            assertEquals(false, vm.canReopen.value)
            assertNull(privateBrowsing.cookies)
            tab = vm.openTab("https://example.com/", select = true, private = true)
            hidden = vm.attachWebView(compose.activity, screen).view
        }
        loadPage(hidden)
        assertEquals("null", ask(hidden, "document.cookie.match(/who=/) || localStorage.getItem('who')"))
        // Not there after the app was ended either.
        clear()
        compose.runOnUiThread { assertEquals(listOf(false), newModel(saved).tabs.value.map { it.private }) }
        assertEquals(emptyList<String>(), kotlinx.coroutines.runBlocking { history.entries.first().map { it.url } })
    }

    @Test
    fun privateTabsHaveCookiesOfTheirOwnUntilTheLastOneCloses() {
        val vm = newModel()
        assumeTrue("needs a WebView with profiles", vm.privateTabs)
        val url = "https://example.com/"
        val plain = android.webkit.CookieManager.getInstance()
        val link = okhttp3.HttpUrl.Builder().scheme("https").host("example.com").build()
        var ended = ""
        compose.runOnUiThread {
            plain.setCookie(url, "who=plain")
            val screen = Any()
            val first = vm.openTab(url, select = true, private = true)
            val view = vm.attachWebView(compose.activity, screen).view
            val session = first.session(url).privateSession!!
            val jar = privateBrowsing.cookies!!
            assertNull(jar.getCookie(url))
            jar.setCookie(url, "who=hidden")
            assertEquals("who=hidden", privateBrowsing.cookieHeader(link, session))
            assertTrue(plain.getCookie(url).contains("who=plain"))
            assertEquals(false, plain.getCookie(url).contains("hidden"))
            downloads.add(download(session))
            vm.releaseWebView(view, screen)
            assertNull(vm.closeTab(first))
            assertNull(privateBrowsing.cookies)
            // The next private tab starts with nothing; a download of the first goes on as it was.
            val second = vm.openTab(url, select = true, private = true)
            vm.attachWebView(compose.activity, screen)
            assertNull(privateBrowsing.cookies!!.getCookie(url))
            assertNull(privateBrowsing.cookieHeader(link, second.session(url).privateSession!!))
            assertEquals("who=hidden", privateBrowsing.cookieHeader(link, session))
            plain.setCookie(url, "who=; Max-Age=0")
            ended = session
        }
        // Once it is done nobody needs them.
        Thread.sleep(500)
        assertEquals("who=hidden", privateBrowsing.cookieHeader(link, ended))
        downloads.replace(PRIVATE_DOWNLOAD) { it.copy(status = DownloadStatus.COMPLETED) }
        compose.waitUntil(5_000) { privateBrowsing.cookieHeader(link, ended) == null }
    }

    /** A private tab opened for nothing but a file closes by itself, while the New download sheet still asks with its cookies. */
    @Test
    fun aPrivateTabsCookiesStayForTheSheetAndWhatItStarts() {
        val vm = newModel()
        assumeTrue("needs a WebView with profiles", vm.privateTabs)
        val url = "https://example.com/"
        val link = okhttp3.HttpUrl.Builder().scheme("https").host("example.com").build()
        var session = ""
        compose.runOnUiThread {
            val screen = Any()
            val tab = vm.openTab(url, select = true, private = true)
            val view = vm.attachWebView(compose.activity, screen).view
            session = tab.session(url).privateSession!!
            privateBrowsing.cookies!!.setCookie(url, "who=hidden")
            assertEquals("who=hidden", privateBrowsing.cookieHeader(link, session))
            privateBrowsing.inSheet.value = session
            vm.releaseWebView(view, screen)
            vm.closeTab(tab)
            assertNull(privateBrowsing.cookies)
        }
        Thread.sleep(500)
        assertEquals("who=hidden", privateBrowsing.cookieHeader(link, session))
        // It started the download, and closed.
        downloads.add(download(session))
        privateBrowsing.inSheet.value = null
        Thread.sleep(500)
        assertEquals("who=hidden", privateBrowsing.cookieHeader(link, session))
        downloads.replace(PRIVATE_DOWNLOAD) { it.copy(status = DownloadStatus.COMPLETED) }
        compose.waitUntil(5_000) { privateBrowsing.cookieHeader(link, session) == null }
    }

    private fun download(session: String) = Download(
        PRIVATE_DOWNLOAD, "https://example.com/f.bin", "f.bin", FileCategory.OTHER, DownloadStatus.DOWNLOADING, 5, 1,
        createdAt = java.time.Instant.EPOCH,
        browserSession = BrowserSession(userAgent = null, referer = null, privateSession = session),
    )

    @Test
    fun aPagesFileIsSavedAsADownload() {
        val vm = newModel()
        compose.runOnUiThread {
            vm.viewModelScope.launch {
                vm.savePageFile(com.tailrace.app.ui.browser.PageFiles().find("data:text/csv,a%2Cb", null)!!, "table.csv", "https://example.com/")
            }
        }
        compose.waitUntil(20_000) { downloads.savedFiles.isNotEmpty() }
        assertEquals("table.csv", downloads.savedFiles.single().first)
        assertEquals("a,b", downloads.savedFiles.single().second.toString(Charsets.UTF_8))
        assertEquals("table.csv" to true, kotlinx.coroutines.runBlocking { vm.savedFiles.first() })
    }

    /** Taps a page whose button runs [script], and saves the file it makes. */
    private fun savedFrom(script: String): Pair<String, ByteArray> {
        val vm = newModel()
        showBrowser(vm, FULL_LINK.format("<button id=b style=\"$FILL\">save</button><script>document.getElementById('b').onclick = function() { $script }</script>"))
        tapPage()
        compose.waitUntil(60_000) { compose.onAllNodesWithText("Save this file?").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(60_000) { downloads.savedFiles.isNotEmpty() }
        return downloads.savedFiles.single()
    }

    @Test
    fun aFileThePageMadeIsSavedEvenWhenItTakesTheLinkBackAtOnce() {
        // More than one piece, with every byte value.
        val (name, bytes) = savedFrom(
            "var d = new Uint8Array(2000003); for (var i = 0; i < d.length; i++) d[i] = i % 251; " +
                "var a = document.createElement('a'); a.href = URL.createObjectURL(new Blob([d], {type: 'application/zip'})); " +
                "a.download = 'My export'; a.click(); URL.revokeObjectURL(a.href);",
        )
        assertEquals("My export.zip", name)
        assertEquals(2_000_003, bytes.size)
        assertTrue(bytes.indices.all { bytes[it] == (it % 251).toByte() })
    }

    @Test
    fun aDataLinkIsSavedUnderItsName() {
        val (name, bytes) = savedFrom(
            "var a = document.createElement('a'); a.href = 'data:text/csv;charset=utf-8,' + encodeURIComponent('a,b\\n1,\u20ac'); " +
                "a.download = 'table.csv'; document.body.appendChild(a); a.click(); a.remove();",
        )
        assertEquals("table.csv", name)
        assertEquals("a,b\n1,\u20ac", bytes.toString(Charsets.UTF_8))
    }

    private companion object {
        const val PRIVATE_DOWNLOAD = 7L
        const val FILL = "display:block;width:100vw;height:100vh;margin:0;border:0"
        const val FULL_LINK = "<html><body style=\"margin:0\">%s</body></html>"
    }
}
