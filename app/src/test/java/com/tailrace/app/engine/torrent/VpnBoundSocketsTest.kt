package com.tailrace.app.engine.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

class VpnBoundSocketsTest {
    private var addresses: List<String>? = null
    private val sockets = VpnBoundSockets { addresses }
    private val here = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    private fun cameFrom(): String = ServerSocket(0, 5, here).use { server ->
        sockets.createSocket().use { socket ->
            socket.connect(InetSocketAddress(here, server.localPort), 2_000)
            server.accept().use { it.inetAddress.hostAddress!! }
        }
    }

    @Test
    fun connectionsComeFromTheVpnsAddress() {
        assertEquals("127.0.0.1", cameFrom())
        // As they are at that moment.
        addresses = listOf("fd00::1", "127.0.0.2")
        assertEquals("127.0.0.2", cameFrom())
    }

    @Test
    fun withoutOneNothingConnects() {
        for (none in listOf(emptyList(), listOf("fd00::1"), listOf("192.0.2.1"))) {
            addresses = none
            assertThrows(IOException::class.java) { cameFrom() }
        }
    }
}
