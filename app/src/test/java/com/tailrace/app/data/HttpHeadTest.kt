package com.tailrace.app.data

import com.tailrace.app.data.network.HttpHead
import com.tailrace.app.data.network.HttpHeadReader
import com.tailrace.app.data.network.parseConnectTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
