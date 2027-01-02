package com.tailrace.app.engine.http

import com.tailrace.app.domain.model.BrowserSession
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/** The browser's cookies, as the engine needs them. The WebView's store in the app; fakes in tests. */
interface SessionCookies {
    /** The `Cookie` header a browser would send to [url], or null when it has none; from the private tabs of [privateSession] when given. */
    fun headerFor(url: HttpUrl, privateSession: String? = null): String?

    /** Whether [privateSession]'s private tabs are still open; otherwise it has no cookies to give a new link. */
    fun isOpen(privateSession: String): Boolean = false

    /** Keeps what a response set, as a browser would, so a login that renews is not lost. */
    fun store(url: HttpUrl, setCookieHeaders: List<String>, privateSession: String? = null)
}

/**
 * Adds the browser's cookies to requests made for a browser download (those tagged with a
 * [BrowserSession], see [session]). A network interceptor: it runs for every hop of a redirect,
 * so each host gets only the cookies the browser would send it, and a header set by hand on the
 * first request is never carried to another site. The page's address, set by hand too, isn't either:
 * a server the link leads on to is told only which site it was, as a browser tells it.
 */
class SessionCookieInterceptor(private val cookies: SessionCookies) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val session = request.tag(BrowserSession::class.java) ?: return chain.proceed(request)
        // Line breaks or other control characters would end the header early (the unchecked add below
        // lets anything through): such a cookie store is not sent at all.
        val header = cookies.headerFor(request.url, session.privateSession)?.takeIf { it.isNotBlank() && it.none(::isControl) }
        // A page may keep any text in a cookie and the WebView hands it back as it is: sent as UTF-8,
        // as Chrome sends it. OkHttp's checked header() throws on it, which failed every request
        // of the site (and crashed the Browser tab while it read a stream's playlist).
        val headers = request.headers.newBuilder()
        if (header != null) headers.removeAll(COOKIE).addUnsafeNonAscii(COOKIE, header)
        val referer = request.header(REFERER)
        // Led on to another server, or from an encrypted address to one that isn't: anyone on the way could read it there.
        val asked = chain.call().request().url
        if (referer != null && (request.url.host != asked.host || asked.isHttps && !request.url.isHttps)) {
            headers.removeAll(REFERER)
            refererElsewhere(referer, request.url)?.let { headers.add(REFERER, it) }
        }
        val response = chain.proceed(request.newBuilder().headers(headers.build()).build())
        val set = response.headers(SET_COOKIE)
        if (set.isNotEmpty()) cookies.store(request.url, set, session.privateSession)
        return response
    }

    /** What a server on the way learns of the page: its address on the page's own site, only the site elsewhere, nothing without encryption. */
    private fun refererElsewhere(referer: String, url: HttpUrl): String? {
        val page = referer.toHttpUrlOrNull() ?: return null
        return when {
            page.origin == url.origin -> referer
            page.isHttps && !url.isHttps -> null
            else -> page.origin + "/"
        }
    }

    private fun isControl(c: Char) = (c < ' ' && c != '\t') || c == '\u007f'

    private companion object {
        const val COOKIE = "Cookie"
        const val SET_COOKIE = "Set-Cookie"
        const val REFERER = "Referer"
    }
}

/** The site an address is on, as an `Origin` header names it: `https://example.com:8443`. */
internal val HttpUrl.origin: String
    get() = "$scheme://" + (if (':' in host) "[$host]" else host) + if (port == HttpUrl.defaultPort(scheme)) "" else ":$port"

/**
 * [session], plus the page's `Origin`, for a stream's manifests, keys and pieces: a page's player
 * asks for them with fetch/XHR, which sends it, and some streaming servers answer only then.
 */
fun Request.Builder.streamSession(session: BrowserSession?): Request.Builder {
    session(session)
    val page = session?.referer?.toHttpUrlOrNull() ?: return this
    return header("Origin", page.origin)
}

/** Gives a request the browser's user agent and referrer, and marks it for the cookie interceptor. */
fun Request.Builder.session(session: BrowserSession?): Request.Builder {
    if (session == null) return this
    session.userAgent?.let { header("User-Agent", it) }
    session.referer?.let { header("Referer", it) }
    return tag(BrowserSession::class.java, session)
}
