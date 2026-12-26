package com.tailrace.app.data

import com.tailrace.app.data.network.ProxySync
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProxySyncPolicyTest {
    @Test
    fun browserKeyIgnoresNonBrowserToggles() {
        val base = ProxySettings(
            type = ProxyType.SOCKS5,
            host = "[::1]",
            port = 1080,
            auth = true,
            username = "u",
            password = "p",
            forDownloads = true,
            forBrowser = true,
            forTorrents = true,
            forTorrentPeers = false,
        )
        assertEquals(
            ProxySync.browserProxyKey(base),
            ProxySync.browserProxyKey(base.copy(forDownloads = false, forTorrents = false, forTorrentPeers = true)),
        )
        assertNotEquals(
            ProxySync.browserProxyKey(base),
            ProxySync.browserProxyKey(base.copy(password = "p2")),
        )
        assertNull(ProxySync.browserProxyKey(base.copy(forBrowser = false)))
        assertNull(ProxySync.browserProxyKey(base.copy(type = ProxyType.OFF)))
    }

    @Test
    fun browserRuleUsesRelayWhenProvidedAndDirectSchemeOtherwise() {
        val http = ProxySettings(type = ProxyType.HTTP, host = "proxy.example.net", port = 8080, auth = false)
        assertEquals("http://proxy.example.net:8080", ProxySync.browserRule(http, relayAt = null))
        assertEquals("http://127.4.5.6:41234", ProxySync.browserRule(http.copy(auth = true), relayAt = "127.4.5.6:41234"))

        val socks = ProxySettings(type = ProxyType.SOCKS5, host = "10.0.0.2", port = 1080, auth = false)
        assertEquals("socks5://10.0.0.2:1080", ProxySync.browserRule(socks, relayAt = null))
        assertEquals("http://127.4.5.6:41234", ProxySync.browserRule(socks.copy(auth = true), relayAt = "127.4.5.6:41234"))

        assertNull(ProxySync.browserRule(http.copy(forBrowser = false), relayAt = "127.4.5.6:41234"))
        assertNull(ProxySync.browserRule(ProxySettings(), relayAt = null))
    }
}
