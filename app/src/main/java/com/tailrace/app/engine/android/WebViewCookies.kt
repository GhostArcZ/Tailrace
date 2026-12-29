package com.tailrace.app.engine.android

import android.webkit.CookieManager
import com.tailrace.app.engine.http.SessionCookies
import okhttp3.HttpUrl
import java.util.concurrent.atomic.AtomicLong

/**
 * The Browser tab's cookie store. Read at each request, never copied into the app's database.
 * A download from a private tab has the private tabs' own. Without a usable WebView on the device, there are simply no cookies.
 */
class WebViewCookies(private val privateBrowsing: PrivateBrowsing) : SessionCookies {
    private val manager: CookieManager? by lazy {
        try {
            CookieManager.getInstance()
        } catch (e: RuntimeException) {
            null
        }
    }

    /** When the cookies were last written to disk, in nanotime. */
    private val flushedAt = AtomicLong(NEVER)

    override fun headerFor(url: HttpUrl, privateSession: String?): String? = try {
        if (privateSession != null) privateBrowsing.cookieHeader(url, privateSession) else manager?.getCookie(url.toString())
    } catch (e: RuntimeException) {
        null
    }

    override fun isOpen(privateSession: String): Boolean = privateBrowsing.isOpen(privateSession)

    override fun store(url: HttpUrl, setCookieHeaders: List<String>, privateSession: String?) {
        if (privateSession != null) {
            runCatching { privateBrowsing.keepCookies(url, setCookieHeaders, privateSession) }
            return
        }
        val manager = manager ?: return
        try {
            setCookieHeaders.forEach { manager.setCookie(url.toString(), it) }
            // Written to disk at once, but not for each of a stream's hundreds of parts: the WebView
            // writes what is left out here itself, within half a minute.
            val now = System.nanoTime()
            val last = flushedAt.get()
            if ((last == NEVER || now - last > FLUSH_EVERY_NANOS) && flushedAt.compareAndSet(last, now)) manager.flush()
        } catch (e: RuntimeException) {
            // The page's session is the WebView's: not being able to renew it only means the
            // browser keeps the older cookie.
        }
    }

    private companion object {
        const val NEVER = Long.MIN_VALUE
        const val FLUSH_EVERY_NANOS = 10_000_000_000L
    }
}
