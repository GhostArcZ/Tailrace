package com.tailrace.app.data.network

import com.tailrace.app.util.NumericAddress
import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.channels.SocketChannel

/** Why a SOCKS5 connection could not be made, with the HTTP status the Browser's relay answers with. */
internal enum class Socks5Failure(val httpStatus: String) {
    AUTH_FAILED("502 Bad Gateway"),
    NOT_ALLOWED("403 Forbidden"),
    UNREACHABLE("502 Bad Gateway"),
    TIMEOUT("504 Gateway Timeout"),
    PROTOCOL_ERROR("502 Bad Gateway"),
}

internal class Socks5Exception(val failure: Socks5Failure, message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A SOCKS version 5 client (RFC 1928) with user name and password sign-in (RFC 1929), written
 * out here so nothing depends on the process-wide `java.net.Authenticator`, whose answers are
 * shared by every connection in the app. The target is always sent as it was written: a host name
 * goes to the proxy as a name (`ATYP` 3), so the proxy looks it up and no DNS request leaves the phone.
 */
internal object Socks5Client {
    private const val VERSION = 5
    private const val NO_AUTH = 0
    private const val USER_PASS = 2
    private const val CMD_CONNECT = 1
    private const val ATYP_IPV4 = 1
    private const val ATYP_NAME = 3
    private const val ATYP_IPV6 = 4
    private const val MAX_FIELD = 255

    /**
     * A connected channel (blocking) to [targetHost]:[targetPort] through the proxy at
     * [proxyHost]:[proxyPort]. Throws [Socks5Exception]; the channel is closed then.
     */
    fun connect(
        proxyHost: String,
        proxyPort: Int,
        auth: Boolean,
        username: String,
        password: String,
        targetHost: String,
        targetPort: Int,
        connectTimeoutMs: Int,
        handshakeTimeoutMs: Int,
        /** The connection before it is made, for whoever may want to end it meanwhile. */
        onOpen: (SocketChannel) -> Unit = {},
    ): SocketChannel {
        val channel = SocketChannel.open()
        try {
            onOpen(channel)
            val socket = channel.socket()
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(proxyHost, proxyPort), connectTimeoutMs)
            socket.soTimeout = handshakeTimeoutMs
            val input = DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            // RFC 1928 §3: offer the one method that is wanted.
            val wanted = if (auth) USER_PASS else NO_AUTH
            output.write(byteArrayOf(VERSION.toByte(), 1, wanted.toByte()))
            output.flush()
            val version = input.readUnsignedByte()
            val method = input.readUnsignedByte()
            if (version != VERSION || method != wanted) {
                throw Socks5Exception(Socks5Failure.AUTH_FAILED, "The proxy does not accept the sign-in method (answered $version/$method)")
            }

            if (auth) {
                // RFC 1929.
                val user = username.toByteArray(Charsets.UTF_8)
                val pass = password.toByteArray(Charsets.UTF_8)
                if (user.size > MAX_FIELD || pass.size > MAX_FIELD) {
                    throw Socks5Exception(Socks5Failure.AUTH_FAILED, "User name or password too long for SOCKS5")
                }
                output.write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass)
                output.flush()
                val authVersion = input.readUnsignedByte()
                val status = input.readUnsignedByte()
                if (authVersion != 1 || status != 0) throw Socks5Exception(Socks5Failure.AUTH_FAILED, "The proxy refused the sign-in")
            }

            // RFC 1928 §4: CONNECT.
            val (atyp, address) = encodeAddress(targetHost)
            output.write(
                byteArrayOf(VERSION.toByte(), CMD_CONNECT.toByte(), 0, atyp.toByte()) + address +
                    byteArrayOf((targetPort ushr 8).toByte(), (targetPort and 0xFF).toByte()),
            )
            output.flush()

            val replyVersion = input.readUnsignedByte()
            val reply = input.readUnsignedByte()
            input.readUnsignedByte()
            val boundType = input.readUnsignedByte()
            if (replyVersion != VERSION) throw Socks5Exception(Socks5Failure.PROTOCOL_ERROR, "Not a SOCKS5 answer")
            if (reply != 0) throw failureOf(reply)
            // The address the proxy bound for the connection isn't needed, but it is read off the stream.
            val skip = when (boundType) {
                ATYP_IPV4 -> 4 + 2
                ATYP_IPV6 -> 16 + 2
                ATYP_NAME -> input.readUnsignedByte() + 2
                else -> throw Socks5Exception(Socks5Failure.PROTOCOL_ERROR, "Unknown address type $boundType")
            }
            input.readFully(ByteArray(skip))
            socket.soTimeout = 0
            return channel
        } catch (e: Socks5Exception) {
            runCatching { channel.close() }
            throw e
        } catch (e: SocketTimeoutException) {
            runCatching { channel.close() }
            throw Socks5Exception(Socks5Failure.TIMEOUT, "The proxy did not answer in time", e)
        } catch (e: IOException) {
            runCatching { channel.close() }
            throw Socks5Exception(Socks5Failure.UNREACHABLE, e.message ?: "Can't reach the proxy", e)
        }
    }

    private fun failureOf(reply: Int): Socks5Exception = when (reply) {
        0x02 -> Socks5Exception(Socks5Failure.NOT_ALLOWED, "The proxy's rules don't allow the connection")
        0x03, 0x04, 0x05 -> Socks5Exception(Socks5Failure.UNREACHABLE, "The proxy can't reach the site (code $reply)")
        0x06 -> Socks5Exception(Socks5Failure.TIMEOUT, "The proxy timed out reaching the site")
        else -> Socks5Exception(Socks5Failure.PROTOCOL_ERROR, "The proxy answered with code $reply")
    }

    /** The address type and bytes for [host], without a lookup: an IPv4 or IPv6 address as one, anything else as a name. */
    fun encodeAddress(host: String): Pair<Int, ByteArray> {
        val ipv4 = IPV4.matchEntire(host)
        if (ipv4 != null) {
            val octets = ipv4.groupValues.drop(1).map { it.toInt() }
            if (octets.all { it in 0..255 }) return ATYP_IPV4 to ByteArray(4) { octets[it].toByte() }
        }
        val bare = host.removePrefix("[").removeSuffix("]").substringBefore('%')
        if (bare.contains(':')) {
            // A literal with a colon is never looked up.
            val parsed = NumericAddress.parse(bare)?.let(InetAddress::getByAddress)
            return when (parsed) {
                is Inet4Address -> ATYP_IPV4 to parsed.address
                is Inet6Address -> ATYP_IPV6 to parsed.address
                else -> throw Socks5Exception(Socks5Failure.PROTOCOL_ERROR, "Not an address: $host")
            }
        }
        val name = host.toByteArray(Charsets.UTF_8)
        if (name.isEmpty() || name.size > MAX_FIELD) throw Socks5Exception(Socks5Failure.PROTOCOL_ERROR, "Not a host name: $host")
        return ATYP_NAME to byteArrayOf(name.size.toByte()) + name
    }

    private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")
}
