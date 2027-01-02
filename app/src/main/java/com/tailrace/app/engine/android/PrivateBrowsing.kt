package com.tailrace.app.engine.android

import android.webkit.CookieManager
import android.webkit.ServiceWorkerClient
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The store of the Browser's private tabs: a WebView profile of their own, so their cookies,
 * storage and cache never meet those of the other tabs. It is made for the first private tab and
 * emptied when the last one is gone. Android removes the profile itself only when nothing of this
 * process has used it, so an emptied one, or one left by a process that was ended, goes when the
 * Browser next starts ([removeLeftovers]); every session has a name of its own, so none can see
 * what an earlier one left.
 *
 * Main thread, except [cookieHeader] and [keepCookies].
 */
@Singleton
class PrivateBrowsing @Inject constructor() {
    /** Whether this phone's Android System WebView can keep the tabs apart (it can since version 110 or so). */
    val supported: Boolean by lazy {
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
    }

    @Volatile private var profile: Profile? = null

    /** Its name, for other threads. */
    @Volatile private var name: String? = null

    /**
     * The cookies last sent to each site by a download from a private tab, in memory only: one that
     * is still running when the last private tab closes asks for its next pieces with them. By the
     * session it started in, so it never takes the cookies of a later one.
     */
    private val sent = ConcurrentHashMap<String, String>()

    /**
     * The session a download sheet on screen asks with, if it is a private one: what it starts isn't
     * among the downloads yet, and needs the cookies as well. Its tab may be gone already, as one
     * opened for nothing but a file closes by itself.
     */
    val inSheet = MutableStateFlow<String?>(null)

    /** The cookies of the private tabs, or null while there are none. */
    val cookies: CookieManager? get() = profile?.cookieManager

    /** Whether the private tabs of [session] are still open. Any thread. */
    fun isOpen(session: String): Boolean = name == session

    val storage: WebStorage? get() = profile?.webStorage

    /** Makes [view], which nothing was done with yet, a private one. [serviceWorkers] hears of what service workers ask for. Returns its session's name. */
    fun use(view: WebView, serviceWorkers: ServiceWorkerClient): String {
        val current = profile ?: ProfileStore.getInstance().getOrCreateProfile(PREFIX + UUID.randomUUID()).also {
            it.serviceWorkerController.setServiceWorkerClient(serviceWorkers)
            profile = it
            name = it.name
        }
        WebViewCompat.setProfile(view, current.name)
        return current.name
    }

    /**
     * The last private tab is closed and its WebViews are destroyed: everything they kept goes, but for
     * what the downloads still running may need, until [forget]. Returns the session's name, if there was one.
     */
    fun end(): String? {
        val ended = profile ?: return null
        profile = null
        name = null
        runCatching { ended.serviceWorkerController.setServiceWorkerClient(null) }
        clear(ended)
        return ended.name
    }

    /** No download needs the cookies of the ended [session] any more. */
    fun forget(session: String) {
        sent.keys.removeAll { it.startsWith("$session ") }
    }

    /** Empties the store of the private tabs that are open. */
    fun clear() {
        sent.clear()
        profile?.let(::clear)
    }

    private fun clear(profile: Profile) {
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                WebStorageCompat.deleteBrowsingData(profile.webStorage) {}
            }
            profile.cookieManager.removeAllCookies(null)
            profile.cookieManager.flush()
            profile.webStorage.deleteAllData()
        }
    }

    /** Removes the profiles of earlier sessions. */
    fun removeLeftovers() {
        if (!supported) return
        runCatching {
            val store = ProfileStore.getInstance()
            store.allProfileNames.filter { it.startsWith(PREFIX) && it != profile?.name }.forEach { name ->
                // Refused for one this process has used: it is empty, and goes next time.
                runCatching { store.deleteProfile(name) }
            }
        }
    }

    /** The `Cookie` header for a download from a private tab of [session]. */
    fun cookieHeader(url: HttpUrl, session: String): String? {
        val site = "$session ${url.scheme}://${url.host}:${url.port}"
        val jar = profile?.takeIf { it.name == session }?.cookieManager ?: return sent[site]
        return jar.getCookie(url.toString())?.also { sent[site] = it }
    }

    fun keepCookies(url: HttpUrl, setCookieHeaders: List<String>, session: String) {
        val jar = profile?.takeIf { it.name == session }?.cookieManager ?: return
        setCookieHeaders.forEach { jar.setCookie(url.toString(), it) }
    }

    private companion object {
        const val PREFIX = "private-"
    }
}
