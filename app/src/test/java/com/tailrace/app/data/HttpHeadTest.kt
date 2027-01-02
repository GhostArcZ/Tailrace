package com.tailrace.app.data

import com.tailrace.app.data.network.ChunkedBody
import com.tailrace.app.data.network.HttpHead
import com.tailrace.app.data.network.HttpHeadReader
import com.tailrace.app.data.network.parseConnectTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The heads of requests and answers the Browser's relay passes on. */
class HttpHeadTest {
    private fun read(text: String): HttpHead? = HttpHeadReader().add(text.toByteArray(Charsets.ISO_8859_1))

    @Test
    fun aHeadIsPutTogetherHoweverItArrives() {
        val text = "HTTP/1.1 200 OK\r\nA: 1\r\nB:2\r\n\r\nbody"
        for (step in 1..text.length) {
            val reader = HttpHeadReader()
            var head: HttpHead? = null
            var rest = ""
            for (part in text.chunked(step)) {
                if (head == null) head = reader.add(part.toByteArray()) else rest += part
            }
            assertEquals(listOf("HTTP/1.1 200 OK", "A: 1", "B:2"), head!!.lines)
            assertEquals("body", String(head.leftover) + rest)
        }
    }

    @Test
    fun linesMayEndWithALineFeedAlone() {
        val head = read("HTTP/1.0 200 OK\nServer: old\nConnection: X-Hop\nX-Hop: 1\n\nbody")!!
        assertEquals(listOf("Server: old"), head.passedOn(keepUpgrade = false))
        assertEquals("body", String(head.leftover))
        // Mixed in one head: no header hides inside another's line.
        assertEquals(listOf("A: 1", "Transfer-Encoding: chunked"), read("GET / HTTP/1.1\r\nA: 1\nTransfer-Encoding: chunked\r\n\r\n")!!.headers)
    }

    @Test
    fun continuedLinesAndLoneCarriageReturnsBecomeOneLine() {
        assertEquals(listOf("A: 1 2", "B: x y"), read("GET / HTTP/1.1\r\nA: 1\r\n\t2\r\nB: x\ry\r\n\r\n")!!.headers)
    }

    @Test
    fun aHeadersEndAndDestinationAreNeverTakenAway() {
        val head = read("POST / HTTP/1.1\r\nHost: a.example\r\nContent-Length: 5\r\nX-Hop: 1\r\nConnection: Content-Length, host, x-hop\r\n\r\nhello")!!
        assertEquals(listOf("Host: a.example", "Content-Length: 5"), head.passedOn(keepUpgrade = false))
    }

    @Test
    fun aSpaceBeforeTheColonIsNoticed() {
        assertTrue(read("GET / HTTP/1.1\r\nHost: a\r\nA:1\r\n\r\n")!!.wellFormed)
        for (bad in listOf("Content-Length : 10", "Content-Length\t: 10", "no colon", ": x")) {
            val head = read("GET / HTTP/1.1\r\nHost: a\r\n$bad\r\n\r\n")!!
            assertFalse(bad, head.wellFormed)
        }
        // A server's is put right.
        assertEquals(listOf("Content-Length: 10"), read("HTTP/1.1 200 OK\r\nContent-Length : 10\r\nno colon\r\n\r\n")!!.passedOn(keepUpgrade = false))
    }

    @Test
    fun aChunkedBodyIsFollowedToItsEnd() {
        val body = "5;name=x\r\nhello\r\n00A\r\n0123456789\r\n0\r\nTrailer: 1\r\n\r\n"
        val text = (body + "GET /next").toByteArray()
        for (step in 1..text.size) {
            val chunked = ChunkedBody()
            var own = 0
            for (from in text.indices step step) {
                if (chunked.over) break
                val part = text.copyOfRange(from, minOf(from + step, text.size))
                own += chunked.take(part, part.size)
            }
            assertTrue(chunked.over)
            assertEquals(body.length, own)
        }
        for (bad in listOf("x\r\n", "\r\n", "5\nhello", "5\r\nhelloo", "1111111111111111\r\n", "0\r\nA: 1\n\n")) {
            val bytes = bad.toByteArray()
            assertThrows(bad, IOException::class.java) { ChunkedBody().take(bytes, bytes.size) }
        }
    }

    @Test
    fun aVeryLongHeadIsNoticed() {
        val reader = HttpHeadReader()
        assertNull(reader.add(ByteArray(HttpHeadReader.MAX_SIZE) { 'a'.code.toByte() }))
        assertTrue(reader.tooLong)
    }

    @Test
    fun contentLengthsMustAgree() {
        fun of(vararg values: String) = HttpHead(listOf("POST / HTTP/1.1") + values.map { "Content-Length: $it" }, ByteArray(0)).contentLength
        assertEquals(0L, of())
        assertEquals(5L, of("5", " 5 "))
        assertNull(of("5", "6"))
        assertNull(of("-1"))
        assertNull(of("+5"))
        assertNull(of(""))
        assertNull(of("99999999999999999999"))
    }

    @Test
    fun aTunnelIsAskedForByHostAndPort() {
        assertEquals("e.example" to 443, parseConnectTarget("e.example:443"))
        assertEquals("::1" to 443, parseConnectTarget("[::1]:443"))
        for (bad in listOf("", "e.example", "e.example:", "e.example:0", "e.example:70000", "a@e.example:443", "::1:443", "[]:443", "[::1]443", "[::1]:", "/x:1")) {
            assertNull(bad, parseConnectTarget(bad))
        }
    }
}
