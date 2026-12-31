package com.tailrace.app.data.network

import com.tailrace.app.data.network.ProxyRouting.Companion.sendingThrough
import com.tailrace.app.domain.model.ProxyCheck
import com.tailrace.app.domain.model.ProxySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** "Test" in the proxy sheet: one small request through the proxy as typed, timed. */
@Singleton
class ProxyTester @Inject constructor(
    private val client: OkHttpClient,
    private val routing: ProxyRouting,
) {
    suspend fun check(settings: ProxySettings): ProxyCheck = withContext(Dispatchers.IO) {
        if (!settings.active) return@withContext ProxyCheck.Failed("Off")
        val probe = client.newBuilder()
            // Connections of its own: one the app has open to the same proxy, signed in as before, would say
            // nothing of what was typed, nor is one made for the test to be used by anything else.
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .sendingThrough { settings }
            .proxyAuthenticator(ProxyRouting.proxyAuthenticator { settings })
            .connectTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            // One address after the other, on this thread: OkHttp would otherwise connect on threads of its
            // own, where the sign-in as typed (see below) isn't known.
            .fastFallback(false)
            .callTimeout(TIMEOUT_S * 2, TimeUnit.SECONDS)
            .build()
        val started = System.nanoTime()
        try {
            // Keep draft SOCKS5 credentials scoped to this probe thread so active transfers using
            // the same host:port never see an unsaved or mistyped password.
            routing.withDraftSocksLogin(settings) {
                probe.newCall(Request.Builder().url(PROBE_URL).build()).execute().use { response ->
                    val millis = (System.nanoTime() - started) / 1_000_000
                    when {
                        response.isSuccessful -> ProxyCheck.Works(millis)
                        response.code == 407 -> ProxyCheck.Failed("HTTP 407", wrongLogin = true)
                        else -> ProxyCheck.Failed("HTTP ${response.code}")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProxyCheck.Failed(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
        }
    }

    private companion object {
        /** Google's connectivity check: an empty 204, served everywhere Android is. */
        const val PROBE_URL = "https://connectivitycheck.gstatic.com/generate_204"
        const val TIMEOUT_S = 10L
    }
}
