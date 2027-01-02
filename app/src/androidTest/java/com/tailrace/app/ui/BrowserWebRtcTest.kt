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
    private val screen = Any()
    private var shown: WebView? = null
    private lateinit var server: ServerSocket
    private var baseUrl: String = ""
    private val pages = java.util.concurrent.ConcurrentHashMap<String, String>()

    @Before
    fun startServer() {
        server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        baseUrl = "http://127.0.0.1:${server.localPort}"
        thread(isDaemon = true, name = "rtc-test-http") {
            fun response(path: String): ByteArray {
                val body = pages[path] ?: "<!doctype html><html><body><p>rtc</p></body></html>"
                return ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${body.toByteArray().size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n" + body).toByteArray()
            }
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    client.use { s ->
                        s.soTimeout = 2_000
                        val reader = s.getInputStream().bufferedReader()
                        val path = reader.readLine().orEmpty().split(' ').getOrElse(1) { "/" }
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        s.getOutputStream().write(response(path))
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
        closePage()
    }

    /** Every page opened has to be closed: one left behind takes the app down when a later test ends its renderer. */
    private fun closePage() = compose.runOnUiThread {
        shown?.let { view -> model?.releaseWebView(view, screen) }
        model?.let { it::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(it) }
        shown = null
        model = null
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

    private fun evalRtc(view: WebView): String = eval(view, "typeof window.RTCPeerConnection + ',' + typeof window.webkitRTCPeerConnection")

    private fun eval(view: WebView, script: String): String {
        var result: String? = null
        compose.waitUntil(5_000) {
            compose.runOnUiThread {
                view.evaluateJavascript(script) {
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
            view = vm.attachWebView(compose.activity, screen).view.also { shown = it }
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

    /** [script]'s answer, run as its own by a page with WebRTC blocked. */
    private fun evalBlocked(script: String): String =
        eval(blockedView(), "(function () { try { $script } catch (e) { return String(e); } })()")

    /** A page with WebRTC blocked. */
    private fun blockedView(): WebView {
        closePage()
        val routing = ProxyRouting()
        // Blocked from the start, as long as the setting isn't known.
        routing.expectSettings()
        val vm = newModel(routing)
        lateinit var view: WebView
        compose.runOnUiThread {
            vm.openTab("$baseUrl/page", select = true)
            view = vm.attachWebView(compose.activity, screen).view.also { shown = it }
        }
        assertEquals("undefined,undefined", loadAndEvalRtc(view, "/page"))
        return view
    }

    @Test
    fun aPageCanPutItsOwnFunctionsInPlace() {
        assertEquals("own,own,own", evalBlocked("""
            (0, eval)("function open() { return 'own'; }");
            var a = open();
            (0, eval)("'use strict'; window.open = function () { return 'own'; }; Node.prototype.appendChild = function () { return 'own'; };");
            return [a, window.open(), document.body.appendChild(null)].join();
        """))
    }

    private val newFrame = "var f = document.createElement('iframe'); document.body.appendChild(f);"

    @Test
    fun aNewFrameHasNoWebRtc() {
        assertEquals("undefined", evalBlocked("$newFrame return typeof window[0].RTCPeerConnection;"))
    }

    @Test
    fun aFrameHasNoWebRtcAsItLoads() {
        val asItLoads = "var got = 'nothing', f = document.createElement('iframe'); f.onload = function () { got = typeof window[0].RTCPeerConnection; };"
        assertEquals("undefined", evalBlocked("$asItLoads document.body.appendChild(f); return got;"))
        val said = "window.got = typeof window[0].RTCPeerConnection"
        assertEquals("undefined", evalBlocked("""document.body.innerHTML = '<iframe onload="$said"></iframe>'; return window.got;"""))
        assertEquals("undefined", evalBlocked("""document.write('<iframe onload="$said"></iframe>'); return window.got;"""))
    }

    @Test
    fun aPageThatHidesHowManyFramesItHasGetsNoWebRtc() {
        assertEquals("undefined", evalBlocked("window.length = 0; $newFrame return typeof window[0].RTCPeerConnection;"))
    }

    @Test
    fun aPageThatChangesWhatTheScriptUsesGetsNoWebRtcFromAFrameInAFrame() {
        val inner = "var w = window[0], g = w.document.createElement('iframe'); w.document.body.appendChild(g); return typeof w[0].RTCPeerConnection;"
        assertEquals("a list's own functions", "undefined", evalBlocked("Array.prototype.forEach = function () {}; $newFrame $inner"))
        assertEquals("what every object inherits", "undefined", evalBlocked("Object.prototype.get = function () {}; $newFrame $inner"))
    }

    @Test
    fun oneFramesFunctionsUsedOnAnotherGiveNoWebRtc() {
        val inFrame = "var w = window[0], g = w.document.createElement('iframe');"
        assertEquals(
            "the page's on what is in its frame", "undefined",
            evalBlocked("$newFrame $inFrame Node.prototype.appendChild.call(w.document.body, g); return typeof w[0].RTCPeerConnection;"),
        )
        assertEquals(
            "the frame's on what is in the page", "undefined",
            evalBlocked("$newFrame var g = document.createElement('iframe'); window[0].Node.prototype.appendChild.call(document.body, g); return typeof window[1].RTCPeerConnection;"),
        )
    }

    @Test
    fun aPageInAnotherSitesFrameGetsNoWebRtcFromItsOwn() {
        val other = baseUrl.replace("127.0.0.1", "localhost")
        pages["/middle"] = "<!doctype html><body><iframe src='$baseUrl/inner'></iframe>"
        pages["/inner"] = "<!doctype html><body><script>$newFrame top.postMessage(typeof window[0].RTCPeerConnection + '', '*');</script>"
        val view = blockedView()
        compose.runOnUiThread {
            view.evaluateJavascript("window.addEventListener('message', function (e) { document.title = 'got ' + e.data; }); var o = document.createElement('iframe'); o.src = '$other/middle'; document.body.appendChild(o);", null)
        }
        compose.waitUntil(15_000) { eval(view, "document.title").startsWith("got ") }
        assertEquals("got undefined", eval(view, "document.title"))
    }

    @Test
    fun aFramesDocumentLeadsToNoWebRtc() {
        assertEquals("undefined", evalBlocked("Object.defineProperty(Node.prototype, 'nodeType', { get: function () { return 1; } }); $newFrame return typeof f.contentDocument.defaultView.RTCPeerConnection;"))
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
            view = vm.attachWebView(compose.activity, screen).view.also { shown = it }
            elapsedMs = (System.nanoTime() - started) / 1_000_000
        }
        assertTrue("attachWebView took ${elapsedMs}ms while settings were pending", elapsedMs < 1_500)
        assertEquals("undefined,undefined", loadAndEvalRtc(view, "/cold"))
    }
}
