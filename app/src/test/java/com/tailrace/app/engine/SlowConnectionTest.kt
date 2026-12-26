package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.HttpProber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

/** Connections of very different speeds: the quick ones take over from the slow, and the file is whole. */
class SlowConnectionTest {
    @get:Rule val temp = TemporaryFolder()

    private val client = OkHttpClient()
    private val servers = mutableListOf<PacedServer>()

    @After fun tearDown() = servers.forEach { it.close() }

    /** Serves [body] in ranges; the [n]th file request (from 0) is sent at its own rate, as [pace] says. */
    private class PacedServer(private val body: ByteArray, private val pace: (n: Int) -> Pace) : AutoCloseable {
        class Pace(val bytesPerSecond: Long, val stallsAfter: Int = Int.MAX_VALUE, val dropsAfter: Int = Int.MAX_VALUE)

        private val socket = ServerSocket(0, 100, InetAddress.getByName("localhost"))
        private val count = AtomicInteger()
        val ranges = CopyOnWriteArrayList<LongRange>()
        val url get() = "http://localhost:${socket.localPort}/file.bin"

        init {
            thread(isDaemon = true) {
                while (true) {
                    val c = runCatching { socket.accept() }.getOrNull() ?: return@thread
                    thread(isDaemon = true) { c.use { runCatching { serve(it) } } }
                }
            }
        }

        private fun serve(c: Socket) {
            val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val method = (input.readLine() ?: return).substringBefore(' ')
            var range = 0L..body.size - 1L
            while (true) {
                val line = input.readLine() ?: return
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    val (from, to) = line.substringAfter('=').trim().split('-')
                    range = from.toLong()..(to.toLongOrNull() ?: (body.size - 1L))
                }
            }
            val out = c.getOutputStream()
            out.write(
                ("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes ${range.first}-${range.last}/${body.size}\r\nAccept-Ranges: bytes\r\n" +
                    "ETag: \"1\"\r\nContent-Length: ${range.last - range.first + 1}\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            if (method == "HEAD" || range.last - range.first < 1) return
            ranges += range
            val pace = pace(count.getAndIncrement())
            val began = System.nanoTime()
            var sent = 0
            while (range.first + sent <= range.last) {
                if (sent >= pace.stallsAfter) Thread.sleep(60_000)
                if (sent >= pace.dropsAfter) return
                val n = minOf(16L * 1024, range.last + 1 - range.first - sent).toInt()
                out.write(body, (range.first + sent).toInt(), n)
                sent += n
                val due = sent * 1000L / pace.bytesPerSecond - (System.nanoTime() - began) / 1_000_000
                if (due > 0) Thread.sleep(due)
            }
        }

        override fun close() = socket.close()
    }

    private val store = FakeDownloadStore()
    private lateinit var files: TempPartFiles

    private fun serve(body: ByteArray, pace: (Int) -> PacedServer.Pace) = PacedServer(body, pace).also { servers += it }

    private suspend fun add(url: String, connections: Int = 8): Long {
        files = TempPartFiles(temp.newFolder())
        return store.insert(
            DownloadEntity(
                url = url, fileName = "file.bin", category = FileCategory.OTHER, status = DownloadStatus.DOWNLOADING,
                connections = connections, createdAt = 0, folder = "Download",
            ),
        )
    }

    private fun task(id: Long, flushMs: Long = 100, limiter: RateLimit? = null, retry: RetryPolicy = RetryPolicy(delaysMs = listOf(20L, 20L, 20L))) =
        DownloadTask(id = id, store = store, client = client, prober = HttpProber(client), files = files, retry = retry, flushIntervalMs = flushMs, limiter = limiter)

    private inline fun seconds(block: () -> Unit): Double {
        val t = System.nanoTime()
        block()
        return (System.nanoTime() - t) / 1e9
    }

