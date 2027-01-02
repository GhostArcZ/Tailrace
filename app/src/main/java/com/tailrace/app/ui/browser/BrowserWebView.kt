package com.tailrace.app.ui.browser

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.core.net.toUri
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The page's WebView, which also says when the page was dragged past its top. The engine reports
 * that only when nothing in the page used the drag, so a map, a seek bar or a scrolling panel in
 * the page, which leave the page itself at the top, never count: see [PullToRefresh].
 */
class PageWebView(context: Context) : WebView(context) {
    /** In a private tab the keyboard is asked not to learn what is typed. */
    var private = false

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? =
        super.onCreateInputConnection(outAttrs).also {
            if (private) outAttrs.imeOptions = outAttrs.imeOptions or EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING
        }

    var onTopOverscroll: (() -> Unit)? = null

    private var webRtcBlock: ScriptHandler? = null

    /**
     * Pages loaded from now on have no WebRTC ([block], see [WebRtcBlock]), or have it again.
     * Returns whether that changed; a page already loaded keeps what it has.
     */
    @SuppressLint("RequiresFeature") // a handler exists only where the feature does
    fun blockWebRtc(block: Boolean): Boolean {
        val installed = webRtcBlock
        if (block == (installed != null)) return false
        if (installed != null) {
            installed.remove()
            webRtcBlock = null
            return true
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return false
        webRtcBlock = runCatching { WebViewCompat.addDocumentStartJavaScript(this, WebRtcBlock.SCRIPT, setOf("*")) }.getOrNull()
        return webRtcBlock != null
    }

    /** Whether the Browser may load nothing: it is to use a proxy, and this WebView can't. Returns whether that changed. */
    fun refuseNetwork(refuse: Boolean): Boolean {
        if (settings.blockNetworkLoads == refuse) return false
        settings.blockNetworkLoads = refuse
        return true
    }

    init {
        // Overscroll is reported also by a page with nothing to scroll (a short page, an error page):
        // by default a view only overscrolls when its content scrolls, and there is no pull to reload there.
        overScrollMode = OVER_SCROLL_ALWAYS
    }

    /** Where the view was on the screen when the finger came down. */
    private var touchedAt = 0f

    /**
     * The page moves on the screen while the bars around it hide or come back, often under the finger
     * whose swipe does that. The page is told where the finger is as if it had stayed where it was:
     * otherwise it takes its own move for the finger's, scrolls back a little against the swipe, and
     * a flick loses speed.
     */
    @SuppressLint("ClickableViewAccessibility") // clicks are the WebView's own, as ever
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val at = event.rawY - event.y
        if (event.actionMasked == MotionEvent.ACTION_DOWN) touchedAt = at
        val moved = at - touchedAt
        if (moved == 0f) return super.onTouchEvent(event)
        val still = MotionEvent.obtain(event)
        still.offsetLocation(0f, moved)
        return try {
            super.onTouchEvent(still)
        } finally {
            still.recycle()
        }
    }

    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
        if (clampedY && scrollY <= 0) onTopOverscroll?.invoke()
    }
}

/**
 * The Browser tab uses Android's own WebView (Android System WebView, the engine Chrome shares),
 * which the system updates through the Play Store, so it gets security fixes without an app update.
 * What follows is only how it is set up, for sites to treat it like a normal browser.
 */
object BrowserWebView {
    private const val MAX_COOKIE_PATHS = 40

    /**
     * The WebView's user agent says "wv" and "Version/4.0": it names itself an embedded view, and
     * sites that gate features or sign-ins on that (Google's among them) turn them off. Chrome's
     * own string has neither. Everything else (Android version, Chrome version) is the system's.
     */
    fun browserUserAgent(webViewUserAgent: String): String =
        webViewUserAgent.replace("; wv)", ")").replace(" Version/4.0", "")

