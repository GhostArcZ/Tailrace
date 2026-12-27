package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.HttpProber
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** Servers that allow fewer connections than the download asked for. */
class ConnectionLimitTest {
    @get:Rule val temp = TemporaryFolder()

    private val client = OkHttpClient()
    private val servers = mutableListOf<LimitedServer>()

    @After fun tearDown() = servers.forEach { it.close() }

    private fun serverOf(
        body: ByteArray,
        limit: Int,
        refusal: LimitedServer.Refusal = LimitedServer.Refusal.UNAVAILABLE,
        bytesPerSecond: Long = 4_000_000,
    ) = LimitedServer(body, limit, refusal, bytesPerSecond).also { servers += it }

    private class Run(val store: FakeDownloadStore, val id: Long, val files: TempPartFiles, val learned: List<Int>)

    /** Downloads [body] from [server] with [connections] connections and gives back what happened. */
    private fun download(
        server: LimitedServer,
        body: ByteArray,
        connections: Int,
        known: Int? = null,
        // Two retries only: a refusal for lack of room must not use them up.
        retry: RetryPolicy = RetryPolicy(delaysMs = listOf(20L, 20L)),
        host: HostConnections.Host = HostConnections.Host(),
    ): Run = runBlocking {
        val store = FakeDownloadStore()
        val files = TempPartFiles(temp.newFolder())
        val id = store.insert(
            DownloadEntity(
                url = server.url("/file.bin"),
                fileName = "file.bin",
                category = FileCategory.OTHER,
                status = DownloadStatus.DOWNLOADING,
                connections = connections,
                createdAt = 0,
                folder = "Download",
            ),
        )
        val learned = CopyOnWriteArrayList<Int>()
        val task = DownloadTask(
            id = id,
            store = store,
            client = client,
            prober = HttpProber(client),
            files = files,
            retry = retry,
            flushIntervalMs = 50,
            othersPauseMs = 20,
            knownConnectionLimit = known,
            onConnectionLimit = { learned += it },
            host = host,
        )
        withTimeout(60_000) { task.run() }
        Run(store, id, files, learned)
    }

    @Test(timeout = 90_000)
    fun aServerThatAllowsTwoIsServedTwoAtATime() {
        val body = Random(1).nextBytes(8 * MIB)
        val server = serverOf(body, limit = 2)
        val run = download(server, body, connections = 8)

        assertArrayEquals(body, run.files.partFile(run.id).readBytes())
        assertEquals("never more than the server allows", 2, server.maxServing.get())
        assertEquals("found the limit, and never lower: ${run.learned}", listOf(2), run.learned)
        // The first wave, plus a few asked too early while the server still counted a connection that
        // had just ended (more on a loaded machine); hammering would be hundreds.
        assertTrue("turned away only while finding out: ${server.refused.get()}", server.refused.get() <= 30)
    }

    @Test(timeout = 180_000)
    fun anyLimitBelowTheConnectionsAskedForIsFoundAndKept() {
        // Not just one and two: three to seven out of eight.
        for (allowed in 3..7) {
            val body = Random(10 + allowed).nextBytes(8 * MIB)
            val server = serverOf(body, limit = allowed, bytesPerSecond = 1_000_000)
            val run = download(server, body, connections = 8)

            assertArrayEquals("limit $allowed", body, run.files.partFile(run.id).readBytes())
            assertEquals("never more than the $allowed it allows", allowed, server.maxServing.get())
            assertEquals("found exactly $allowed: ${run.learned}", listOf(allowed), run.learned)
        }
    }

    @Test(timeout = 90_000)
    fun aServerThatAllowsOneIsServedOneAtATime() {
        val body = Random(2).nextBytes(4 * MIB)
        val server = serverOf(body, limit = 1)
        val run = download(server, body, connections = 8)

        assertArrayEquals(body, run.files.partFile(run.id).readBytes())
        assertEquals(1, server.maxServing.get())
        assertEquals(1, run.learned.last())
    }

