package com.tailrace.app.ui

import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.data.network.BrowserRelay
import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.engine.stream.StreamLoader
import com.tailrace.app.engine.torrent.TorrentFileFetcher
import com.tailrace.app.ui.browser.BrowserViewModel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Verifies WebRTC blocking in the Browser WebView: RTCPeerConnection is available when unproxied,
 * removed and reloaded once ProxySync reports an active browser proxy override, and restored when
 * the proxy is turned off. Also checks cold-start views fail closed without blocking the main thread.
 */
class BrowserWebRtcTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var model: BrowserViewModel? = null
    private lateinit var server: ServerSocket
    private var baseUrl: String = ""

    @Before
    fun startServer() {
        server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        baseUrl = "http://127.0.0.1:${server.localPort}"
        thread(isDaemon = true, name = "rtc-test-http") {
            val body = "<!doctype html><html><body><p>rtc</p></body></html>".toByteArray()
            val response = ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray() + body
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    client.use { s ->
                        s.soTimeout = 2_000
                        val reader = s.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        s.getOutputStream().write(response)
                        s.getOutputStream().flush()
                    }
                }
            }
        }
    }

    private fun newModel(routing: ProxyRouting): BrowserViewModel {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        return BrowserViewModel(
            app,
            SavedStateHandle(),
            FakeBrowserHistory(),
            StreamLoader(OkHttpClient()),
            FakeLinkProber(),
            FakeBookmarks(),
            testAdBlocker(),
            testSettings(InstrumentationRegistry.getInstrumentation().targetContext),
            TorrentFileFetcher(app, OkHttpClient(), routing),
            BrowserRelay(),
            routing,
            com.tailrace.app.engine.android.PrivateBrowsing(),
            FakeDownloadRepository(),
            com.tailrace.app.data.repository.PickedVideos(),
            com.tailrace.app.data.network.PagePictures(okhttp3.OkHttpClient()),
            com.tailrace.app.data.network.HttpPageReader(okhttp3.OkHttpClient()),
            com.tailrace.app.ui.newdownload.SeveralVideos(FakeLinkProber(), FakeDownloadRepository(), testSettings(InstrumentationRegistry.getInstrumentation().targetContext)),
            com.tailrace.app.engine.http.KeptPageData(null),
        ).also { model = it }
    }

    @After
    fun clear() {
        runCatching { server.close() }
        compose.runOnUiThread {
            model?.let { it::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(it) }
        }
    }

    private fun loadAndEvalRtc(view: WebView, path: String): String {
        val target = "$baseUrl$path"
        var ready = false
        compose.runOnUiThread { view.loadUrl(target) }
        compose.waitUntil(10_000) {
            compose.runOnUiThread {
                view.evaluateJavascript("document.readyState === 'complete' && location.href === '$target'") {
                    ready = it == "true"
                }
            }
            ready
        }
        return evalRtc(view)
    }

    private fun evalRtc(view: WebView): String {
        var result: String? = null
        compose.waitUntil(5_000) {
            compose.runOnUiThread {
                view.evaluateJavascript("typeof window.RTCPeerConnection + ',' + typeof window.webkitRTCPeerConnection") {
                    result = it.trim('"')
                }
            }
            result != null
        }
        return result!!
    }

    @Test
    fun webRtcIsBlockedWhenProxyAppliesAndRestoredWhenCleared() {
        val routing = ProxyRouting()
        routing.update(ProxySettings())
        val vm = newModel(routing)
        lateinit var view: WebView
        compose.runOnUiThread {
            vm.openTab("$baseUrl/rtc", select = true)
            view = vm.attachWebView(compose.activity, Any()).view
        }

        // Unproxied: WebRTC constructors are present.
        assertEquals("function,function", loadAndEvalRtc(view, "/rtc"))

        // Proxy override applied: BrowserViewModel installs WebRtcBlock and reloads the page.
        routing.markBrowserProxyApplied(proxied = true)
        compose.waitUntil(10_000) { evalRtc(view) == "undefined,undefined" }
        assertEquals("undefined,undefined", evalRtc(view))

        // Proxy cleared: script is removed and next load restores WebRTC.
        routing.markBrowserProxyApplied(proxied = false)
        compose.waitForIdle()
        assertEquals("function,function", loadAndEvalRtc(view, "/rtc2"))
    }

    @Test
    fun coldStartViewFailsClosedWithoutBlockingMainThread() {
        val routing = ProxyRouting()
        routing.expectSettings()
        val vm = newModel(routing)
        lateinit var view: WebView
        var elapsedMs = 0L
        compose.runOnUiThread {
            val started = System.nanoTime()
            vm.openTab("$baseUrl/cold", select = true)
            view = vm.attachWebView(compose.activity, Any()).view
            elapsedMs = (System.nanoTime() - started) / 1_000_000
        }
        assertTrue("attachWebView took ${elapsedMs}ms while settings were pending", elapsedMs < 1_500)
        assertEquals("undefined,undefined", loadAndEvalRtc(view, "/cold"))
    }
}
