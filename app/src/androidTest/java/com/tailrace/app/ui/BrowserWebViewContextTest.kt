package com.tailrace.app.ui

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.ui.browser.BrowserViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Autofill belongs to the context the WebView was made on. On the application's, Android guesses
 * which activity it is for and a password manager's suggestions no longer fill in. So the kept
 * WebView is built on the activity, survives tab switches, and is rebuilt for a new activity.
 */
class BrowserWebViewContextTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var model: BrowserViewModel? = null

    private fun newModel(): BrowserViewModel =
        BrowserViewModel(
            InstrumentationRegistry.getInstrumentation().targetContext.applicationContext,
            SavedStateHandle(),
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

    @Test
    fun theWebViewIsMadeOnTheActivityNotTheApplication() {
        val vm = newModel()
        compose.runOnUiThread {
            val shown = vm.attachWebView(compose.activity, Any())
            assertSame(compose.activity, shown.view.context)
            assertTrue(shown.fresh)
        }
    }

    @Test
    fun aTabSwitchKeepsTheSameWebView() {
        val vm = newModel()
        compose.runOnUiThread {
            val first = Any()
            val shown = vm.attachWebView(compose.activity, first)
            vm.releaseWebView(shown.view, first)
            val back = vm.attachWebView(compose.activity, Any())
            assertSame(shown.view, back.view)
            assertFalse(back.fresh)
        }
    }

    @Test
    fun aNewActivityGetsANewWebViewOnItsOwnContext() {
        val vm = newModel()
        var old: android.webkit.WebView? = null
        var oldActivity: Activity? = null
        compose.runOnUiThread {
            oldActivity = compose.activity
            old = vm.attachWebView(compose.activity, Any()).view
        }
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.runOnUiThread {
            val shown = vm.attachWebView(compose.activity, Any())
            assertNotSame(oldActivity, compose.activity)
            assertNotSame(old, shown.view)
            assertSame(compose.activity, shown.view.context)
        }
        assertEquals(true, old != null)
    }
}
