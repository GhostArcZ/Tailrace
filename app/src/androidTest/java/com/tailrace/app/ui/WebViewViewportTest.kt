package com.tailrace.app.ui

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.ui.browser.BrowserWebView
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A page sized with viewport-height units (100vh, 100dvh) must see the real height in the Browser
 * tab. Hosted by Compose without match-parent layout params, the WebView measured zero and sites'
 * modals, such as seedr.cc's login form, collapsed to nothing.
 */
class WebViewViewportTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val page = """<html><body style='margin:0'><script>
        function m(css){var d=document.createElement('div');d.style.cssText='position:fixed;left:0;top:0;width:10px;visibility:hidden;'+css;
        document.body.appendChild(d);var h=d.getBoundingClientRect().height;d.remove();return h}
        document.title='vh='+m('height:100vh')+' dvh='+m('height:100dvh');</script></body></html>"""

    private fun heightsOf(view: WebView): Pair<Double, Double> {
        val done = CountDownLatch(1)
        var title = ""
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView, url: String?) {
                    title = v.title.orEmpty()
                    done.countDown()
                }
            }
            view.loadDataWithBaseURL("https://example.com/", page, "text/html", "utf-8", null)
        }
        assertTrue("page loaded", done.await(20, TimeUnit.SECONDS))
        val (vh, dvh) = Regex("vh=([0-9.]+) dvh=([0-9.]+)").find(title)!!.destructured
        return vh.toDouble() to dvh.toDouble()
    }

    @Test
    fun theBrowserWebViewHostedByComposeKnowsItsViewportHeight() {
        lateinit var view: WebView
        compose.setContent {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { BrowserWebView.create(it).also { v -> view = v } })
        }
        compose.waitForIdle()
        val (vh, dvh) = heightsOf(view)
        assertTrue("100vh was $vh", vh > 100)
        assertTrue("100dvh was $dvh", dvh > 100)
    }
}
