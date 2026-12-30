package com.tailrace.app.engine.torrent

import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/**
 * Sockets that connect from the VPN's own addresses, as libtorrent's do with "Only over a VPN": the
 * moment the VPN drops those are gone, and a connection made before the app has heard of it fails
 * instead of going out over the plain network. [addresses], asked for each connection: null when any
 * network will do.
 */
internal class VpnBoundSockets(private val addresses: () -> List<String>?) : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            bindFor(endpoint)
            super.connect(endpoint, timeout)
        }

        private fun bindFor(endpoint: SocketAddress) {
            val from = addresses() ?: return
            val ipv4 = (endpoint as? InetSocketAddress)?.address is Inet4Address
            // Written as numbers (AndroidVpnMonitor): nothing is looked up here.
            val address = from.firstOrNull { ':' !in it == ipv4 } ?: throw ConnectException("The VPN has no address to connect from")
            bind(InetSocketAddress(InetAddress.getByName(address), 0))
        }
    }

    // Not what OkHttp uses.
    override fun createSocket(host: String, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: InetAddress, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = createSocket(host, port)

    override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int): Socket = createSocket(host, port)
}
