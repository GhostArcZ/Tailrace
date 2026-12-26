package com.tailrace.app.domain

import com.tailrace.app.data.network.ProxyRouting
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI

class ProxySettingsTest {
    @Test
    fun serversAreNamesOrAddresses() {
        listOf("proxy.example.net", "10.0.0.2", "localhost", "[::1]", "fe80::1%wlan0", "my-proxy").forEach {
            assertTrue(it, ProxySettings.isValidHost(it))
        }
        listOf("", "http://proxy", "proxy/path", "user@proxy", "a b", "-bad.example", "bad-.example", "two..dots").forEach {
            assertFalse(it, ProxySettings.isValidHost(it))
        }
    }

    @Test
    fun onlyACompleteProxyIsUsedAndOnlyWhereChosen() {
        val socks = ProxySettings(type = ProxyType.SOCKS5, host = "10.0.0.2", port = 1080, forBrowser = false)
        assertTrue(socks.active)
        assertTrue(socks.appliesToDownloads())
        assertFalse(socks.appliesToBrowser())
        assertTrue(socks.appliesToTorrents())
        assertFalse(socks.copy(port = 0).active)
        assertFalse(socks.copy(host = "bad host").active)
        assertFalse(socks.copy(type = ProxyType.OFF).appliesToDownloads())
        assertEquals("[fe80::1]:8080", ProxySettings(type = ProxyType.HTTP, host = "fe80::1", port = 8080).address)
    }

    @Test
    fun peerConnectionsUseTheProxyOnlyWhenAskedFor() {
        val socks = ProxySettings(type = ProxyType.SOCKS5, host = "10.0.0.2", port = 1080)
        assertTrue("on by default", socks.forTorrentPeers)
        assertTrue(socks.appliesToTorrents())
        assertTrue(socks.appliesToTorrentPeers())
        assertFalse(socks.copy(forTorrentPeers = false).appliesToTorrentPeers())
        assertFalse(socks.copy(forTorrentPeers = true, forTorrents = false).appliesToTorrentPeers())
        assertFalse(socks.copy(forTorrentPeers = true, type = ProxyType.OFF).appliesToTorrentPeers())
    }

    @Test
    fun downloadsGoThroughTheProxyBySettingAndNeverAroundIt() {
        val routing = ProxyRouting()
        val uri = URI("https://example.com/file.zip")
        assertEquals(listOf(Proxy.NO_PROXY), routing.selector.select(uri))
        routing.update(ProxySettings(type = ProxyType.SOCKS5, host = "proxy.example.net", port = 1080))
        val proxy = routing.selector.select(uri).single()
        assertEquals(Proxy.Type.SOCKS, proxy.type())
        // Left unresolved, so the proxy looks the name up: no DNS request from the phone.
        assertTrue((proxy.address() as InetSocketAddress).isUnresolved)
        routing.update(ProxySettings(type = ProxyType.HTTP, host = "proxy.example.net", port = 8080, forDownloads = false))
        assertEquals(listOf(Proxy.NO_PROXY), routing.selector.select(uri))
    }
}
