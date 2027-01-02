package com.tailrace.app.engine.torrent

import com.tailrace.app.data.db.WebSeedEntity
import com.tailrace.app.domain.model.WebSeedProblem
import com.tailrace.app.domain.model.WebSeedState
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** The local web server libtorrent fetches linked files through, against a fake web server standing for the link. */
class LocalWebServerTest {
    /** The file the "web server" has: 1 MB of a pattern. */
    private val file = ByteArray(1_000_000) { (it * 31 + it / 251).toByte() }
    private val upstream = MockWebServer()
    private var allowed = true
    private val local = LocalWebServer { allowed }
    private val route = local.newRoute()

    /** What the fake web server answers, changed per test; the default serves ranges of [file]. */
    private var behave: (RecordedRequest) -> MockResponse = ::serveRange

    private fun serveRange(request: RecordedRequest): MockResponse {
        val m = Regex("""bytes=(\d+)-(\d+)""").matchEntire(request.headers["Range"].orEmpty()) ?: return MockResponse.Builder().code(200).build()
        val from = m.groupValues[1].toInt()
        val to = minOf(m.groupValues[2].toInt(), file.size - 1)
        return MockResponse.Builder().code(206)
            .addHeader("Content-Range", "bytes $from-$to/${file.size}")
            .body(okio.Buffer().write(file, from, to - from + 1))
            .build()
    }

