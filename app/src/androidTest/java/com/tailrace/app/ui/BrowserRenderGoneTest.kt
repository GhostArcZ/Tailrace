package com.tailrace.app.ui

import android.os.Build
import android.os.Process
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.ui.browser.BrowserViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * The page's renderer can go away (a crash, or the system ending it for memory while another tab
 * is shown). Unhandled, the WebView takes the app down with it, and every download with the app.
 * Here the renderer is really ended, and the app has to live on with a new WebView.
 */
class BrowserRenderGoneTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var model: BrowserViewModel? = null
    private val pid = Process.myPid()

    private fun newModel(saved: SavedStateHandle = SavedStateHandle()): BrowserViewModel =
        BrowserViewModel(
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext,
            saved,
            FakeBrowserHistory(),
            com.tailrace.app.engine.stream.StreamLoader(okhttp3.OkHttpClient()),
            FakeLinkProber(),
            FakeBookmarks(),
            testAdBlocker(),
            testSettings(InstrumentationRegistry.getInstrumentation().targetContext),
            com.tailrace.app.engine.torrent.TorrentFileFetcher(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext, okhttp3.OkHttpClient(), com.tailrace.app.data.network.ProxyRouting()),
            com.tailrace.app.data.network.BrowserRelay(),
            com.tailrace.app.data.network.ProxyRouting(),
            com.tailrace.app.engine.android.PrivateBrowsing(),
            FakeDownloadRepository(),
            com.tailrace.app.data.repository.PickedVideos(),
            com.tailrace.app.data.network.PagePictures(okhttp3.OkHttpClient()),
            com.tailrace.app.data.network.HttpPageReader(okhttp3.OkHttpClient()),
            com.tailrace.app.ui.newdownload.SeveralVideos(FakeLinkProber(), FakeDownloadRepository(), testSettings(InstrumentationRegistry.getInstrumentation().targetContext)),
            com.tailrace.app.engine.http.KeptPageData(null),
        ).also { model = it }

    @After
    fun clear() {
        compose.runOnUiThread { model?.let { it::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(it) } }
    }

    /** Loads a page in [view] and waits until it has a renderer. */
    private fun loadAndWaitForRenderer(view: WebView) {
        compose.runOnUiThread { view.loadDataWithBaseURL("https://example.com/", "<p>page</p>", "text/html", "utf-8", null) }
        compose.waitUntil(10_000) {
            var has = false
            compose.runOnUiThread { has = view.webViewRenderProcess != null && view.progress == 100 }
            has
        }
    }

    private fun terminate(view: WebView) = compose.runOnUiThread { assertTrue(view.webViewRenderProcess!!.terminate()) }

    @Test
    fun aHeldPageWhoseRendererGoesIsBuiltAgainWhenTheTabComesBack() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val saved = SavedStateHandle()
        val vm = newModel(saved)
        lateinit var view: WebView
        val screen = Any()
        compose.runOnUiThread {
            vm.pageShown("https://example.com/")
            view = vm.attachWebView(compose.activity, screen).view
        }
        loadAndWaitForRenderer(view)
        // Another tab: the page is held, with no screen.
        compose.runOnUiThread { vm.releaseWebView(view, screen) }
        terminate(view)
        // The tab comes back: a new WebView, which loads the page's address.
        compose.waitUntil(10_000) {
            var replaced = false
            compose.runOnUiThread { replaced = vm.attachWebView(compose.activity, Any()).fresh }
            replaced
        }
        assertEquals("https://example.com/", vm.openUrl)
        assertEquals("the app lived on", pid, Process.myPid())
    }

    @Test
    fun aShownPageWhoseRendererGoesIsDroppedAndTheScreenGetsANewOne() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val vm = newModel()
        lateinit var view: WebView
        var reload: Boolean? = null
        val screen = Any()
        compose.runOnUiThread {
            vm.pageShown("https://example.com/")
            view = vm.attachWebView(compose.activity, screen).view
            // On screen, as the Browser tab shows it, with the screen's client.
            compose.activity.setContentView(FrameLayout(compose.activity).apply { addView(view) })
            view.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    reload = vm.renderGone(view)
                    return true
                }
            }
        }
        loadAndWaitForRenderer(view)
        terminate(view)
        compose.waitUntil(10_000) { reload != null }
        assertEquals(true, reload)
        compose.runOnUiThread {
            // The screen lets go of the dead view: it is destroyed and off the screen.
            vm.releaseWebView(view, screen)
            assertNull(view.parent)
            val next = vm.attachWebView(compose.activity, Any())
            assertNotSame(view, next.view)
            assertTrue(next.fresh)
        }
        assertEquals(pid, Process.myPid())
    }

    @Test
    fun aPageThatLosesItsRendererTwiceInAShortWhileIsClosed() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val vm = newModel()
        val results = mutableListOf<Boolean>()
        repeat(2) {
            lateinit var view: WebView
            compose.runOnUiThread {
                vm.pageShown("https://example.com/")
                view = vm.attachWebView(compose.activity, Any()).view
                view.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        results += vm.renderGone(view)
                        return true
                    }
                }
            }
            loadAndWaitForRenderer(view)
            terminate(view)
            compose.waitUntil(10_000) { results.size == it + 1 }
        }
        assertEquals(listOf(true, false), results)
        assertNull("the site was closed", vm.openUrl)
        assertFalse(results.isEmpty())
    }
}
