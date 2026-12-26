package com.tailrace.app.data

import com.tailrace.app.data.network.Socks5Client
import com.tailrace.app.data.network.Socks5Exception
import com.tailrace.app.data.network.Socks5Failure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class Socks5ClientTest {
    @Test
    fun encodesIpv4Ipv6AndNamesWithoutDns() {
        val (v4Type, v4Bytes) = Socks5Client.encodeAddress("203.0.113.5")
        assertEquals(1, v4Type)
        assertArrayEquals(byteArrayOf(203.toByte(), 0, 113, 5), v4Bytes)

        val (v6Type, v6Bytes) = Socks5Client.encodeAddress("[2001:db8::1]")
        assertEquals(4, v6Type)
        assertEquals(16, v6Bytes.size)
        assertArrayEquals(InetAddress.getByName("2001:db8::1").address, v6Bytes)

        val (nameType, nameBytes) = Socks5Client.encodeAddress("only-the-proxy-knows.invalid")
        assertEquals(3, nameType)
        assertEquals("only-the-proxy-knows.invalid".length, nameBytes[0].toInt() and 0xFF)
        assertEquals("only-the-proxy-knows.invalid", String(nameBytes, 1, nameBytes.size - 1))
    }

    @Test
    fun connectsWithNoAuthAndUserPassWithoutGlobalAuthenticator() {
        java.net.Authenticator.setDefault(null)
        val seenTargets = CopyOnWriteArrayList<String>()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val t = thread(isDaemon = true) {
            repeat(2) {
                server.accept().use { client ->
                    val input = DataInputStream(client.getInputStream())
                    val out = client.getOutputStream()
                    assertEquals(5, input.readUnsignedByte())
                    val count = input.readUnsignedByte()
                    val methods = ByteArray(count).also(input::readFully)
                    val m = methods[0].toInt() and 0xFF
                    out.write(byteArrayOf(5, m.toByte()))
                    if (m == 2) {
                        assertEquals(1, input.readUnsignedByte())
                        val u = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                        val p = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                        assertEquals("alice", u)
                        assertEquals("s3cr3t", p)
                        out.write(byteArrayOf(1, 0))
                    }
                    assertEquals(5, input.readUnsignedByte())
                    assertEquals(1, input.readUnsignedByte())
                    input.readUnsignedByte()
                    val atyp = input.readUnsignedByte()
                    val host = when (atyp) {
                        1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress!!
                        3 -> String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                        else -> error("unexpected atyp $atyp")
                    }
                    val port = input.readUnsignedShort()
                    seenTargets += "$atyp:$host:$port"
                    out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 80))
                    val buf = ByteBuffer.allocate(4)
                    val got = ByteArray(4)
                    input.readFully(got)
                    out.write(got)
                    out.flush()
                    buf.clear()
                }
            }
        }
        try {
            Socks5Client.connect("127.0.0.1", server.localPort, auth = false, "", "", "203.0.113.5", 443, 3_000, 3_000).use { ch ->
                ch.write(ByteBuffer.wrap("PING".toByteArray()))
                val echo = ByteBuffer.allocate(4)
                while (echo.hasRemaining()) ch.read(echo)
                assertEquals("PING", String(echo.array()))
            }
            Socks5Client.connect("127.0.0.1", server.localPort, auth = true, "alice", "s3cr3t", "unresolvable.invalid", 8080, 3_000, 3_000).use { ch ->
                ch.write(ByteBuffer.wrap("PONG".toByteArray()))
                val echo = ByteBuffer.allocate(4)
                while (echo.hasRemaining()) ch.read(echo)
                assertEquals("PONG", String(echo.array()))
            }
            assertEquals(listOf("1:203.0.113.5:443", "3:unresolvable.invalid:8080"), seenTargets)
        } finally {
            server.close()
            t.join(2_000)
        }
    }

    @Test
    fun mapsAuthFailureAndRfc1928ReplyCodes() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val t = thread(isDaemon = true) {
            // 1. Bad auth
            server.accept().use { client ->
                val input = DataInputStream(client.getInputStream())
                val out = client.getOutputStream()
                input.readUnsignedByte()
                repeat(input.readUnsignedByte()) { input.readUnsignedByte() }
                out.write(byteArrayOf(5, 2))
                input.readUnsignedByte()
                ByteArray(input.readUnsignedByte()).also(input::readFully)
                ByteArray(input.readUnsignedByte()).also(input::readFully)
                out.write(byteArrayOf(1, 1))
            }
            // 2. Reply codes: 0x02 (not allowed -> 403), 0x05 (refused -> 502), 0x06 (TTL -> 504)
            for (rep in listOf(0x02, 0x05, 0x06)) {
                server.accept().use { client ->
                    val input = DataInputStream(client.getInputStream())
                    val out = client.getOutputStream()
                    input.readUnsignedByte()
                    repeat(input.readUnsignedByte()) { input.readUnsignedByte() }
                    out.write(byteArrayOf(5, 0))
                    input.readFully(ByteArray(3))
                    val atyp = input.readUnsignedByte()
                    if (atyp == 3) ByteArray(input.readUnsignedByte()).also(input::readFully)
                    input.readUnsignedShort()
                    out.write(byteArrayOf(5, rep.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
                }
            }
        }
        try {
            val authEx = assertThrows(Socks5Exception::class.java) {
                Socks5Client.connect("127.0.0.1", server.localPort, auth = true, "u", "wrong", "example.com", 443, 3_000, 3_000)
            }
            assertEquals(Socks5Failure.AUTH_FAILED, authEx.failure)
            assertEquals("502 Bad Gateway", authEx.failure.httpStatus)

            val rulesEx = assertThrows(Socks5Exception::class.java) {
                Socks5Client.connect("127.0.0.1", server.localPort, auth = false, "", "", "example.com", 443, 3_000, 3_000)
            }
            assertEquals(Socks5Failure.NOT_ALLOWED, rulesEx.failure)
            assertEquals("403 Forbidden", rulesEx.failure.httpStatus)

            val refusedEx = assertThrows(Socks5Exception::class.java) {
                Socks5Client.connect("127.0.0.1", server.localPort, auth = false, "", "", "example.com", 443, 3_000, 3_000)
            }
            assertEquals(Socks5Failure.UNREACHABLE, refusedEx.failure)
            assertEquals("502 Bad Gateway", refusedEx.failure.httpStatus)

            val timeoutEx = assertThrows(Socks5Exception::class.java) {
                Socks5Client.connect("127.0.0.1", server.localPort, auth = false, "", "", "example.com", 443, 3_000, 3_000)
            }
            assertEquals(Socks5Failure.TIMEOUT, timeoutEx.failure)
            assertEquals("504 Gateway Timeout", timeoutEx.failure.httpStatus)
        } finally {
            server.close()
            t.join(2_000)
        }
    }
}