    @Before
    fun setUp() {
        upstream.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = behave(request)
        }
        upstream.start()
    }

    @After
    fun tearDown() {
        local.close()
        upstream.close()
    }

    private fun link(size: Long = file.size.toLong(), chunks: ChunkCache = ChunkCache(), mayConnect: () -> Boolean = { true }): WebLink =
        WebLink(
            WebSeedEntity(id = 1, downloadId = 1, fileIndex = 1, url = upstream.url("/f.bin").toString(), addedAt = 0),
            size, OkHttpClient(), maxConnections = 4, openBudgetMs = 600, backoff = { 40L },
            allowed = mayConnect, chunks = chunks,
        )

    /** Serves [link] as the torrent's file "t/b.bin", checked (probe) the way the app does. */
    private fun serve(link: WebLink, plan: ProbePlan? = null): String {
        link.probe(listOfNotNull(plan))
        route.files = mapOf("t/b.bin" to listOf(link))
        return local.url(route, 0, 1)
    }

    private class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun get(base: String, path: String, range: String? = null, socket: Socket? = null): Reply {
        val s = socket ?: Socket("127.0.0.1", local.port)
        val head = "GET ${base.substringAfter("127.0.0.1:${local.port}")}$path HTTP/1.1\r\nHost: 127.0.0.1\r\n" + (range?.let { "Range: $it\r\n" } ?: "") + "\r\n"
        s.getOutputStream().write(head.toByteArray())
        s.getOutputStream().flush()
        val reply = readReply(s.getInputStream())
        if (socket == null) s.close()
        return reply
    }

    private fun readReply(input: InputStream): Reply {
        fun line(): String {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0 || b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
            }
            return out.toString(Charsets.ISO_8859_1)
        }
        val status = line().split(' ')[1].toInt()
        val headers = HashMap<String, String>()
        while (true) {
            val l = line()
            if (l.isEmpty()) break
            headers[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim()
        }
        val n = headers["content-length"]?.toInt() ?: 0
        return Reply(status, headers, input.readNBytes(n))
    }

    @Test
    fun `answers a range of a linked file from the web server`() {
        val base = serve(link())
        val reply = get(base, "t/b.bin", "bytes=1000-1999")
        assertEquals(206, reply.status)
        assertEquals("bytes 1000-1999/1000000", reply.headers["content-range"])
        assertArrayEquals(file.copyOfRange(1000, 2000), reply.body)
        // What it asked upstream (after the check's one byte) is the 256 KiB chunk the part is in.
        assertEquals("bytes=0-0", upstream.takeRequest().headers["Range"])
        assertEquals("bytes=0-262143", upstream.takeRequest().headers["Range"])
    }

    @Test
    fun `a request without an end reads to the end of the file`() {
        val base = serve(link())
        val reply = get(base, "t/b.bin", "bytes=999000-")
        assertEquals(206, reply.status)
        assertEquals(1000, reply.body.size)
        assertArrayEquals(file.copyOfRange(999_000, 1_000_000), reply.body)
    }

    @Test
    fun `many small requests are one request to the web server`() {
        val base = serve(link())
        val before = upstream.requestCount
        // libtorrent shares a big piece among its connections: blocks of 16 KiB, one request each.
        Socket("127.0.0.1", local.port).use { s ->
            for (i in 0 until 16) {
                val from = i * 16384
                val reply = get(base, "t/b.bin", "bytes=$from-${from + 16383}", socket = s)
                assertEquals(206, reply.status)
                assertArrayEquals(file.copyOfRange(from, from + 16384), reply.body)
            }
        }
        assertEquals(1, upstream.requestCount - before)
    }

    @Test
    fun `requests at the same moment for one chunk share one fetch`() {
        val base = serve(link())
        val before = upstream.requestCount
        val replies = java.util.concurrent.ConcurrentHashMap<Int, Reply>()
        val threads = (0 until 8).map { i ->
            Thread { replies[i] = get(base, "t/b.bin", "bytes=${i * 16384}-${i * 16384 + 16383}") }.also { it.start() }
        }
        threads.forEach { it.join() }
        (0 until 8).forEach { i -> assertArrayEquals(file.copyOfRange(i * 16384, i * 16384 + 16384), replies.getValue(i).body) }
        assertEquals(1, upstream.requestCount - before)
    }

    @Test
    fun `a small request across two chunks and the file's last chunk are right`() {
        val base = serve(link())
        val across = get(base, "t/b.bin", "bytes=262000-262300")
        assertArrayEquals(file.copyOfRange(262_000, 262_301), across.body)
        val tail = get(base, "t/b.bin", "bytes=999900-999999")
        assertArrayEquals(file.copyOfRange(999_900, 1_000_000), tail.body)
    }

    @Test
    fun `a big request goes straight through as asked`() {
        val base = serve(link())
        upstream.takeRequest()
        val reply = get(base, "t/b.bin", "bytes=1000-308199")
        assertEquals(206, reply.status)
        assertArrayEquals(file.copyOfRange(1000, 308_200), reply.body)
        assertEquals("bytes=1000-308199", upstream.takeRequest().headers["Range"])
    }

    @Test
    fun `several requests go over one connection`() {
        val base = serve(link())
        Socket("127.0.0.1", local.port).use { s ->
            repeat(3) { i ->
                val reply = get(base, "t/b.bin", "bytes=${i * 100}-${i * 100 + 99}", socket = s)
                assertEquals(206, reply.status)
                assertArrayEquals(file.copyOfRange(i * 100, i * 100 + 100), reply.body)
            }
        }
    }

    @Test
    fun `a file with no link is not found, and so is a wrong token`() {
        val base = serve(link())
        assertEquals(404, get(base, "t/a.bin", "bytes=0-9").status)
        assertEquals(404, get(base.replace(route.token, "0".repeat(32)), "t/b.bin", "bytes=0-9").status)
        assertEquals(404, get("http://127.0.0.1:${local.port}/other/", "t/b.bin", "bytes=0-9").status)
        // Ways round the path don't reach another file.
        assertEquals(404, get(base, "t/../b.bin", "bytes=0-9").status)
    }

    @Test
    fun `a wrong token ends the connection, and an old client's ends after its answer`() {
        val base = serve(link())
        Socket("127.0.0.1", local.port).use { s ->
            assertEquals(404, get(base.replace(route.token, "0".repeat(32)), "t/b.bin", "bytes=0-9", socket = s).status)
            assertEquals(-1, s.getInputStream().read())
        }
        Socket("127.0.0.1", local.port).use { s ->
            val path = base.substringAfter("127.0.0.1:${local.port}") + "t/b.bin"
            s.getOutputStream().write("GET $path HTTP/1.0\r\nRange: bytes=0-9\r\n\r\n".toByteArray())
            assertEquals(206, readReply(s.getInputStream()).status)
            assertEquals(-1, s.getInputStream().read())
        }
    }

    @Test
    fun `connections that ask for nothing make way for others`() {
        val base = serve(link())
        Socket("127.0.0.1", local.port).use { known ->
            assertEquals(206, get(base, "t/b.bin", "bytes=0-9", socket = known).status)
            val idle = List(100) { Socket("127.0.0.1", local.port) }
            try {
                idle.first().soTimeout = 5_000
                assertEquals("the oldest is closed", -1, idle.first().getInputStream().read())
                // One in use stays, and a new one is served.
                assertEquals(206, get(base, "t/b.bin", "bytes=0-9", socket = known).status)
                assertEquals(206, get(base, "t/b.bin", "bytes=0-9").status)
            } finally {
                idle.forEach { it.close() }
            }
        }
    }

    @Test
    fun `a name with spaces and accents is asked as libtorrent escapes it`() {
        val l = link()
        l.probe(emptyList())
        route.files = mapOf("Mån 1/Fil två.bin" to listOf(l))
        val reply = get(local.url(route, 0, 1), "M%C3%A5n%201/Fil%20tv%C3%A5.bin", "bytes=0-9")
        assertEquals(206, reply.status)
    }

    @Test
    fun `a range past the end is refused`() {
        val base = serve(link())
        val reply = get(base, "t/b.bin", "bytes=2000000-2000010")
        assertEquals(416, reply.status)
    }

    @Test
    fun `nothing is answered while web sources are not allowed`() {
        val base = serve(link())
        allowed = false
        val reply = get(base, "t/b.bin", "bytes=0-9")
        assertEquals(503, reply.status)
        assertTrue(reply.headers.containsKey("retry-after"))
    }

    @Test
    fun `of two links to one file the one that works answers`() {
        val bad = link()
        val good = link()
        bad.probe(emptyList())
        good.probe(emptyList())
        route.files = mapOf("t/b.bin" to listOf(bad, good))
        // The first link's server turns out to be gone for it: the other answers, and the first fails.
        var first = true
        behave = { r -> if (first) { first = false; MockResponse.Builder().code(403).build() } else serveRange(r) }
        val reply = get(local.url(route, 0, 1), "t/b.bin", "bytes=0-99")
        assertEquals(206, reply.status)
        assertArrayEquals(file.copyOfRange(0, 100), reply.body)
        assertTrue(listOf(bad, good).count { !it.usable } == 1)
    }

    @Test
    fun `a link that is gone is not found from then on`() {
        val l = link()
        val base = serve(l)
        behave = { MockResponse.Builder().code(403).build() }
        assertEquals(404, get(base, "t/b.bin", "bytes=0-9").status)
        assertEquals(WebSeedState.Failed(WebSeedProblem.UNREACHABLE, "HTTP 403"), l.state)
        // Not asked again.
        val asked = upstream.requestCount
        assertEquals(404, get(base, "t/b.bin", "bytes=0-9").status)
        assertEquals(asked, upstream.requestCount)
    }

    @Test
    fun `a server that sends the whole file fails the link, a file of another size too`() {
        val whole = link()
        val base = serve(whole)
        behave = { MockResponse.Builder().code(200).body("x").build() }
        assertEquals(404, get(base, "t/b.bin", "bytes=0-9").status)
        assertEquals(WebSeedState.Failed(WebSeedProblem.NO_RANGES, null), whole.state)

        behave = ::serveRange
        val other = link(size = 999_999)
        other.probe(emptyList())
        route.files = mapOf("t/b.bin" to listOf(other))
        assertEquals(404, get(base, "t/b.bin", "bytes=0-9").status)
        assertTrue((other.state as WebSeedState.Failed).reason == WebSeedProblem.SIZE_MISMATCH)
    }

    @Test
    fun `a busy server is waited for inside the request`() {
        val base = serve(link())
        val calls = AtomicInteger()
        behave = { r -> if (calls.getAndIncrement() < 1) MockResponse.Builder().code(503).build() else serveRange(r) }
        val reply = get(base, "t/b.bin", "bytes=0-99")
        assertEquals(206, reply.status)
        assertArrayEquals(file.copyOfRange(0, 100), reply.body)
        assertEquals(2, calls.get())
    }

    @Test
    fun `a server that stays busy is answered not now, and the link is not failed`() {
        val l = link()
        val base = serve(l)
        behave = { MockResponse.Builder().code(503).build() }
        val reply = get(base, "t/b.bin", "bytes=0-99")
        assertEquals(503, reply.status)
        assertTrue(reply.headers.containsKey("retry-after"))
        assertTrue(l.usable)
        val shown = l.snapshot(fileDone = false, finished = false, allowed = true).state
        assertEquals(WebSeedState.Waiting(true), shown)
    }

    @Test
    fun `counts the bytes sent and the open connections`() {
        val l = link()
        val base = serve(l)
        Socket("127.0.0.1", local.port).use { s ->
            get(base, "t/b.bin", "bytes=0-4999", socket = s)
            // Counted just after they are sent: this end can have them all a moment before.
            val counted = System.currentTimeMillis() + 2000
            while (l.receivedBytes < 5000L && System.currentTimeMillis() < counted) Thread.sleep(5)
            assertEquals(5000L, l.receivedBytes)
            assertEquals(1, route.connections.get())
        }
        // The connection closing is seen by the server a moment later.
        val until = System.currentTimeMillis() + 2000
        while (route.connections.get() != 0 && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(0, route.connections.get())
    }

    @Test
    fun `a link with another file under the same name fails its check before libtorrent meets it`() {
        val l = link()
        // The torrent's piece is bytes 100..399 of the file: its hash is of those bytes.
        val right = MessageDigest.getInstance("SHA-1").digest(file.copyOfRange(100, 400)).joinToString("") { "%02x".format(it) }
        val plan = ProbePlan(100, 300) { bytes -> MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) } == right }
        // Another file of the same size: the same range, other bytes.
        behave = {
            MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 100-399/${file.size}").body(okio.Buffer().write(ByteArray(300) { 7 })).build()
        }
        l.probe(listOf(plan))
        assertEquals(WebSeedProblem.BAD_DATA, (l.state as WebSeedState.Failed).reason)

        // The right file passes.
        val good = link()
        behave = ::serveRange
        good.probe(listOf(plan))
        assertEquals(WebSeedState.Idle, good.state)
    }

    @Test
    fun `a slow first check does not hold libtorrent's requests`() {
        // The check of a slow server takes as long as one piece does: libtorrent's request is served meanwhile.
        val l = link()
        route.files = mapOf("t/b.bin" to listOf(l))
        val checking = Thread { l.probe(emptyList()) }
        val gate = java.util.concurrent.CountDownLatch(1)
        behave = { r ->
            // The check's own request (one byte) waits; the real one goes through.
            if (r.headers["Range"] == "bytes=0-0") gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
            serveRange(r)
        }
        checking.start()
        val started = System.currentTimeMillis()
        val reply = get(local.url(route, 0, 1), "t/b.bin", "bytes=100-199")
        assertEquals(206, reply.status)
        assertTrue("served in ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 4000)
        gate.countDown()
        checking.join()
    }

    @Test
    fun `a link found right earlier is not checked again`() {
        val l = WebLink(
            WebSeedEntity(id = 1, downloadId = 1, fileIndex = 1, url = upstream.url("/f.bin").toString(), addedAt = 0),
            file.size.toLong(), OkHttpClient(), maxConnections = 4, alreadyVerified = true,
        )
        assertTrue(l.verified)
        assertEquals(WebSeedState.Idle, l.state)
        route.files = mapOf("t/b.bin" to listOf(l))
        assertEquals(206, get(local.url(route, 0, 1), "t/b.bin", "bytes=0-9").status)
        // Only the request itself reached the web server.
        assertEquals(1, upstream.requestCount)
    }

    @Test
    fun `only a check against the torrent's hash counts as verified`() {
        val plain = link()
        plain.probe(emptyList())
        assertFalse(plain.verified)
        val right = MessageDigest.getInstance("SHA-1").digest(file.copyOfRange(100, 400)).joinToString("") { "%02x".format(it) }
        val hashed = link()
        hashed.probe(listOf(ProbePlan(100, 300) { MessageDigest.getInstance("SHA-1").digest(it).joinToString("") { b -> "%02x".format(b) } == right }))
        assertTrue(hashed.verified)
    }

    @Test
    fun `parses ranges`() {
        assertEquals(0L to 99L, LocalWebServer.parseRange("bytes=0-99", 1000))
        assertEquals(900L to 999L, LocalWebServer.parseRange("bytes=900-", 1000))
        assertEquals(900L to 999L, LocalWebServer.parseRange("bytes=900-5000", 1000))
        assertEquals(950L to 999L, LocalWebServer.parseRange("bytes=-50", 1000))
        assertEquals(0L to 999L, LocalWebServer.parseRange(null, 1000))
        assertNull(LocalWebServer.parseRange("bytes=1000-1001", 1000))
        assertNull(LocalWebServer.parseRange("bytes=5-1", 1000))
        assertNull(LocalWebServer.parseRange("items=0-1", 1000))
        assertNull(LocalWebServer.parseRange("bytes=-", 1000))
    }

    @Test
    fun `undoes percent escapes`() {
        assertEquals("a b/ö.bin", LocalWebServer.percentDecode("a%20b/%C3%B6.bin"))
        assertEquals("a+b", LocalWebServer.percentDecode("a+b"))
        assertEquals("100%", LocalWebServer.percentDecode("100%"))
        assertEquals("%zz", LocalWebServer.percentDecode("%zz"))
        assertEquals("plain", LocalWebServer.percentDecode("plain"))
    }

    @Test
    fun `recognises the connections libtorrent has to it`() {
        assertTrue(LocalWebServer.isLocalEndpoint("tcp://127.0.0.1:41234", 41234))
        assertTrue(LocalWebServer.isLocalEndpoint("127.0.0.1:41234", 41234))
        assertTrue(LocalWebServer.isLocalEndpoint("tcp://[::ffff:127.0.0.1]:41234", 41234))
        assertFalse(LocalWebServer.isLocalEndpoint("tcp://127.0.0.1:16882", 41234))
        assertFalse(LocalWebServer.isLocalEndpoint("tcp://127.0.0.1:41234", 0))
    }

    @Test
    fun `knows its own seed urls`() {
        assertTrue(LocalWebServer.isLocalSeed("http://127.0.0.1:41234/dtw/abc/0-1/"))
        assertFalse(LocalWebServer.isLocalSeed("http://127.0.0.1:41234/mirror/"))
        assertFalse(LocalWebServer.isLocalSeed("https://example.com/dtw/abc/"))
    }

    @Test
    fun `a web server is not asked again once web sources may not connect`() {
        var may = true
        behave = { MockResponse.Builder().code(503).build().also { may = false } }
        val link = link(mayConnect = { may })
        val failed = runCatching { link.open(0, 300_000) }.exceptionOrNull()
        assertTrue("$failed", failed is LinkBusy)
        // The first check's request was answered 503, and by then the VPN was gone.
        assertEquals(1, upstream.requestCount)
    }

    @Test
    fun `requests under way end when web sources may not connect any more`() {
        behave = { serveRange(it).newBuilder().throttleBody(1_000, 1, java.util.concurrent.TimeUnit.SECONDS).build() }
        val link = WebLink(
            WebSeedEntity(id = 1, downloadId = 1, fileIndex = 1, url = upstream.url("/f.bin").toString(), addedAt = 0),
            file.size.toLong(), OkHttpClient(), maxConnections = 4, alreadyVerified = true,
        )
        val body = link.open(0, 300_000)
        link.cancelRequests()
        assertTrue(runCatching { body.stream.readBytes() }.exceptionOrNull() is java.io.IOException)
        body.close()
    }

    @Test
    fun `a closed link asks nothing and keeps nothing`() {
        val chunks = ChunkCache()
        val link = link(chunks = chunks)
        link.probe(emptyList())
        link.open(0, 1_000).close()
        assertTrue(chunks.size > 0)
        val asked = upstream.requestCount
        link.close()
        assertEquals(0, chunks.size)
        assertTrue(runCatching { link.open(500_000, 1_000) }.isFailure)
        assertEquals(asked, upstream.requestCount)
    }

    @Test
    fun `all links together keep only so much in memory`() {
        val chunks = ChunkCache(maxBytes = 1_000)
        val a = link()
        val b = link()
        for (i in 0L until 10) chunks.put(if (i % 2 == 0L) a else b, i, ByteArray(300))
        assertEquals(900, chunks.size)
        assertNull("the oldest went", chunks.get(a, 0))
        assertEquals(300, chunks.get(b, 9)?.size)
        chunks.forget(b)
        assertEquals("what is left is the other's", 300, chunks.size)
    }
}
