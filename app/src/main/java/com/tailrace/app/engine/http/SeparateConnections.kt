package com.tailrace.app.engine.http

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

/**
 * A client whose requests each get a connection of their own, for fetching the parts of a file at
 * once. Over HTTP/2 OkHttp sends every request for a host down one connection, so a server that
 * limits the speed of each connection gave a download with 8 of them the speed of one. HTTP/1.1
 * carries one request at a time, which makes them 8 real ones.
 *
 * A server may only take HTTP/2 (or have no room beside the connection the link was checked
 * with). When the first request to a host is turned away, it is made once more the usual way, and
 * if that works the host's requests go that way for a while ([USUAL_WAY_MS]).
 */
fun OkHttpClient.withSeparateConnections(): OkHttpClient {
    val usual = this
    return newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .addInterceptor(UsualWayWhenRefused(usual))
        .build()
}

private class UsualWayWhenRefused(private val usual: OkHttpClient) : Interceptor {
    /** Hosts that took a request on a connection of its own: what they refuse later has another reason. */
    private val separate: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Hosts that refused one and took the same request the usual way, and when ([System.nanoTime]). */
    private val shared = ConcurrentHashMap<String, Long>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = "${request.url.host}:${request.url.port}"
        if (shared[host]?.let { System.nanoTime() - it < USUAL_WAY_MS * NANOS_PER_MS } == true) return chain.usually()
        val refused = try {
            val response = chain.proceed(request)
            if (response.isSuccessful) separate += host
            // Without TLS (after any redirect) both ways are the same HTTP/1.1.
            if (host in separate || !response.request.url.isHttps || !response.refusesConnection()) return response
            response.close()
            null
        } catch (e: IOException) {
            if (host in separate || !request.url.isHttps || chain.call().isCanceled() || !e.mayBeRefusal()) throw e
            e
        }
        val response = try {
            chain.usually()
        } catch (e: IOException) {
            throw refused?.also { it.addSuppressed(e) } ?: e
        }
        // A connection that only broke may have been the phone's network: the next request tries again.
        if (response.isSuccessful && (refused == null || refused is SSLException)) shared[host] = System.nanoTime()
        return response
    }

    /** The chain's request made by the [usual] client; it ends when the chain's call is cancelled. */
    private fun Interceptor.Chain.usually(): Response {
        val inner = usual.newCall(request())
        call().addEventListener(object : EventListener() {
            override fun canceled(call: Call) = inner.cancel()
        })
        if (call().isCanceled()) inner.cancel()
        return inner.execute()
    }

    /** An answer that may mean "not over HTTP/1.1" or "no room for another connection". One that says when to come back is waited for. */
    private fun Response.refusesConnection(): Boolean = code in REFUSALS && header("Retry-After") == null

    /** The server was reached and ended the connection, or wouldn't agree on one. */
    private fun IOException.mayBeRefusal(): Boolean = when (this) {
        is InterruptedIOException, is UnknownHostException, is ConnectException, is NoRouteToHostException, is ProtocolException -> false
        else -> true
    }

    private companion object {
        val REFUSALS = setOf(400, 403, 421, 426, 429, 503, 505)
        const val USUAL_WAY_MS = 10 * 60_000L
        const val NANOS_PER_MS = 1_000_000L
    }
}