    @Test(timeout = 60_000)
    fun aSlowConnectionDoesNotHoldUpTheFile() = runBlocking {
        val body = Random(1).nextBytes(16 * MIB)
        val server = serve(body) { PacedServer.Pace(if (it == 3) 100_000 else 2L * MIB) }
        val id = add(server.url)
        val took = seconds { task(id).run() }

        assertArrayEquals(body, files.partFile(id).readBytes())
        // Its 2 MB alone would take that connection 20 s.
        assertTrue("took $took s", took < 8)
        assertEquals(body.size.toLong(), store.segments(id).sumOf { it.written })
        assertTrue(store.segments(id).size > 8)
    }

    @Test(timeout = 60_000)
    fun aStalledConnectionIsReplaced() = runBlocking {
        val body = Random(2).nextBytes(16 * MIB)
        val server = serve(body) { PacedServer.Pace(2L * MIB, stallsAfter = if (it == 2) 200_000 else Int.MAX_VALUE) }
        val id = add(server.url)
        val took = seconds { task(id).run() }

        assertArrayEquals(body, files.partFile(id).readBytes())
        // OkHttp gives up on it only after its read timeout, here the default of 10 s.
        assertTrue("took $took s", took < 10)
    }

    @Test(timeout = 60_000)
    fun aServerThatStallsForEveryoneFailsInTheEnd() = runBlocking {
        val body = Random(3).nextBytes(2 * MIB)
        val quick = client.newBuilder().readTimeout(java.time.Duration.ofMillis(500)).build()
        val server = serve(body) { PacedServer.Pace(4L * MIB, stallsAfter = if (it == 0) MIB / 2 else 0) }
        val id = add(server.url, connections = 2)
        val task = DownloadTask(id = id, store = store, client = quick, prober = HttpProber(client), files = files, retry = RetryPolicy(delaysMs = listOf(20L, 20L)))
        val failure = withTimeout(30_000) { runCatching { task.run() } }.exceptionOrNull()
        assertTrue("$failure", failure is TransferException)
    }

    @Test(timeout = 60_000)
    fun underASpeedLimitNothingIsSplit() = runBlocking {
        val body = Random(4).nextBytes(4 * MIB)
        val server = serve(body) { PacedServer.Pace(if (it == 0) 300_000 else 8L * MIB) }
        val id = add(server.url, connections = 4)
        task(id, limiter = SpeedLimiter().apply { bytesPerSecond = 50L * MIB }).run()
        assertArrayEquals(body, files.partFile(id).readBytes())
        assertEquals(4, server.ranges.size)
    }

    /** Pauses, dropped and stalled connections and all speeds at random: the file is whole every time. */
    @Test(timeout = 180_000)
    fun theFileIsWholeWhateverHappens() = runBlocking {
        for (seed in 1..6) {
            val random = Random(seed)
            val body = random.nextBytes(12 * MIB + random.nextInt(MIB))
            val server = serve(body) {
                PacedServer.Pace(
                    bytesPerSecond = random.nextLong(80_000, 3L * MIB),
                    dropsAfter = if (random.nextInt(4) == 0) random.nextInt(MIB) else Int.MAX_VALUE,
                    stallsAfter = if (random.nextInt(12) == 0) random.nextInt(MIB) else Int.MAX_VALUE,
                )
            }
            val id = add(server.url)
            val retry = RetryPolicy(delaysMs = List(50) { 10L })
            repeat(4) {
                val job = launch(Dispatchers.IO) { task(id, flushMs = 40, retry = retry).run() }
                delay(random.nextLong(300, 1_800))
                job.cancelAndJoin()
                // What is saved is a layout of the whole file, and never more than is on disk.
                val saved = store.segments(id).sortedBy { it.start }
                var at = 0L
                val disk = files.partFile(id).readBytes()
                saved.forEach { s ->
                    assertEquals("seed $seed", at, s.start)
                    at = s.endInclusive + 1
                    val range = s.start.toInt() until (s.start + s.written).toInt()
                    assertArrayEquals("seed $seed", body.sliceArray(range), disk.sliceArray(range))
                }
                if (saved.isNotEmpty()) assertEquals(body.size.toLong(), at)
            }
            task(id, flushMs = 40, retry = retry).run()
            assertArrayEquals("seed $seed", body, files.partFile(id).readBytes())
        }
    }

    private companion object {
        const val MIB = 1 shl 20
    }
}