    @Test(timeout = 90_000)
    fun aForbiddenAnswerWhileOthersAreServedIsNotAnExpiredLink() {
        // A 403 alone means the link is dead and fails at once; with another connection being
        // served on the same link it can only mean there is no room.
        val body = Random(3).nextBytes(4 * MIB)
        val server = serverOf(body, limit = 2, refusal = LimitedServer.Refusal.FORBIDDEN)
        val run = download(server, body, connections = 8)

        assertArrayEquals(body, run.files.partFile(run.id).readBytes())
        assertEquals(2, server.maxServing.get())
    }

    @Test(timeout = 90_000)
    fun tooManyRequestsAndDroppedConnectionsAreHandledToo() {
        for (refusal in listOf(LimitedServer.Refusal.TOO_MANY, LimitedServer.Refusal.DROP)) {
            val body = Random(4).nextBytes(4 * MIB)
            val server = serverOf(body, limit = 2, refusal = refusal)
            val run = download(server, body, connections = 8)
            assertArrayEquals("$refusal", body, run.files.partFile(run.id).readBytes())
            assertEquals("$refusal", 2, server.maxServing.get())
        }
    }

    @Test(timeout = 90_000)
    fun aServerWithRoomGetsAllTheConnectionsAndTheLimitIsNeverLowered() {
        val body = Random(5).nextBytes(8 * MIB)
        // Slow enough that all eight overlap.
        val server = serverOf(body, limit = 8, bytesPerSecond = 500_000)
        val run = download(server, body, connections = 8)

        assertArrayEquals(body, run.files.partFile(run.id).readBytes())
        assertTrue("used the connections: ${server.maxServing.get()}", server.maxServing.get() >= 6)
        assertTrue(run.learned.isEmpty())
        assertEquals(0, server.refused.get())
    }

    @Test(timeout = 90_000)
    fun aLimitLearnedEarlierMeansNoRefusalsAtAll() {
        val body = Random(6).nextBytes(4 * MIB)
        val server = serverOf(body, limit = 2)
        val run = download(server, body, connections = 8, known = 2)

        assertArrayEquals(body, run.files.partFile(run.id).readBytes())
        // Not the first wave of turned-away connections that finding out costs (6 of 8).
        assertTrue("started within the limit: ${server.refused.get()} refused", server.refused.get() <= 2)
        assertEquals(2, server.maxServing.get())
    }

    @Test(timeout = 90_000)
    fun aServerThatIsDownIsStillAFailureNotALimit() {
        // Nothing is being served, so a refusal says nothing about room: the retries are used.
        val body = Random(7).nextBytes(MIB)
        val server = serverOf(body, limit = 0)
        val failure = runCatching { download(server, body, connections = 4, retry = RetryPolicy(delaysMs = listOf(10L, 10L))) }.exceptionOrNull()
        assertTrue("failed after its tries: $failure", failure is TransferException)
        assertFalse(servers.isEmpty())
    }

    private companion object {
        const val MIB = 1 shl 20
    }

    @Test(timeout = 60_000)
    fun aBrokenLinkGivesUpThoughOthersFromTheServerAreServed() {
        // Another download from the same server runs for hours; this link answers 500 whatever is open.
        val body = Random(8).nextBytes(MIB)
        val busy = HostConnections.Host().apply { opened() }
        val server = serverOf(body, limit = 0, refusal = LimitedServer.Refusal.ERROR)
        val failure = runCatching { download(server, body, connections = 2, host = busy) }.exceptionOrNull()
        assertTrue("failed after its tries: $failure", failure is TransferException)
        // Given the benefit of the doubt for a while first (each try asks twice: HEAD, then GET).
        assertTrue("${server.requests.get()} requests", server.requests.get() in 40..60)
    }

    @Test(timeout = 60_000)
    fun aServerThatSaysItIsBusyIsWaitedForWhileOthersAreServed() {
        val body = Random(9).nextBytes(MIB)
        val others = HostConnections.Host().apply { opened() }
        val server = serverOf(body, limit = 0)
        kotlin.concurrent.thread(isDaemon = true) {
            // More refusals than any error is given: it is still waiting. Then there is room.
            while (server.refused.get() < 60) Thread.sleep(5)
            server.limit = 2
        }
        val run = download(server, body, connections = 2, host = others)
        assertArrayEquals(body, run.files.partFile(run.id).readBytes())
    }
}