    /**
     * A configured WebView that fills whatever hosts it. The explicit match-parent layout params are
     * needed: Compose's AndroidView hosts a view with none as if its height were "wrap content", and
     * the engine then resolves viewport-height units (100vh, 100dvh) to zero, so anything a site
     * sizes with them, like a login form in a pop-up, collapses to nothing. [first] runs before anything
     * else is done with it (a private tab's profile can only be set then); [cookies] is its cookie store.
     */
    fun create(context: Context, cookies: () -> CookieManager = CookieManager::getInstance, first: (PageWebView) -> Unit = {}): WebView =
        PageWebView(context).apply {
            first(this)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            configure(this, cookies())
            // Pages that set no background are black text on white, as in any browser, also in dark theme.
            setBackgroundColor(android.graphics.Color.WHITE)
        }

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(webView: WebView, cookies: CookieManager = CookieManager.getInstance()) {
        // Inspectable from a computer (chrome://inspect), in debug builds only.
        if (webView.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = browserUserAgent(userAgentString)

            // Pages written for a desktop width, and ones with a viewport tag, both lay out as in Chrome.
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false

            // A link that opens a new window (target="_blank", window.open on a tap) opens in a new
            // tab (BrowserRoute's onCreateWindow). Pop-ups a page opens without a tap get there too,
            // and stay blocked there, but the user is told: a page that counts down before its
            // download opens it that way.
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true

            // A secure page with an insecure image still loads, as it does in Chrome.
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            mediaPlaybackRequiresUserGesture = true

            // Pages must not read the app's own files or other apps' content.
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
        }
        // Embedded players and sign-in flows set cookies from another site; browsers allow it.
        cookies.setAcceptThirdPartyCookies(webView, true)
    }

    /**
     * Opens a link the web view doesn't load itself, for a tap on it: mail and phone links go to
     * the app for them; an `intent:` link goes to its fallback web address when it has one, through [load]
     * (null: tapped in a frame, which can't take the page away from under the user). Nothing
     * else is started on a page's say-so: false for a link the user is to be asked about (see [appIntent]).
     */
    fun openExternally(context: Context, url: String, load: ((String) -> Unit)?): Boolean {
        val uri = url.toUri()
        when (uri.scheme?.lowercase()) {
            "mailto", "tel", "sms" -> try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                // No app for it, or a link too long to hand over: a page can make one of any length.
            }
            "intent" -> {
                val fallback = try {
                    Intent.parseUri(url, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
                } catch (e: Exception) {
                    // A malformed link.
                    return true
                }
                if (load == null || fallback == null || !(fallback.startsWith("http://", ignoreCase = true) || fallback.startsWith("https://", ignoreCase = true))) return false
                load(fallback)
            }
            else -> return false
        }
        return true
    }

