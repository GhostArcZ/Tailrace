package com.tailrace.app.data.adblock

import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.AdBlockServers
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Asks a DNS-over-HTTPS server about a host (RFC 8484, POST). */
fun interface DohLookup {
    /** Throws [IOException] when the server can't be asked or gives no usable answer. */
    fun lookup(server: String, host: String): DnsMessage.Answer
}

class OkHttpDohLookup(private val client: OkHttpClient) : DohLookup {
    override fun lookup(server: String, host: String): DnsMessage.Answer {
        val request = Request.Builder()
            .url(server)
            .header("Accept", DNS_MESSAGE)
            .post(DnsMessage.query(host).toRequestBody(DNS_MESSAGE.toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            // A network's sign-in page can come in place of the server.
            val type = response.body.contentType()
            if (type?.type != "application" || type.subtype != "dns-message") throw IOException("Not a DNS answer: $type")
            // A DNS message is no longer than this, whatever is sent in its place.
            val source = response.body.source()
            if (source.request(MAX_MESSAGE_BYTES + 1)) throw IOException("Too long for a DNS answer")
            val body = source.readByteArray()
            return try {
                DnsMessage.parse(body)
            } catch (e: IllegalArgumentException) {
                throw IOException("Not a DNS answer", e)
            }
        }
    }

    fun evictConnections() {
        client.connectionPool.evictAll()
    }

    private companion object {
        const val DNS_MESSAGE = "application/dns-message"
        const val MAX_MESSAGE_BYTES = 65_535L
    }
}

/**
 * The Browser's ad blocker. A DNS-over-HTTPS server that blocks ads and trackers (AdGuard DNS
 * unless the user picks another) says which hosts serve them; a page's requests to those hosts are
 * answered by the app with nothing, so ads, trackers and the scripts that load them never arrive.
 * Only the decision comes from the server: pages still load through the phone's own connection.
 *
 * Each host is asked about once, and the answer kept as long as the server says (within limits).
 * Local addresses are never asked about. When the server can't be reached nothing is blocked
 * (a page must never stop working because the blocker's server is down), and that is remembered
 * for a short while so each request doesn't wait for it again: for the host asked about, and after
 * [DOWN_AFTER] hosts in a row for all of them. Then one asks again, while the others go on.
 *
 * [blocks] waits for the server the first time a host is seen: call it off the main thread (the
 * WebView asks on its own network threads).
 */
@Singleton
class AdBlocker internal constructor(
    private val lookup: DohLookup,
    private val time: TimeSource,
    /** Settings to wait for (once, briefly) before the first decision; null: none (tests). */
    private val settingsLoaded: CountDownLatch? = null,
) {
    @Inject constructor(
        settings: SettingsRepository,
        @ApplicationScope scope: CoroutineScope,
        time: TimeSource,
        proxy: ProxyRouting,
    ) : this(
        OkHttpDohLookup(
            // The lookups name the sites being visited: they go the way the Browser's pages do.
            proxy.route(OkHttpClient.Builder(), asBrowser = true)
                .connectTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build(),
        ),
        time,
        CountDownLatch(1),
    ) {
        scope.launch {
            settings.settings.collect { s ->
                configure(s.adBlock, s.adBlockServer)
                settingsLoaded?.countDown()
            }
        }
    }

    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    var server: String = AdBlockServers.DEFAULT
        private set

    private class Entry(val blocked: Boolean, val untilMs: Long)

    private val cache = object : LinkedHashMap<String, Entry>(CACHE_SIZE, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > CACHE_SIZE
    }
    private val inFlight = ConcurrentHashMap<String, CompletableFuture<Boolean>>()

    private val downLock = Any()

    /** Lookups in a row the server gave no answer to, and until when it isn't asked. */
    private var unanswered = 0
    private var downUntilMs = 0L

    /** Whether the server may be asked now. When it was down and its rest is over, only the first one to ask may. */
    private fun mayAsk(now: Long): Boolean = synchronized(downLock) {
        if (unanswered < DOWN_AFTER) return true
        if (now < downUntilMs) return false
        downUntilMs = now + FAILED_KEEP_MS
        true
    }

    private fun serverAnswers() = synchronized(downLock) { unanswered = 0 }

    private fun noAnswer() = synchronized(downLock) {
        unanswered++
        downUntilMs = time.nowMs() + FAILED_KEEP_MS
    }

    /** Drops pooled DoH connections (e.g. after proxy settings change); the server may be reached that way now. */
    fun evictConnections() {
        serverAnswers()
        (lookup as? OkHttpDohLookup)?.evictConnections()
    }

    /** Turns it on or off, or moves it to another server (what one server said says nothing of another). */
    fun configure(on: Boolean, server: String) {
        if (server != this.server || on != enabled) serverAnswers()
        // Together: what the last server still answers is kept as its own only while it is the one (see [remember]).
        synchronized(cache) {
            if (server != this.server) cache.clear()
            this.server = server
        }
        enabled = on
    }

    /** Whether a request to [url] is to be answered with nothing. Blocking: see the class comment. */
    fun blocks(url: String): Boolean = url.toHttpUrlOrNull()?.let(::blocks) == true

    fun blocks(url: HttpUrl): Boolean {
        // A page opened as the app starts: its first requests wait for the saved setting (a moment, once).
        settingsLoaded?.takeIf { it.count > 0 }?.await(SETTINGS_WAIT_MS, TimeUnit.MILLISECONDS)
        return enabled && blocksHost(url.host)
    }

    /** What is already known of [url]'s host (never asks): for the main thread, after a page's own check. */
    fun knownBlocked(url: String): Boolean {
        if (!enabled) return false
        val host = url.toHttpUrlOrNull()?.host?.trimEnd('.') ?: return false
        val now = time.nowMs()
        return synchronized(cache) { cache[host]?.takeIf { it.untilMs > now }?.blocked == true }
    }

    fun blocksHost(name: String): Boolean {
        // "ads.example." is the same host.
        val host = name.trimEnd('.')
        if (!enabled || !isPublic(host)) return false
        val now = time.nowMs()
        synchronized(cache) { cache[host]?.takeIf { it.untilMs > now }?.let { return it.blocked } }
        val usedServer = server
        val asked = "$usedServer $host"
        val mine = CompletableFuture<Boolean>()
        val running = inFlight[asked] ?: if (!mayAsk(now)) return false else inFlight.putIfAbsent(asked, mine)
        if (running != null) {
            return try {
                running.get(LOOKUP_TIMEOUT_MS + WAIT_MARGIN_MS, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                false
            }
        }
        var blocked = false
        try {
            blocked = try {
                val answer = lookup.lookup(usedServer, host)
                if (usedServer == server) serverAnswers()
                val keepS = (answer.ttlSeconds ?: MIN_KEEP_S).coerceIn(MIN_KEEP_S, MAX_KEEP_S)
                remember(usedServer, host, answer.blocked, now + keepS * MS)
                answer.blocked
            } catch (e: IOException) {
                // Not which site was asked about: others can read the log on some phones.
                android.util.Log.w(TAG, "No answer from the ad blocker's server: ${e.javaClass.simpleName}")
                if (usedServer == server) noAnswer()
                remember(usedServer, host, false, now + FAILED_KEEP_MS)
                false
            } catch (e: IllegalArgumentException) {
                // Not a name a server can be asked about: nothing to block.
                remember(usedServer, host, false, now + MAX_KEEP_S * MS)
                false
            }
        } finally {
            inFlight.remove(asked, mine)
            mine.complete(blocked)
        }
        return blocked
    }

    /**
     * Whether [server] answers DNS-over-HTTPS questions at all, by asking it about a host that
     * exists: what the settings check before a server the user typed is saved.
     */
    suspend fun works(server: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val answer = lookup.lookup(server, CHECK_HOST)
            answer.rcode == 0 && answer.addresses.isNotEmpty()
        } catch (e: IOException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    private fun remember(forServer: String, host: String, blocked: Boolean, untilMs: Long) {
        synchronized(cache) {
            if (forServer == this.server) cache[host] = Entry(blocked, untilMs)
        }
    }

    companion object {
        const val LOOKUP_TIMEOUT_MS = 3_000L
        private const val SETTINGS_WAIT_MS = 500L
        private const val TAG = "Tailrace"
        private const val WAIT_MARGIN_MS = 500L
        private const val CACHE_SIZE = 4_096
        private const val LOAD_FACTOR = 0.75f
        private const val MIN_KEEP_S = 60L
        private const val MAX_KEEP_S = 6 * 60 * 60L
        private const val FAILED_KEEP_MS = 30_000L

        /** One host may be refused for itself; this many in a row are the server's doing. */
        private const val DOWN_AFTER = 3
        private const val MS = 1_000L
        private const val CHECK_HOST = "example.com"

        private val localSuffixes = listOf(".local", ".lan", ".internal", ".home.arpa", ".localhost", ".test", ".invalid")

        /**
         * A host on the internet, worth asking about: not an address (`192.168.1.1`, `[::1]`), not
         * `localhost` or a one-word name, not a local network's name.
         */
        fun isPublic(name: String): Boolean {
            val host = name.trimEnd('.')
            if (host.isEmpty() || '.' !in host || host.startsWith("[") || ':' in host) return false
            if (host.all { it.isDigit() || it == '.' }) return false
            if (host == "localhost" || localSuffixes.any { host.endsWith(it) }) return false
            return true
        }
    }
}
