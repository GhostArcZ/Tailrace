package com.tailrace.app.engine.torrent

import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentProxyPolicyTest {
    private val socks = ProxySettings(type = ProxyType.SOCKS5, host = "10.0.0.2", port = 1080, forTorrentPeers = false)
    private val http = ProxySettings(type = ProxyType.HTTP, host = "10.0.0.2", port = 8080, forTorrentPeers = false)

    @Test
    fun noProxyKeepsEveryWayOfFindingPeers() {
        val p = torrentProxyPolicy(ProxySettings(), emptyList(), sealed = false)
        assertFalse(p.useProxy)
        assertFalse(p.proxyPeers)
        assertFalse(p.proxyTrackers)
        assertTrue(p.enableUtp && p.enableUpnp && p.enableNatPmp && p.enableLsd && p.enableDht)
        assertEquals(PeerSources(dht = true, pex = true, lsd = true), p.peerSources)
        assertFalse(p.blocksLocalLinks)
    }

    @Test
    fun peersGoThroughTheProxyByDefault() {
        val p = torrentProxyPolicy(ProxySettings(type = ProxyType.SOCKS5, host = "10.0.0.2", port = 1080), emptyList(), sealed = false)
        assertTrue(p.proxyPeers && p.proxyTrackers)
        assertTrue(p.blocksLocalLinks)
    }

    @Test
    fun aProxyForTorrentsAloneLeavesPeersDirect() {
        listOf(socks, http).forEach { proxy ->
            val p = torrentProxyPolicy(proxy, emptyList(), sealed = false)
            assertTrue(p.useProxy)
            assertTrue(p.proxyTrackers)
            assertFalse("peers are direct with the switch off", p.proxyPeers)
            assertTrue(p.enableUtp && p.enableDht && p.enableLsd)
            assertFalse(p.blocksLocalLinks)
        }
    }

    @Test
    fun peersThroughSocksCloseEveryWayAroundIt() {
        val p = torrentProxyPolicy(socks.copy(forTorrentPeers = true), emptyList(), sealed = false)
        assertTrue(p.proxyPeers && p.proxyTrackers)
        assertFalse(p.enableUtp)
        assertFalse(p.enableUpnp || p.enableNatPmp || p.enableLsd)
        assertTrue("DHT goes over SOCKS5's UDP", p.enableDht)
        assertEquals(PeerSources(dht = true, pex = true, lsd = false), p.peerSources)
        assertTrue(p.blocksLocalLinks)
    }

    @Test
    fun peersThroughHttpHaveNoDht() {
        val p = torrentProxyPolicy(http.copy(forTorrentPeers = true), emptyList(), sealed = false)
        assertTrue(p.proxyPeers)
        assertFalse(p.enableDht)
        assertFalse(p.enableUtp)
        assertTrue(p.blocksLocalLinks)
    }

    @Test
    fun peerProxyNeedsTheProxyToBeForTorrents() {
        val p = torrentProxyPolicy(socks.copy(forTorrentPeers = true, forTorrents = false), emptyList(), sealed = false)
        assertFalse(p.useProxy)
        assertFalse(p.proxyPeers)
        assertTrue(p.enableUtp)
    }

    @Test
    fun aVpnTurnsPortMappingAndLocalDiscoveryOff() {
        val p = torrentProxyPolicy(ProxySettings(), listOf("10.8.0.2"), sealed = false)
        assertFalse(p.enableUpnp || p.enableNatPmp || p.enableLsd)
        assertTrue(p.enableUtp && p.enableDht)
    }

    @Test
    fun aSealedSessionFindsNoPeersWhateverTheProxy() {
        listOf(ProxySettings(), socks, socks.copy(forTorrentPeers = true), http.copy(forTorrentPeers = true)).forEach { proxy ->
            val p = torrentProxyPolicy(proxy, emptyList(), sealed = true)
            assertFalse(p.enableDht)
            assertFalse(p.enableUpnp || p.enableNatPmp || p.enableLsd)
            assertEquals(false, p.peerSources.pex)
            assertFalse(p.peerSources.dht)
            assertFalse(p.peerSources.lsd)
        }
    }

    @Test
    fun withoutTheVpnThatIsRequiredNothingIsConnected() {
        for (proxy in listOf(ProxySettings(), socks, http.copy(forTorrentPeers = true))) {
            val p = torrentProxyPolicy(proxy, emptyList(), sealed = true)
            assertFalse(p.enableOutgoingTcp || p.enableIncomingTcp || p.enableUtp)
            assertFalse(p.enableDht || p.enableLsd || p.enableUpnp || p.enableNatPmp)
        }
    }

    @Test
    fun peersThroughAProxyCantComeInAroundIt() {
        assertFalse(torrentProxyPolicy(socks.copy(forTorrentPeers = true), emptyList(), sealed = false).enableIncomingTcp)
        assertTrue(torrentProxyPolicy(socks, emptyList(), sealed = false).enableIncomingTcp)
        assertTrue(torrentProxyPolicy(ProxySettings(), emptyList(), sealed = false).enableOutgoingTcp)
    }
}