    /**
     * What opens [url] in the app for it, once the user said so; null for a link that isn't another
     * app's. A page can't reach more with it than any browser lets it: only what apps offer to web
     * pages, never a part of an app by its name, nor with rights to files of this one, nor this app
     * itself ([ownPackage]). Only the address and the app it is for are the page's to say.
     */
    fun appIntent(url: String, ownPackage: String): Intent? {
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme.isEmpty() || scheme in NOT_FOR_APPS) return null
        val intent = try {
            if (scheme == "intent") Intent.parseUri(url, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, url.toUri())
        } catch (e: Exception) {
            return null
        }
        // An `intent:` link may be about a web address, for the app that shows it better.
        val address = intent.data ?: return null
        val about = address.scheme?.lowercase() ?: return null
        if (about in NOT_FOR_APPS && about != "http" && about != "https") return null
        if (intent.`package`.equals(ownPackage, ignoreCase = true)) return null
        // To look at something, never another action of the page's choice, nor with anything else it put in.
        return Intent(Intent.ACTION_VIEW, address)
            .setPackage(intent.`package`)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** What to call the app [intent] opens: its name, or what kind of link it is for when that isn't known. */
    fun appName(context: Context, intent: Intent): String {
        val target = intent.`package` ?: return "${intent.data?.scheme}:"
        // Not every app may be seen by this one: its technical name then.
        return runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(target, 0)).toString() } }.getOrDefault(target)
    }

    private val NOT_FOR_APPS = setOf("http", "https", "file", "content", "javascript", "about", "data", "blob", "filesystem", "chrome", "android-app", "android.resource")

    private val ANDROID_UA_REGEX = Regex("""\(Linux; Android[^)]*\)""")

    /**
     * The browser identity a desktop browser on Linux sends, from a phone's: sites that check it
     * serve their full layout. Chrome's own "Desktop site" does the same.
     */
    fun desktopUserAgent(mobile: String): String =
        mobile.replace(ANDROID_UA_REGEX, "(X11; Linux x86_64)").replace(" Mobile", "")

    /** Shows the tab's pages as a desktop browser would ([desktop]), or as the phone's. */
    fun applyDesktop(webView: WebView, desktop: Boolean) {
        val mobile = browserUserAgent(WebSettings.getDefaultUserAgent(webView.context))
        webView.settings.userAgentString = if (desktop) desktopUserAgent(mobile) else mobile
    }

    /**
     * One site's data: its cookies (including path and parent-domain cookies) and its storage
     * (local storage, databases, service workers), for http and https.
     */
    fun clearSiteData(url: String, cookies: CookieManager = CookieManager.getInstance(), storage: WebStorage = WebStorage.getInstance()) {
        val parsed = url.toHttpUrlOrNull() ?: return
        val host = parsed.host
        // The whole site at once, where this WebView can: also its cache, and cookies of paths not known here.
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                WebStorageCompat.deleteBrowsingDataForSite(storage, host) {}
            }
        }
        val parts = host.split('.')
        val domains = buildList {
            add("")
            add("; Domain=$host")
            // Walk up parent domains down to two labels (e.g. .app.example.com, .example.com).
            for (i in 0..parts.size - 2) {
                val suffix = parts.subList(i, parts.size).joinToString(".")
                add("; Domain=.$suffix")
            }
        }.distinct()
        val cookieUrls = listOf(url, "https://$host", "http://$host").distinct()
        // A cookie goes only when its path is named too, and only its name is known: every path above the page.
        val paths = parsed.pathSegments.runningFold("/") { path, segment -> if (path.endsWith('/')) "$path$segment" else "$path/$segment" }
            .flatMap { listOf(it, "$it/") }.map { it.replace("//", "/") }.distinct().take(MAX_COOKIE_PATHS)
        val names = cookieUrls.flatMap { u ->
            cookies.getCookie(u)?.split(';')?.map { it.substringBefore('=').trim() }?.filter { it.isNotEmpty() }.orEmpty()
        }.distinct()
        for (scheme in listOf("https", "http")) {
            val origin = "$scheme://$host"
            val secure = if (scheme == "https") "; Secure" else ""
            names.forEach { name ->
                for (domain in domains) for (path in paths) {
                    cookies.setCookie(origin, "$name=; Max-Age=0; Path=$path$domain")
                    if (secure.isNotEmpty()) cookies.setCookie(origin, "$name=; Max-Age=0; Path=$path$domain$secure")
                }
            }
            storage.deleteOrigin(origin)
        }
        // What a site on a port of its own keeps is its own; cookies don't look at the port.
        storage.deleteOrigin("${parsed.scheme}://$host:${parsed.port}")
        cookies.flush()
    }

    /**
     * Everything the Browser tab keeps: cookies (so signed-in sessions end), site storage, the
     * page cache and saved form data. The cache is shared by every WebView, so a throwaway one
     * clears it when no page is open.
     */
    suspend fun clearSiteData(context: Context) {
        val cookies = CookieManager.getInstance()
        suspendCancellableCoroutine { done -> cookies.removeAllCookies { done.resume(Unit) } }
        cookies.flush()
        WebStorage.getInstance().deleteAllData()
        runCatching {
            WebView(context).apply {
                clearCache(true)
                clearFormData()
                clearSslPreferences()
                destroy()
            }
        }
    }
}
