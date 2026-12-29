package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.LinkReason
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.engine.hash.Hasher
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.http.HttpProber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** Drives the real queue against MockWebServer with in-memory persistence. */
class DownloadEngineTest {
    /** Downloads whose alarm was taken back. */
    private val cancelledStarts = java.util.concurrent.CopyOnWriteArrayList<Long>()
    @get:Rule val temp = TemporaryFolder()

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val store = FakeDownloadStore()
    private val network = MutableStateFlow(NetworkState(connected = true, unmetered = true))
    private val maxSimultaneous = MutableStateFlow(1)
    private val power = MutableStateFlow(PowerState.Plugged)
    private val powerRules = MutableStateFlow(PowerRules())
    private val downloadHours = MutableStateFlow<com.tailrace.app.domain.model.TimeWindow?>(null)

    /** What the engine asked to be woken for: a download, or the hours. */
    private val scheduledStarts = CopyOnWriteArrayList<Pair<Long, Long>>()
    private val chargingRequests = java.util.concurrent.atomic.AtomicInteger()
    private val hostRequests = CopyOnWriteArrayList<NetworkKind>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var dir: File
    private lateinit var engine: DownloadEngine

    private val streamRemuxer = com.tailrace.app.engine.stream.RecordingRemuxer()

    /** When set, combining a stream waits until it opens: keeps a download in PROCESSING. */
    @Volatile private var muxGate: java.util.concurrent.CountDownLatch? = null

    /** When set, saving the finished file fails with this (as storage APIs can). */
    @Volatile private var publishFailure: Exception? = null

    /** How far the engine's wall clock runs behind the real one (a clock set back, a time zone sync). */
    @Volatile private var clockBehindMs = 0L

    /** What runs once a download is complete. */
    @Volatile private var onCompleted: () -> Unit = {}

    /** What runs when the engine asks for a host: in the queue's pass that started a download. */
    @Volatile private var onHostRequest: () -> Unit = {}

    /** How many times each download was handed to [PartFiles.publish]. */
    private val publishCalls = ConcurrentHashMap<Long, Int>()

    @Before
    fun setUp() {
        server.start()
        dir = temp.newFolder()
        engine = newEngine(scope)
    }

    private fun newEngine(scope: CoroutineScope, store: DownloadStore = this.store): DownloadEngine {
        val engine = DownloadEngine(
            store = store,
            client = client,
            prober = HttpProber(client),
            files = object : TempPartFiles(dir) {
                override fun publish(download: DownloadEntity): Published {
                    publishCalls.merge(download.id, 1, Int::plus)
                    publishFailure?.let { throw it }
                    val target = File(dir, "done-${download.id}-${download.fileName}")
                    partFile(download.id).renameTo(target)
                    return Published(target.absolutePath, download.fileName)
                }
                override fun deleteFinal(path: String, fileName: String, askUser: Boolean): FileRemoval =
                    if (File(path).delete()) FileRemoval.DELETED else FileRemoval.ALREADY_GONE
            },
            network = object : NetworkMonitor {
                override val state = network
            },
            config = object : EngineConfig {
                override val maxSimultaneous = this@DownloadEngineTest.maxSimultaneous
                override val powerRules = this@DownloadEngineTest.powerRules
                override val downloadHours = this@DownloadEngineTest.downloadHours
            },
            host = object : TransferHost {
                override fun ensureRunning(kind: NetworkKind, estimatedBytes: Long?) {
                    hostRequests += kind
                    onHostRequest()
                }

                override fun resumeWhenCharging() {
                    chargingRequests.incrementAndGet()
                }
            },
            scheduler = object : StartScheduler {
                override fun schedule(id: Long, atMs: Long, kind: NetworkKind) {
                    scheduledStarts += id to atMs
                }

                override fun cancel(id: Long) {
                    cancelledStarts += id
                }
            },
            time = TimeSource { System.currentTimeMillis() - clockBehindMs },
            scope = scope,
            remuxer = { inputs, output ->
                muxGate?.await()
                streamRemuxer.mux(inputs, output)
            },
            completion = CompletionActions { onCompleted() },
            power = object : PowerMonitor {
                override val state = this@DownloadEngineTest.power
            },
        )
        engine.retryPolicy = RetryPolicy(delaysMs = RETRY_DELAYS)
        return engine
    }

    /** A server that can be switched off: everything answers 503 while [down]. */
    private class Outage(private val file: FileServer) : mockwebserver3.Dispatcher() {
        @Volatile var down = true
        val refused = java.util.concurrent.atomic.AtomicInteger()

        override fun dispatch(request: mockwebserver3.RecordedRequest): mockwebserver3.MockResponse =
            if (down) {
                refused.incrementAndGet()
                mockwebserver3.MockResponse.Builder().code(503).build()
            } else {
                file.dispatch(request)
            }
    }

    /** Statuses the download goes through, in order, without repeats. */
    private fun CoroutineScope.recordStatuses(id: Long): MutableList<DownloadStatus> {
        val seen = CopyOnWriteArrayList<DownloadStatus>()
        launch { store.observeAll().collect { list -> list.firstOrNull { it.id == id }?.status?.let { if (seen.lastOrNull() != it) seen += it } } }
        return seen
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    private fun entity(name: String, wifiOnly: Boolean = false, expectedSha256: String? = null) = DownloadEntity(
        hashAlgorithm = expectedSha256?.let { HashAlgorithm.SHA256 },
        expectedHash = expectedSha256,
        url = server.url("/$name").toString(),
        fileName = name,
        category = FileCategory.OTHER,
        status = DownloadStatus.QUEUED,
        connections = 4,
        wifiOnly = wifiOnly,
        createdAt = 0,
        folder = "Download",
    )

    /**
     * The engine marks a stream COMPLETED and then deletes its pieces, so they can still be there
     * the moment the status is seen. Waits for them to go (and fails on the timeout if they don't).
     */
    private suspend fun awaitStreamPiecesGone(id: Long) = withTimeout(TIMEOUT_MS) {
        while (File(dir, "$id.stream").exists()) delay(10)
    }

    private suspend fun awaitStatus(id: Long, status: DownloadStatus) = withTimeout(TIMEOUT_MS) {
        store.observeAll().first { list -> list.firstOrNull { it.id == id }?.status == status }
    }

    @Test
    fun aStreamIsDownloadedJoinedAndPublishedLikeAFile() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        server.dispatcher = hls
        val url = server.url("/ts/media.m3u8").toString()
        val id = engine.enqueue(
            entity("clip.mp4").copy(
                url = url,
                mimeType = "video/mp4",
                kind = com.tailrace.app.domain.model.DownloadKind.STREAM,
                streamVideoUrl = url,
            ),
        )
        val statuses = scope.recordStatuses(id)

        awaitStatus(id, DownloadStatus.COMPLETED)

        val done = store.get(id)!!
        val joined = (0..2).map { com.tailrace.app.engine.stream.HlsFixtures.bytes("ts/seg$it.ts") }.reduce { a, b -> a + b }.let(com.tailrace.app.engine.stream.HlsFixtures::ended)
        assertArrayEquals(joined, File(done.finalPath!!).readBytes())
        assertEquals(joined.size.toLong(), done.totalBytes)
        assertTrue("went through downloading: $statuses", DownloadStatus.DOWNLOADING in statuses || DownloadStatus.CONNECTING in statuses)
        assertEquals("clip.mp4", done.fileName)
        // The part became the finished file: removing the entry later must not delete that path.
        assertNull(done.partLocation)
    }

    @Test
    fun aDownloadPausedBeforeItsTaskRanAtAllCanBeResumed() = runBlocking<Unit> {
        server.dispatcher = FileServer(ByteArray(5_000))
        // One thread: the task just launched can't begin before the queue's pass is over.
        val single = java.util.concurrent.Executors.newSingleThreadExecutor()
        val own = CoroutineScope(SupervisorJob() + single.asCoroutineDispatcher())
        try {
            val engine = newEngine(own)
            val paused = java.util.concurrent.atomic.AtomicBoolean()
            onHostRequest = {
                val row = runBlocking { store.observeAll().first().single() }
                if (row.status == DownloadStatus.CONNECTING && paused.compareAndSet(false, true)) runBlocking { engine.pause(row.id) }
            }
            val id = engine.enqueue(entity("a.bin"))
            awaitStatus(id, DownloadStatus.PAUSED)

            engine.resume(id)

            awaitStatus(id, DownloadStatus.COMPLETED)
        } finally {
            own.cancel()
            single.shutdown()
        }
    }

    @Test
    fun theClockStopsWithNothingToDoAndStartsAgainForADownload() = runBlocking<Unit> {
        server.dispatcher = FileServer(ByteArray(400_000), throttleBytes = 20_000)
        val beats = java.util.concurrent.atomic.AtomicInteger()
        scope.launch { engine.ticks.collect { beats.incrementAndGet() } }
        engine.start()
        delay(6_500)
        val whenIdle = beats.get()
        assertTrue("it began: $whenIdle", whenIdle in 1..6)
        delay(2_500)
        assertEquals("still beating with nothing to do", whenIdle, beats.get())

        val id = engine.enqueue(entity("a.bin").copy(connections = 1))

        withTimeout(TIMEOUT_MS) { engine.live.first { (it[id]?.downloadedBytes ?: 0) > 0 } }
        assertTrue(beats.get() > whenIdle)
    }

    @Test
    fun aLiveStreamFailsWithAReasonAndAFileDownloadIsUnaffected() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        hls.put("/live.m3u8", "#EXTM3U\n#EXTINF:4,\na.ts\n")
        server.dispatcher = hls
        val url = server.url("/live.m3u8").toString()
        val id = engine.enqueue(
            entity("live.mp4").copy(url = url, kind = com.tailrace.app.domain.model.DownloadKind.STREAM, streamVideoUrl = url),
        )

        awaitStatus(id, DownloadStatus.FAILED)

        assertEquals(DownloadError.STREAM_LIVE, store.get(id)!!.error)
    }

    /** Twenty parts of 20 kB in a playlist, so a stream is slow enough to interrupt. */
    private fun twentyParts(hls: com.tailrace.app.engine.stream.HlsServer): ByteArray {
        val all = StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:2\n")
        var joined = ByteArray(0)
        for (i in 0 until 20) {
            val part = Random(i).nextBytes(20_000)
            hls.put("/long/p$i.ts", part)
            joined += part
            all.append("#EXTINF:2,\np$i.ts\n")
        }
        hls.put("/long/media.m3u8", all.append("#EXT-X-ENDLIST\n").toString())
        return joined
    }

    private fun streamEntity(path: String): DownloadEntity {
        val url = server.url(path).toString()
        return entity("long.mp4").copy(
            url = url,
            connections = 2,
            kind = com.tailrace.app.domain.model.DownloadKind.STREAM,
            streamVideoUrl = url,
        )
    }

    @Test
    fun pausingAStreamKeepsItsFinishedPartsAndResumeFetchesOnlyTheRest() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        val expected = twentyParts(hls)
        hls.delayMs = 150
        server.dispatcher = hls
        val id = engine.enqueue(streamEntity("/long/media.m3u8"))

        withTimeout(TIMEOUT_MS) { engine.live.first { (it[id]?.downloadedBytes ?: 0) >= 60_000 } }
        engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)
        withTimeout(TIMEOUT_MS) { engine.live.first { id !in it } }
        val partsBefore = hls.requests.count { it.startsWith("/long/p") }
        assertTrue("paused partway: $partsBefore parts asked for", partsBefore in 3..19)

        hls.delayMs = 0
        engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)

        assertArrayEquals(expected, File(store.get(id)!!.finalPath!!).readBytes())
        // A part that was complete when it was paused isn't fetched again; only the ones cut off are.
        val perPart = hls.requests.filter { it.startsWith("/long/p") }.groupingBy { it }.eachCount()
        assertEquals(20, perPart.size)
        assertTrue("fetched again: ${perPart.filterValues { it > 1 }}", perPart.values.count { it > 1 } <= 2)
        awaitStreamPiecesGone(id)
    }

    @Test
    fun whatAResumedStreamAlreadyHadIsNeitherForgottenNorCountedAsSpeed() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        twentyParts(hls)
        hls.delayMs = 150
        server.dispatcher = hls
        val id = engine.enqueue(streamEntity("/long/media.m3u8"))
        withTimeout(TIMEOUT_MS) { engine.live.first { (it[id]?.downloadedBytes ?: 0) >= 60_000 } }
        engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)
        withTimeout(TIMEOUT_MS) { engine.live.first { id !in it } }

        // The playlist takes longer to come than the figures on screen take to change.
        hls.delayMs = 2_500
        engine.resume(id)
        val first = withTimeout(TIMEOUT_MS) { engine.live.first { id in it } }.getValue(id)

        assertTrue("began from ${first.downloadedBytes}", first.downloadedBytes > 0)
        assertEquals(0L, first.bytesPerSecond)
        engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)
    }

    @Test
    fun aStreamWaitsOutALostNetworkAndFinishes() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        val expected = twentyParts(hls)
        hls.delayMs = 150
        server.dispatcher = hls
        val id = engine.enqueue(streamEntity("/long/media.m3u8"))

        withTimeout(TIMEOUT_MS) { engine.live.first { (it[id]?.downloadedBytes ?: 0) >= 40_000 } }
        network.value = NetworkState(connected = false, unmetered = false)
        awaitStatus(id, DownloadStatus.WAITING_FOR_NETWORK)
        hls.delayMs = 0
        network.value = NetworkState(connected = true, unmetered = true)
        awaitStatus(id, DownloadStatus.COMPLETED)

        assertArrayEquals(expected, File(store.get(id)!!.finalPath!!).readBytes())
    }

    @Test
    fun losingTheNetworkWhileCombiningDoesNotStopIt() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        server.dispatcher = hls
        val gate = java.util.concurrent.CountDownLatch(1).also { muxGate = it }
        val url = server.url("/ts/media.m3u8").toString()
        val id = engine.enqueue(
            entity("clip.mp4", wifiOnly = true).copy(url = url, kind = com.tailrace.app.domain.model.DownloadKind.STREAM, streamVideoUrl = url),
        )
        awaitStatus(id, DownloadStatus.PROCESSING)
        val statuses = scope.recordStatuses(id)

        // Off Wi-Fi, then no network at all: neither matters to joining files on the phone.
        network.value = NetworkState(connected = true, unmetered = false)
        kotlinx.coroutines.delay(300)
        network.value = NetworkState.Offline
        kotlinx.coroutines.delay(300)
        assertEquals(DownloadStatus.PROCESSING, store.get(id)!!.status)
        // Live figures come once a second: the next beat still has it running.
        assertTrue("still running", withTimeoutOrNull(2_500) { engine.live.first { id in it } } != null)
        gate.countDown()

        // Saving it waits for nothing either; only the combining is checked here.
        withTimeout(TIMEOUT_MS) { store.observeAll().first { list -> list.first { it.id == id }.status != DownloadStatus.PROCESSING } }
        assertFalse("never waited for a network: $statuses", DownloadStatus.WAITING_FOR_NETWORK in statuses)
        assertEquals(1, streamRemuxer.calls.size)
    }

    @Test
    fun aStreamInterruptedWhileCombiningFinishesWithoutTheNetwork() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer() // serves nothing: the playlist link has expired
        server.dispatcher = hls
        val url = server.url("/ts/media.m3u8").toString()
        // As a process killed while combining leaves it (an early version's files: the part counts, and the layout
        // written once every part was in): every part downloaded and joined, status PROCESSING.
        val id = store.insert(
            entity("clip.mp4").copy(url = url, kind = com.tailrace.app.domain.model.DownloadKind.STREAM, streamVideoUrl = url, status = DownloadStatus.PROCESSING),
        )
        val joined = (0..2).map { com.tailrace.app.engine.stream.HlsFixtures.bytes("ts/seg$it.ts") }.reduce { a, b -> a + b }
        File(dir, "$id.stream").apply {
            mkdirs()
            File(this, "plan").writeText("3")
            File(this, "layout").writeText("TRANSPORT_STREAM 0 3")
            File(this, "t0-g0.join").writeBytes(joined)
            File(this, "t0.done").createNewFile()
        }
        network.value = NetworkState.Offline
        val statuses = scope.recordStatuses(id)

        engine.start()
        awaitStatus(id, DownloadStatus.COMPLETED)

        assertArrayEquals(joined, File(store.get(id)!!.finalPath!!).readBytes())
        assertTrue("nothing fetched: ${hls.requests}", hls.requests.isEmpty())
        assertFalse("said combining all along: $statuses", DownloadStatus.CONNECTING in statuses || DownloadStatus.WAITING_FOR_NETWORK in statuses)
    }

    @Test
    fun aQueuedStreamWithEveryPartOnDiskFinishesWithoutTheNetwork() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        server.dispatcher = hls
        val url = server.url("/ts/media.m3u8").toString()
        // Every part on disk, but queued again (the app was shut down, or Retry after a failed remux).
        val id = store.insert(
            entity("clip.mp4").copy(url = url, kind = com.tailrace.app.domain.model.DownloadKind.STREAM, streamVideoUrl = url, status = DownloadStatus.QUEUED),
        )
        val joined = (0..2).map { com.tailrace.app.engine.stream.HlsFixtures.bytes("ts/seg$it.ts") }.reduce { a, b -> a + b }
        File(dir, "$id.stream").apply {
            mkdirs()
            File(this, "layout").writeText("TRANSPORT_STREAM 0 3")
            File(this, "complete").createNewFile()
            File(this, "t0-g0.join").writeBytes(joined)
            File(this, "t0.done").createNewFile()
        }
        network.value = NetworkState.Offline
        val statuses = scope.recordStatuses(id)

        engine.start()
        awaitStatus(id, DownloadStatus.COMPLETED)

        assertTrue("nothing fetched: ${hls.requests}", hls.requests.isEmpty())
        assertFalse("never waited: $statuses", DownloadStatus.WAITING_FOR_NETWORK in statuses)
        awaitStreamPiecesGone(id)
    }

    @Test
    fun combiningWithoutThePartsWaitsForTheNetworkLikeAnyOtherDownload() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        server.dispatcher = hls
        val url = server.url("/ts/media.m3u8").toString()
        // "Combining" with nothing on disk (the app stopped at the wrong moment).
        val id = store.insert(
            entity("clip.mp4").copy(url = url, kind = com.tailrace.app.domain.model.DownloadKind.STREAM, streamVideoUrl = url, status = DownloadStatus.PROCESSING),
        )
        network.value = NetworkState.Offline

        engine.start()

        awaitStatus(id, DownloadStatus.WAITING_FOR_NETWORK)
        assertTrue("nothing fetched: ${hls.requests}", hls.requests.isEmpty())
    }

    @Test
    fun theProgressOfAStreamNeverGoesBackwards() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        twentyParts(hls)
        hls.fail("/long/p5.ts", 503, times = 2)
        hls.delayMs = 60
        server.dispatcher = hls
        val id = engine.enqueue(streamEntity("/long/media.m3u8"))
        val seen = CopyOnWriteArrayList<Long>()
        val job = scope.launch { engine.live.collect { live -> live[id]?.let { seen += it.downloadedBytes } } }

        awaitStatus(id, DownloadStatus.COMPLETED)
        job.cancel()

        assertTrue("went back: $seen", seen.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun aStreamWhoseSaveFailsIsCombinedAgainNotDownloadedAgain() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts", "seg2.ts"))
        server.dispatcher = hls
        val url = server.url("/ts/media.m3u8").toString()
        publishFailure = SecurityException("no access to the chosen folder")
        val id = engine.enqueue(
            entity("clip.mp4").copy(url = url, kind = com.tailrace.app.domain.model.DownloadKind.STREAM, streamVideoUrl = url),
        )
        awaitStatus(id, DownloadStatus.FAILED)
        assertEquals(DownloadError.SAVE_FAILED, store.get(id)!!.error)
        val asked = hls.requests.size

        // The server is gone by now: everything needed is on the device.
        hls.fail("/ts/media.m3u8", 500, times = Int.MAX_VALUE)
        publishFailure = null
        engine.retry(id)
        awaitStatus(id, DownloadStatus.COMPLETED)

        assertEquals("nothing was fetched again", asked, hls.requests.size)
        val joined = (0..2).map { com.tailrace.app.engine.stream.HlsFixtures.bytes("ts/seg$it.ts") }.reduce { a, b -> a + b }.let(com.tailrace.app.engine.stream.HlsFixtures::ended)
        assertArrayEquals(joined, File(store.get(id)!!.finalPath!!).readBytes())
        awaitStreamPiecesGone(id)
    }

    @Test
    fun cancellingAStreamRemovesItsPieces() = runBlocking<Unit> {
        val hls = com.tailrace.app.engine.stream.HlsServer()
        hls.mount("/ts", "ts", listOf("media.m3u8", "seg0.ts", "seg1.ts"))
        server.dispatcher = hls
        val url = server.url("/ts/media.m3u8").toString()
        val id = engine.enqueue(
            entity("clip.mp4").copy(url = url, kind = com.tailrace.app.domain.model.DownloadKind.STREAM, streamVideoUrl = url),
        )
        // seg2 is missing: the download fails with the first parts on disk.
        awaitStatus(id, DownloadStatus.FAILED)
        assertTrue(File(dir, "$id.stream").exists())

        engine.cancel(id)

        assertFalse(File(dir, "$id.stream").exists())
    }

    @Test
    fun queueRunsDownloadsUpToTheLimitAndFinishesThem() = runBlocking<Unit> {
        val body = Random(1).nextBytes(2 * MIB)
        val fileServer = FileServer(body, throttleBytes = 256L * 1024)
        server.dispatcher = fileServer
        val a = engine.enqueue(entity("a.bin"))
        val b = engine.enqueue(entity("b.bin"))

        awaitStatus(a, DownloadStatus.DOWNLOADING)
        assertEquals("only one runs at a time", DownloadStatus.QUEUED, store.get(b)!!.status)
        awaitStatus(a, DownloadStatus.COMPLETED)
        awaitStatus(b, DownloadStatus.COMPLETED)

        assertArrayEquals(body, File(store.get(b)!!.finalPath!!).readBytes())
        assertTrue("a background host was requested", NetworkKind.ANY in hostRequests)
    }

    @Test
    fun pauseKeepsProgressAndResumeContinuesFromIt() = runBlocking<Unit> {
        val body = Random(2).nextBytes(4 * MIB)
        // ~16 KB per 100 ms per connection: several seconds for 4 MiB, plenty of time to pause.
        val fileServer = FileServer(body, throttleBytes = 16L * 1024)
        server.dispatcher = fileServer
        val id = engine.enqueue(entity("big.bin"))

        withTimeout(TIMEOUT_MS) { engine.live.first { (it[id]?.downloadedBytes ?: 0) > 0 } }
        engine.pause(id)
        awaitStatus(id, DownloadStatus.PAUSED)
        // The status flips at once; the stopping task then flushes its final progress and lets go.
        withTimeout(TIMEOUT_MS) { engine.live.first { id !in it } }
        val savedBeforeResume = store.segments(id).sumOf { it.written }
        assertTrue(savedBeforeResume > 0)
        val requestsBefore = fileServer.gets.size

        fileServer.throttleBytes = null
        engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)

        assertArrayEquals(body, File(store.get(id)!!.finalPath!!).readBytes())
        val resumedFrom = fileServer.gets.drop(requestsBefore).mapNotNull { it.headers["Range"] }
        assertTrue("resume skips saved bytes: $resumedFrom", resumedFrom.none { it.startsWith("bytes=0-") })
    }

    @Test
    fun wifiOnlyWaitsForAnUnmeteredNetwork() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(3).nextBytes(MIB))
        network.value = NetworkState(connected = true, unmetered = false)
        val id = engine.enqueue(entity("wifi.bin", wifiOnly = true))

        awaitStatus(id, DownloadStatus.WAITING_FOR_NETWORK)
        network.value = NetworkState(connected = true, unmetered = true)
        awaitStatus(id, DownloadStatus.COMPLETED)
    }

    // region Verification

    @Test
    fun matchingHashIsVerifiedThenPublished() = runBlocking<Unit> {
        val body = Random(4).nextBytes(MIB)
        server.dispatcher = FileServer(body)
        val id = engine.enqueue(entity("ok.bin", expectedSha256 = Hasher.hexOf(HashAlgorithm.SHA256, body).uppercase()))

        awaitStatus(id, DownloadStatus.COMPLETED)
        val d = store.get(id)!!
        assertEquals(VerifyState.VERIFIED, d.verifyState)
        assertArrayEquals(body, File(d.finalPath!!).readBytes())
    }

    @Test
    fun mismatchIsQuarantinedAndKeepAnywayPublishesIt() = runBlocking<Unit> {
        val body = Random(5).nextBytes(MIB)
        server.dispatcher = FileServer(body)
        val id = engine.enqueue(entity("bad.bin", expectedSha256 = "0".repeat(64)))

        awaitStatus(id, DownloadStatus.QUARANTINED)
        var d = store.get(id)!!
        assertEquals(VerifyState.MISMATCH, d.verifyState)
        assertEquals(DownloadError.HASH_MISMATCH, d.error)
        assertEquals(Hasher.hexOf(HashAlgorithm.SHA256, body), d.computedHash)
        assertEquals("not published while quarantined", null, d.finalPath)
        assertTrue("kept in private storage", File(dir, "$id.part").exists())

        engine.keepAnyway(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        d = store.get(id)!!
        assertEquals(VerifyState.MISMATCH, d.verifyState)
        assertArrayEquals(body, File(d.finalPath!!).readBytes())
    }

    @Test
    fun correctingATypoInTheExpectedHashReleasesTheQuarantine() = runBlocking<Unit> {
        val body = Random(6).nextBytes(MIB)
        server.dispatcher = FileServer(body)
        val right = Hasher.hexOf(HashAlgorithm.SHA256, body)
        val id = engine.enqueue(entity("typo.bin", expectedSha256 = right.dropLast(1) + "x"))
        awaitStatus(id, DownloadStatus.QUARANTINED)

        engine.updateHash(id, HashAlgorithm.SHA256, right, auto = true)
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(VerifyState.VERIFIED, store.get(id)!!.verifyState)
    }

    /**
     * Releasing a quarantine the moment it is seen: the check that quarantined the file may still
     * be winding up, and the release used to be dropped then (the engine thought a finish was still
     * running for it), leaving the file quarantined for good. GitHub's slower runners hit that window
     * in `mismatchIsQuarantinedAndKeepAnywayPublishesIt` and `correctingATypoInTheExpectedHash...`.
     */
    @Test
    fun aQuarantineReleasedAtOnceIsNeverDropped() = runBlocking<Unit> {
        val body = Random(31).nextBytes(64 * 1024)
        server.dispatcher = FileServer(body)
        val right = Hasher.hexOf(HashAlgorithm.SHA256, body)
        repeat(STRESS_ROUNDS) { n ->
            val id = engine.enqueue(entity("q$n.bin", expectedSha256 = right.dropLast(1) + "x"))
            awaitStatus(id, DownloadStatus.QUARANTINED)
            // Keep anyway, or the corrected hash, with no pause at all.
            if (n % 2 == 0) engine.keepAnyway(id) else engine.updateHash(id, HashAlgorithm.SHA256, right, auto = true)
            withTimeout(RELEASE_TIMEOUT_MS) {
                store.observeAll().first { list -> list.firstOrNull { it.id == id }?.status == DownloadStatus.COMPLETED }
            }
        }
    }

    /**
     * The queue decides from a list read a moment ago: it can still say "being checked" for a file
     * that is held back by now, and starts a check that finds nothing to do. A release that met such
     * a check as the first one ended was dropped, and the file stayed quarantined.
     */
    @Test
    fun aQuarantineIsReleasedWhileTheQueueStillSeesTheCheck() = runBlocking<Unit> {
        val body = Random(32).nextBytes(1024)
        server.dispatcher = FileServer(body)
        val wrong = Hasher.hexOf(HashAlgorithm.SHA256, body).dropLast(1) + "x"
        val lagging = object : DownloadStore by store {
            override fun observeAll() = store.observeAll().map { list ->
                list.map { if (it.status == DownloadStatus.QUARANTINED) it.copy(status = DownloadStatus.VERIFYING) else it }
            }
        }
        val engine = newEngine(scope, lagging)
        repeat(LAGGING_ROUNDS) { n ->
            val id = engine.enqueue(entity("l$n.bin", expectedSha256 = wrong))
            awaitStatus(id, DownloadStatus.QUARANTINED)
            engine.keepAnyway(id)
            withTimeout(RELEASE_TIMEOUT_MS) {
                store.observeAll().first { list -> list.firstOrNull { it.id == id }?.status == DownloadStatus.COMPLETED }
            }
            assertEquals(1, publishCalls[id])
        }
    }

    @Test
    fun verificationInterruptedByProcessDeathRunsAgainOnStart() = runBlocking<Unit> {
        val body = Random(7).nextBytes(MIB)
        val sha = Hasher.hexOf(HashAlgorithm.SHA256, body)
        // As left behind by a process killed while hashing: transfer done, status VERIFYING.
        val id = store.insert(
            entity("killed.bin", expectedSha256 = sha).copy(status = DownloadStatus.VERIFYING, totalBytes = body.size.toLong()),
        )
        File(dir, "$id.part").writeBytes(body)
        store.update(id) { it.copy(partLocation = File(dir, "$id.part").absolutePath) }

        engine.start()
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(VerifyState.VERIFIED, store.get(id)!!.verifyState)
    }

    // endregion

    // region Change link

    @Test
    fun swappingToAMirrorKeepsDownloadedBytes() = runBlocking<Unit> {
        val body = Random(8).nextBytes(4 * MIB)
        val origin = FileServer(body, etag = "\"origin\"", throttleBytes = 16L * 1024)
        val mirror = FileServer(body, etag = "\"mirror\"")
        server.dispatcher = RoutingServer(mapOf("/origin/f.bin" to origin, "/mirror/f.bin" to mirror))
        val id = engine.enqueue(entity("f.bin").copy(url = server.url("/origin/f.bin").toString()))
        withTimeout(TIMEOUT_MS) { engine.live.first { (it[id]?.downloadedBytes ?: 0) > 0 } }
        engine.pause(id)
        withTimeout(TIMEOUT_MS) { engine.live.first { id !in it } }
        val saved = store.segments(id).map { it.start + it.written }

        val mirrorUrl = server.url("/mirror/f.bin").toString()
        val probe = (HttpProber(client).probe(mirrorUrl) as ProbeOutcome.Success).result
        engine.changeLink(id, mirrorUrl, probe, restart = false)
        awaitStatus(id, DownloadStatus.COMPLETED)

        assertArrayEquals(body, File(store.get(id)!!.finalPath!!).readBytes())
        val ranges = mirror.gets.mapNotNull { it.headers["Range"] }
        assertTrue("mirror continues from saved offsets: $ranges vs $saved", ranges.all { r -> saved.any { r.startsWith("bytes=$it-") } })
        assertTrue("If-Range uses the mirror's ETag", mirror.gets.all { it.headers["If-Range"] == "\"mirror\"" })
        assertEquals(LinkReason.CHANGED, store.links.last().reason)
        assertEquals(mirrorUrl, store.links.last().url)
    }

    @Test
    fun restartingOnANewLinkStartsFromZero() = runBlocking<Unit> {
        val body = Random(9).nextBytes(2 * MIB)
        val origin = FileServer(body, throttleBytes = 16L * 1024)
        val other = FileServer(body, etag = "\"other\"")
        server.dispatcher = RoutingServer(mapOf("/a/f.bin" to origin, "/b/f.bin" to other))
        val id = engine.enqueue(entity("f.bin").copy(url = server.url("/a/f.bin").toString()))
        withTimeout(TIMEOUT_MS) { engine.live.first { (it[id]?.downloadedBytes ?: 0) > 0 } }

        val otherUrl = server.url("/b/f.bin").toString()
        val probe = (HttpProber(client).probe(otherUrl) as ProbeOutcome.Success).result
        engine.changeLink(id, otherUrl, probe, restart = true)
        awaitStatus(id, DownloadStatus.COMPLETED)

        assertArrayEquals(body, File(store.get(id)!!.finalPath!!).readBytes())
        val planned = store.segments(id).map { "bytes=${it.start}-${it.endInclusive}" }.toSet()
        val ranges = other.gets.mapNotNull { it.headers["Range"] }.filterNot { it == "bytes=0-0" }.toSet()
        assertEquals("every segment fetched in full from the new link", planned, ranges)
        assertEquals(LinkReason.RESTARTED, store.links.last().reason)
    }

    // endregion

    @Test
    fun aFailureWhileSavingIsReportedAndCanBeRetried() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(11).nextBytes(MIB))
        // Not an IOException: revoked folder access shows up as a SecurityException.
        publishFailure = SecurityException("no access to the chosen folder")
        val id = engine.enqueue(entity("a.bin"))

        awaitStatus(id, DownloadStatus.FAILED)
        assertEquals(DownloadError.SAVE_FAILED, store.get(id)!!.error)

        publishFailure = null
        engine.retry(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertTrue(File(store.get(id)!!.finalPath!!).exists())
    }

    @Test
    fun aFullDiskWhileSavingSaysSo() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(12).nextBytes(MIB))
        publishFailure = java.io.IOException("write failed: ENOSPC (No space left on device)")
        val id = engine.enqueue(entity("a.bin"))

        awaitStatus(id, DownloadStatus.FAILED)
        assertEquals(DownloadError.STORAGE_FULL, store.get(id)!!.error)
    }

    // The engine's periodic check works from a list read before it takes its decisions. A save
    // that ended in between (failed or done) must not be started again from that old list.
    @Test
    fun aFailedSaveIsNotStartedAgainByItself() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(21).nextBytes(64 * 1024))
        publishFailure = java.io.IOException("write failed: ENOSPC (No space left on device)")
        val ids = (0 until STRESS_ROUNDS).map { n ->
            engine.enqueue(entity("f$n.bin")).also { id ->
                awaitStatus(id, DownloadStatus.FAILED)
                val d = store.get(id)!!
                assertEquals("round $n: ${d.status}", DownloadError.STORAGE_FULL, d.error)
            }
        }
        delay(200)
        ids.forEach { id ->
            assertEquals(DownloadStatus.FAILED, store.get(id)!!.status)
            assertEquals("saved again: $id", 1, publishCalls[id])
        }
    }

    @Test
    fun aFinishedSaveIsNotStartedAgainByItself() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(22).nextBytes(64 * 1024))
        val ids = (0 until STRESS_ROUNDS).map { n ->
            engine.enqueue(entity("s$n.bin")).also { awaitStatus(it, DownloadStatus.COMPLETED) }
        }
        delay(200)
        ids.forEach { id ->
            assertEquals(DownloadStatus.COMPLETED, store.get(id)!!.status)
            assertEquals("saved again: $id", 1, publishCalls[id])
        }
    }

    @Test
    fun resumeStartsAScheduledDownloadNow() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(13).nextBytes(MIB))
        val tomorrow = System.currentTimeMillis() + 24 * 60 * 60 * 1000L
        val id = engine.enqueue(entity("a.bin").copy(status = DownloadStatus.SCHEDULED, scheduledAt = tomorrow))
        assertEquals(DownloadStatus.SCHEDULED, store.get(id)!!.status)

        engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(null, store.get(id)!!.scheduledAt)
    }

    @Test
    fun aScheduledDownloadPausedOrGivenAnotherLinkForgetsItsStart() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(13).nextBytes(MIB))
        val tomorrow = System.currentTimeMillis() + 24 * 60 * 60 * 1000L
        val paused = engine.enqueue(entity("a.bin").copy(status = DownloadStatus.SCHEDULED, scheduledAt = tomorrow))
        engine.pause(paused)
        assertEquals(DownloadStatus.PAUSED, store.get(paused)!!.status)
        assertEquals(null, store.get(paused)!!.scheduledAt)

        val moved = engine.enqueue(entity("b.bin").copy(status = DownloadStatus.SCHEDULED, scheduledAt = tomorrow))
        engine.changeLink(moved, server.url("/other.bin").toString(), probe = null, restart = true)
        awaitStatus(moved, DownloadStatus.COMPLETED)
        assertEquals(null, store.get(moved)!!.scheduledAt)
        assertEquals(listOf(paused, moved), cancelledStarts)
    }

    @Test
    fun onlyWhileChargingHoldsADownloadUntilTheChargerComes() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(19).nextBytes(MIB))
        powerRules.value = PowerRules(chargingOnly = true)
        power.value = PowerState(charging = false, batteryPercent = 80)
        val id = engine.enqueue(entity("held.bin"))
        awaitStatus(id, DownloadStatus.WAITING_FOR_CHARGER)
        // The app may be stopped while it waits: the system is asked to wake it on charging (in the
        // same pass that set the status, a moment after it).
        withTimeout(TIMEOUT_MS) { while (chargingRequests.get() < 1) delay(10) }
        power.value = PowerState(charging = true, batteryPercent = 80)
        awaitStatus(id, DownloadStatus.COMPLETED)
    }

    /** Hours of the day that begin in two hours, and last one. */
    private fun laterToday(): com.tailrace.app.domain.model.TimeWindow {
        val minute = java.time.LocalTime.now().toSecondOfDay() / 60
        val day = com.tailrace.app.domain.model.TimeWindow.MINUTES_PER_DAY
        return com.tailrace.app.domain.model.TimeWindow((minute + 120) % day, (minute + 180) % day)
    }

    @Test
    fun outsideTheHoursADownloadWaitsWithAnAlarmForThem() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(20).nextBytes(MIB))
        val hours = laterToday()
        downloadHours.value = hours
        val id = engine.enqueue(entity("night.bin"))
        awaitStatus(id, DownloadStatus.WAITING_FOR_HOURS)
        withTimeout(TIMEOUT_MS) { while (scheduledStarts.isEmpty()) delay(10) }
        val (alarm, at) = scheduledStarts.last()
        assertEquals(DownloadEngine.HOURS_WAKE_ID, alarm)
        assertEquals(hours.startTime, java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime())
        // A charger has nothing to do with it.
        assertEquals(0, chargingRequests.get())

        // The alarm, two hours on: the clock is read again, whatever was known of it before.
        clockBehindMs = -(2 * 3_600_000L + 60_000L)
        engine.onWake()
        awaitStatus(id, DownloadStatus.COMPLETED)
    }

    /** The worker that wakes the app at the hours stays only for its own kind: the pass that lets the others go asks for theirs. */
    @Test
    fun theHoursBeginningAsksForAHostAtOnce() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(23).nextBytes(2 * MIB), throttleBytes = 200L * 1024)
        downloadHours.value = laterToday()
        val id = engine.enqueue(entity("wifi.bin", wifiOnly = true))
        awaitStatus(id, DownloadStatus.WAITING_FOR_HOURS)
        hostRequests.clear()
        clockBehindMs = -(2 * 3_600_000L + 60_000L)
        engine.reconcileNow()
        assertTrue(NetworkKind.UNMETERED in hostRequests)
    }

    /** The charger's wake-up can be used up while the hours are closed: it is asked for again once they are open. */
    @Test
    fun theChargerIsAskedForAgainAfterTheHoursWereClosed() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(22).nextBytes(MIB))
        powerRules.value = PowerRules(chargingOnly = true)
        power.value = PowerState(charging = false, batteryPercent = 80)
        val id = engine.enqueue(entity("both.bin"))
        awaitStatus(id, DownloadStatus.WAITING_FOR_CHARGER)
        withTimeout(TIMEOUT_MS) { while (chargingRequests.get() < 1) delay(10) }
        downloadHours.value = laterToday()
        awaitStatus(id, DownloadStatus.WAITING_FOR_HOURS)
        downloadHours.value = null
        awaitStatus(id, DownloadStatus.WAITING_FOR_CHARGER)
        withTimeout(TIMEOUT_MS) { while (chargingRequests.get() < 2) delay(10) }
    }

    @Test
    fun aRunningDownloadStopsWhenTheHoursEndAndGoesOnWithoutThem() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(21).nextBytes(2 * MIB), throttleBytes = 100L * 1024)
        val id = engine.enqueue(entity("night.bin"))
        awaitStatus(id, DownloadStatus.DOWNLOADING)
        downloadHours.value = laterToday()
        awaitStatus(id, DownloadStatus.WAITING_FOR_HOURS)
        withTimeout(TIMEOUT_MS) { while (scheduledStarts.isEmpty()) delay(10) }
        downloadHours.value = null
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertTrue(DownloadEngine.HOURS_WAKE_ID in cancelledStarts)
    }

    @Test
    fun theQueueCanBePutInAnotherOrderAndOneSentFirst() = runBlocking<Unit> {
        // Paused, so nothing starts while the order is changed.
        val a = engine.enqueue(entity("a.bin").copy(status = DownloadStatus.PAUSED))
        val b = engine.enqueue(entity("b.bin").copy(status = DownloadStatus.PAUSED))
        val c = engine.enqueue(entity("c.bin").copy(status = DownloadStatus.PAUSED))
        suspend fun order() = listOf(a, b, c).map { it to store.get(it)!!.queueOrder }.sortedBy { it.second }.map { it.first }

        engine.reorderQueue(listOf(c, a, b))
        assertEquals(listOf(c, a, b), order())
        // Only the named ones swap places.
        engine.reorderQueue(listOf(b, a))
        assertEquals(listOf(c, b, a), order())
        engine.startNext(a)
        assertEquals(listOf(a, c, b), order())
    }

    @Test
    fun aDownloadsOwnSpeedLimitHoldsItBack() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(18).nextBytes(MIB))
        val started = System.nanoTime()
        // 1 MiB at 512 kB/s: about two seconds, where the local server alone takes a few milliseconds.
        val id = engine.enqueue(entity("slow.bin").copy(speedLimit = 512_000))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $ms ms", ms >= 1_500)
    }

    @Test
    fun aScheduledStartWhoseTimerFiresEarlyIsWaitedForAgain() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(17).nextBytes(MIB))
        val id = engine.enqueue(entity("a.bin").copy(status = DownloadStatus.SCHEDULED, scheduledAt = System.currentTimeMillis() + 400))
        // The engine has planned its wake by now. Then the wall clock falls behind before the timer
        // (a steady clock) fires, which finds nothing due yet. At first the same time was never
        // armed again, and the download sat until the alarm.
        delay(150)
        assertEquals(DownloadStatus.SCHEDULED, store.get(id)!!.status)
        clockBehindMs = 250
        awaitStatus(id, DownloadStatus.COMPLETED)
    }

    @Test
    fun theLinkStaysAsEnteredWhenTheServerRedirects() = runBlocking<Unit> {
        val body = Random(14).nextBytes(2 * MIB)
        val file = FileServer(body)
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): mockwebserver3.MockResponse =
                if (request.url.encodedPath == "/get/a.bin") {
                    // Like a download page handing out a short-lived signed address.
                    mockwebserver3.MockResponse.Builder().code(302).addHeader("Location", "/cdn/a.bin?sig=1").build()
                } else {
                    file.dispatch(request)
                }
        }
        val entered = server.url("/get/a.bin").toString()
        val id = engine.enqueue(entity("a.bin").copy(url = entered))

        awaitStatus(id, DownloadStatus.COMPLETED)
        assertEquals(entered, store.get(id)!!.url)
        assertArrayEquals(body, File(store.get(id)!!.finalPath!!).readBytes())
    }

    @Test
    fun deletingWithoutTheFileLeavesItWhereItWasSaved() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(16).nextBytes(MIB))
        val id = engine.enqueue(entity("stay.bin"))
        awaitStatus(id, DownloadStatus.COMPLETED)
        val path = store.get(id)!!.finalPath!!

        engine.cancel(id, deleteFile = false)

        assertTrue(File(path).exists())
        assertEquals(null, store.get(id))
    }

    @Test
    fun deletingSaysWhatHappenedToTheFile() = runBlocking<Unit> {
        server.dispatcher = FileServer(Random(15).nextBytes(MIB))
        val kept = engine.enqueue(entity("kept.bin"))
        val gone = engine.enqueue(entity("gone.bin"))
        awaitStatus(kept, DownloadStatus.COMPLETED)
        awaitStatus(gone, DownloadStatus.COMPLETED)

        // Deleted elsewhere first, e.g. in a file manager.
        File(store.get(gone)!!.finalPath!!).delete()

        val keptPath = store.get(kept)!!.finalPath!!
        assertEquals(FileRemoval.DELETED, engine.cancel(kept))
        assertFalse(File(keptPath).exists())
        assertEquals(FileRemoval.ALREADY_GONE, engine.cancel(gone))
        assertEquals(null, store.get(kept))
        assertEquals(null, store.get(gone))
    }

    @Test
    fun aBlipIsRiddenOutWithoutTheUser() = runBlocking<Unit> {
        val body = Random(21).nextBytes(2 * MIB)
        val outage = Outage(FileServer(body))
        server.dispatcher = outage
        val id = engine.enqueue(entity("a.bin"))
        val seen = scope.recordStatuses(id)

        // The first try fails, then the server is back before the silent retries run out.
        withTimeout(TIMEOUT_MS) { while (outage.refused.get() < 1) kotlinx.coroutines.delay(5) }
        outage.down = false

        awaitStatus(id, DownloadStatus.COMPLETED)
        assertArrayEquals(body, File(store.get(id)!!.finalPath!!).readBytes())
        assertFalse("never failed, so nothing to tell the user", DownloadStatus.FAILED in seen)
        assertEquals(null, store.get(id)!!.error)
    }

    @Test
    fun whenTheScheduleIsUsedUpItFailsAndWaitsForTheUser() = runBlocking<Unit> {
        val outage = Outage(FileServer(Random(22).nextBytes(MIB)))
        server.dispatcher = outage
        val id = engine.enqueue(entity("a.bin"))

        awaitStatus(id, DownloadStatus.FAILED)
        assertEquals(DownloadError.SERVER_ERROR, store.get(id)!!.error)
        val requests = outage.refused.get()
        assertTrue("tried more than once before giving up: $requests", requests >= 4)
        kotlinx.coroutines.delay(RETRY_DELAYS.sum() * 3)
        assertEquals("no more requests, and no timer to start another", requests, outage.refused.get())
        assertEquals(DownloadStatus.FAILED, store.get(id)!!.status)

        // The user's Retry starts it again, and it works once the server does.
        outage.down = false
        engine.retry(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
    }

    @Test
    fun aMissingFileFailsAtOnceInsteadOfRetrying() = runBlocking<Unit> {
        val routes = RoutingServer(emptyMap())
        server.dispatcher = routes
        val id = engine.enqueue(entity("gone.bin"))

        awaitStatus(id, DownloadStatus.FAILED)
        assertEquals(DownloadError.NOT_FOUND, store.get(id)!!.error)
        assertEquals("the reason is kept for the Details screen", "HTTP 404", store.get(id)!!.errorDetail)
    }

    @Test
    fun gettingFurtherGivesEveryProblemItsOwnSchedule() = runBlocking<Unit> {
        // Every response is cut short after some bytes, six times over: more than three, but each
        // cut came after progress, so none of them used up the tries of the next.
        val body = Random(27).nextBytes(3 * MIB)
        server.dispatcher = FileServer(body, disconnects = 6)
        val id = engine.enqueue(entity("a.bin").copy(connections = 1))
        val seen = scope.recordStatuses(id)

        awaitStatus(id, DownloadStatus.COMPLETED)
        assertArrayEquals(body, File(store.get(id)!!.finalPath!!).readBytes())
        assertFalse(DownloadStatus.FAILED in seen)
    }

    @Test
    fun connectingIsShownWhileNothingArrivesAndDownloadingAgainAfter() = runBlocking<Unit> {
        val body = Random(28).nextBytes(3 * MIB)
        server.dispatcher = FileServer(body, disconnects = 1)
        engine.retryPolicy = RetryPolicy(delaysMs = listOf(400L, 400L, 400L))
        val id = engine.enqueue(entity("a.bin").copy(connections = 1))
        val seen = scope.recordStatuses(id)

        awaitStatus(id, DownloadStatus.COMPLETED)
        val flow = seen.filter { it == DownloadStatus.CONNECTING || it == DownloadStatus.DOWNLOADING }
        // Connecting, downloading, then connecting while the cut connection is redone, then downloading again.
        assertEquals(
            listOf(DownloadStatus.CONNECTING, DownloadStatus.DOWNLOADING, DownloadStatus.CONNECTING, DownloadStatus.DOWNLOADING),
            flow,
        )
    }

    @Test
    fun noNetworkParksTheDownloadInsteadOfFailingIt() = runBlocking<Unit> {
        val body = Random(29).nextBytes(MIB)
        val outage = Outage(FileServer(body))
        server.dispatcher = outage
        engine.retryPolicy = RetryPolicy(delaysMs = listOf(300L, 300L, 300L))
        val id = engine.enqueue(entity("a.bin"))
        val seen = scope.recordStatuses(id)

        // The connection failed because the network went away.
        withTimeout(TIMEOUT_MS) { while (outage.refused.get() < 1) kotlinx.coroutines.delay(5) }
        network.value = NetworkState.Offline
        awaitStatus(id, DownloadStatus.WAITING_FOR_NETWORK)
        kotlinx.coroutines.delay(RETRY_DELAYS.sum() * 3)
        assertEquals(DownloadStatus.WAITING_FOR_NETWORK, store.get(id)!!.status)

        outage.down = false
        network.value = NetworkState(connected = true, unmetered = true)
        awaitStatus(id, DownloadStatus.COMPLETED)
        assertFalse(DownloadStatus.FAILED in seen)
    }

    @Test
    fun aNetworkChangeEndsTheWaitBeforeARetry() = runBlocking<Unit> {
        val body = Random(31).nextBytes(MIB)
        val outage = Outage(FileServer(body))
        server.dispatcher = outage
        // A wait so long that only the network change can end it within the test.
        engine.retryPolicy = RetryPolicy(delaysMs = listOf(120_000L))
        val id = engine.enqueue(entity("a.bin"))
        withTimeout(TIMEOUT_MS) { while (outage.refused.get() < 1) kotlinx.coroutines.delay(5) }
        outage.down = false

        // Wi-Fi to mobile data, say: the next try may work, so it comes at once.
        network.value = NetworkState(connected = true, unmetered = false)
        withTimeout(10_000) { awaitStatus(id, DownloadStatus.COMPLETED) }
        assertArrayEquals(body, File(store.get(id)!!.finalPath!!).readBytes())
    }

    @Test
    fun pausingWhileItReconnectsStaysPaused() = runBlocking<Unit> {
        val outage = Outage(FileServer(Random(25).nextBytes(MIB)))
        server.dispatcher = outage
        engine.retryPolicy = RetryPolicy(delaysMs = listOf(300L, 300L, 300L))
        val id = engine.enqueue(entity("a.bin"))
        withTimeout(TIMEOUT_MS) { while (outage.refused.get() < 1) kotlinx.coroutines.delay(5) }

        engine.pause(id)
        outage.down = false
        kotlinx.coroutines.delay(RETRY_DELAYS.sum() * 3)
        assertEquals(DownloadStatus.PAUSED, store.get(id)!!.status)

        engine.resume(id)
        awaitStatus(id, DownloadStatus.COMPLETED)
    }

    @Test
    fun aServerThatNeverGetsFurtherIsGivenUpOn() = runBlocking<Unit> {
        // No resume support, and every response is cut short: each try starts over and gets
        // no further than the last, which must not count as progress.
        server.dispatcher = FileServer(Random(24).nextBytes(MIB), supportsRanges = false, disconnects = Int.MAX_VALUE)
        val id = engine.enqueue(entity("a.bin"))

        awaitStatus(id, DownloadStatus.FAILED)
        assertEquals(DownloadError.CONNECTION_LOST, store.get(id)!!.error)
    }

    @Test
    fun quickTorrentFileChoicesAreAllKept() = runBlocking<Unit> {
        // Changes to many files at once, from as many coroutines: each is made to the row as the
        // one before left it (none is lost to another written over it).
        val id = store.insert(
            entity("t").copy(kind = com.tailrace.app.domain.model.DownloadKind.TORRENT, status = DownloadStatus.PAUSED, torrentFilePriorities = "1".repeat(40)),
        )
        val skip = com.tailrace.app.domain.model.FilePriority.SKIP
        (0 until 40 step 2).map { i -> launch(Dispatchers.Default) { engine.setTorrentFiles(id, mapOf(i to skip)) } }.forEach { it.join() }

        val saved = store.get(id)!!
        for (i in 0 until 40) assertEquals("file $i", if (i % 2 == 0) skip else com.tailrace.app.domain.model.FilePriority.NORMAL, saved.priorityOf(i))
        // Left paused: a choice never starts a torrent that isn't a finished one.
        assertEquals(DownloadStatus.PAUSED, saved.status)
    }

    @Test
    fun aFileAskedForWhileATorrentIsSavedIsFetchedOnceSaved() = runBlocking<Unit> {
        // Its task ended finished, and it is being saved, when a file it skipped is asked for: it is
        // saved (Completed), then goes on to fetch that file instead of staying finished without it.
        val content = File(dir, "t-content").apply { writeText("x") }
        val id = store.insert(
            entity("t").copy(
                kind = com.tailrace.app.domain.model.DownloadKind.TORRENT,
                status = DownloadStatus.PUBLISHING,
                torrentFilePriorities = "10",
                finalPath = content.absolutePath,
                partLocation = dir.absolutePath,
            ),
        )
        network.value = NetworkState.Offline

        engine.setTorrentFiles(id, mapOf(1 to com.tailrace.app.domain.model.FilePriority.NORMAL))
        engine.start()

        // Saved (that clears where it was written), then on again: not left Completed. Read from the
        // row, not a list of statuses seen: Completed can pass between two reads of the list.
        val goneOn = withTimeout(TIMEOUT_MS) {
            var row = store.get(id)!!
            while (row.partLocation != null || row.status == DownloadStatus.PUBLISHING || row.status == DownloadStatus.COMPLETED) {
                delay(10)
                row = store.get(id)!!
            }
            row
        }
        assertEquals("11", goneOn.torrentFilePriorities)
        assertEquals(null, goneOn.completedAt)
    }

    @Test
    fun aSkipWhileATorrentIsSavedLeavesItFinished() = runBlocking<Unit> {
        val content = File(dir, "t-content").apply { writeText("x") }
        val id = store.insert(
            entity("t").copy(
                kind = com.tailrace.app.domain.model.DownloadKind.TORRENT,
                status = DownloadStatus.PUBLISHING,
                torrentFilePriorities = "11",
                finalPath = content.absolutePath,
            ),
        )
        network.value = NetworkState.Offline

        engine.setTorrentFiles(id, mapOf(1 to com.tailrace.app.domain.model.FilePriority.SKIP))
        engine.start()
        awaitStatus(id, DownloadStatus.COMPLETED)
        delay(300)

        assertEquals(DownloadStatus.COMPLETED, store.get(id)!!.status)
    }

    private fun pageMade(size: Int) = DownloadEntity(
        url = "blob:https://app.example/1", fileName = "export.csv", mimeType = "text/csv", category = FileCategory.OTHER,
        totalBytes = size.toLong(), downloadedBytes = size.toLong(), status = DownloadStatus.PAUSED,
        connections = 1, createdAt = 1, folder = "Download",
    )

    @Test
    fun aFileAPageMadeIsSavedAsAFinishedDownload() = runBlocking {
        val body = Random(5).nextBytes(300_000)
        val source = temp.newFile().apply { writeBytes(body) }
        val id = engine.addFile(pageMade(body.size), source)
        withTimeout(5_000) { while (store.get(id)?.status != DownloadStatus.COMPLETED) delay(10) }
        val done = store.get(id)!!
        assertArrayEquals(body, File(done.finalPath!!).readBytes())
        assertEquals(body.size.toLong(), done.downloadedBytes)
        assertFalse(source.exists())
        // Starting over would delete the only copy there is.
        engine.restart(id)
        engine.resume(id)
        delay(200)
        assertEquals(DownloadStatus.COMPLETED, store.get(id)!!.status)
        assertTrue(File(done.finalPath!!).exists())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aPagesFileThatCouldNotBeSavedIsSavedOnRetry() = runBlocking {
        publishFailure = java.io.IOException("folder gone")
        val body = Random(6).nextBytes(10_000)
        val id = engine.addFile(pageMade(body.size), temp.newFile().apply { writeBytes(body) })
        withTimeout(5_000) { while (store.get(id)?.status != DownloadStatus.FAILED) delay(10) }
        publishFailure = null
        engine.retry(id)
        withTimeout(5_000) { while (store.get(id)?.status != DownloadStatus.COMPLETED) delay(10) }
        assertArrayEquals(body, File(store.get(id)!!.finalPath!!).readBytes())
    }

    @Test
    fun aPagesFileIsNotTakenForACutOffCopyAsItsCopyEnds() = runBlocking {
        val body = Random(7).nextBytes(50)
        // The queue looks at the downloads all the while.
        val looking = scope.launch { while (true) { network.value = network.value.copy(unmetered = !network.value.unmetered); delay(1) } }
        val ids = (1..200).map { engine.addFile(pageMade(body.size), temp.newFile().apply { writeBytes(body) }) }
        withTimeout(20_000) { while (ids.any { store.get(it)?.let { d -> d.status != DownloadStatus.COMPLETED } == true }) delay(10) }
        looking.cancel()
        assertEquals(emptyList<Long>(), ids.filter { store.get(it) == null })
    }

    @Test
    fun aNewLinkIsNotAskedForWithTheCookiesOfClosedPrivateTabs() = runBlocking {
        val id = store.insertWithNextOrder(pageMade(10).copy(url = "https://a.example/f", browserSession = true, privateSession = "private-1"))
        network.value = network.value.copy(connected = false)
        engine.changeLink(id, "https://a.example/g", null, restart = false, privateSession = { it })
        assertEquals("private-1", store.get(id)!!.privateSession)
        engine.changeLink(id, "https://a.example/h", null, restart = false, privateSession = { null })
        assertNull(store.get(id)!!.privateSession)
        assertTrue(store.get(id)!!.browserSession)
    }

    @Test
    fun aPagesFileWhoseCopyWasCutOffIsRemoved() = runBlocking {
        val id = store.insertWithNextOrder(pageMade(10_000).copy(downloadedBytes = 0))
        engine.start()
        withTimeout(5_000) { while (store.get(id) != null) delay(10) }
    }

    private companion object {
        /** A short stand-in for the real schedule (0.5 s ... 15 min): three tries. */
        val RETRY_DELAYS = listOf(40L, 40L, 40L)
        const val MIB = 1 shl 20
        const val TIMEOUT_MS = 30_000L

        /** Enough downloads that the race the stress tests guard against showed up every time. */
        const val STRESS_ROUNDS = 150

        /** Enough releases against a lagging list that one was dropped every time before the fix. */
        const val LAGGING_ROUNDS = 40

        /** A released quarantine publishes a small file at once; this long means it was dropped. */
        const val RELEASE_TIMEOUT_MS = 5_000L
    }

    @Test
    fun aSecondDownloadWaitsForRoomOnAServerTheFirstOneFills() = runBlocking<Unit> {
        val body = Random(5).nextBytes(1_500_000)
        LimitedServer(body, limit = 1, bytesPerSecond = 500_000).use { limited ->
            maxSimultaneous.value = 2
            val first = engine.enqueue(entity("a").copy(url = limited.url("/a"), connections = 1))
            awaitStatus(first, DownloadStatus.DOWNLOADING)
            // Far more tries than it has retries, were each refusal a failure.
            val second = engine.enqueue(entity("b").copy(url = limited.url("/b"), connections = 1))

            awaitStatus(first, DownloadStatus.COMPLETED)
            assertTrue("${store.get(second)!!.status}", store.get(second)!!.status != DownloadStatus.FAILED)
            awaitStatus(second, DownloadStatus.COMPLETED)
            assertTrue("asked now and then, not hammered: ${limited.refused.get()}", limited.refused.get() in 1..5)
        }
    }

    @Test
    fun aCheckTheAppWasStoppedInIsNotShownForever() = runBlocking<Unit> {
        val id = store.insert(entity("a").copy(status = DownloadStatus.COMPLETED, verifyState = VerifyState.VERIFYING, expectedHash = "ab", computedHash = "ab"))
        engine.start()
        withTimeout(TIMEOUT_MS) { store.observeAll().first { it.first { d -> d.id == id }.verifyState != VerifyState.VERIFYING } }
        assertEquals(VerifyState.VERIFIED, store.get(id)!!.verifyState)
    }

    @Test
    fun aStartForLaterIsSetAgainWhenTheAppComesBack() = runBlocking<Unit> {
        val at = System.currentTimeMillis() + 3_600_000
        val id = store.insert(entity("a").copy(status = DownloadStatus.SCHEDULED, scheduledAt = at))
        engine.reconcileNow()
        assertTrue((id to at) in scheduledStarts)
    }

    @Test
    fun startingOverIsNotCutShortWithTheScreenThatAskedForIt() = runBlocking<Unit> {
        network.value = NetworkState(connected = false, unmetered = false)
        val id = store.insert(entity("a").copy(status = DownloadStatus.PAUSED, downloadedBytes = 500, partLocation = "/gone"))
        engine.reconcileNow()
        val asked = launch(kotlinx.coroutines.Dispatchers.Unconfined) { engine.restart(id) }
        asked.cancel()
        asked.join()
        val after = store.get(id)!!
        assertEquals(0L, after.downloadedBytes)
        assertNull(after.partLocation)
        assertTrue("${after.status}", after.status == DownloadStatus.QUEUED || after.status == DownloadStatus.WAITING_FOR_NETWORK)
    }

    @Test
    fun aHostStaysUntilWhatFollowsADownloadIsOver() = runBlocking<Unit> {
        val unpacking = java.util.concurrent.CountDownLatch(1)
        onCompleted = { unpacking.await() }
        server.dispatcher = FileServer(ByteArray(1_000))
        val id = engine.enqueue(entity("a.zip"))
        val host = scope.launch { engine.runHost() }
        awaitStatus(id, DownloadStatus.COMPLETED)
        delay(300)
        assertTrue("still unpacking", host.isActive)
        unpacking.countDown()
        withTimeout(TIMEOUT_MS) { host.join() }
    }

    private suspend fun addWith(name: String, status: DownloadStatus, order: Long, change: (DownloadEntity) -> DownloadEntity = { it }) =
        store.insert(change(entity(name).copy(status = status, queueOrder = order)))

    @Test
    fun pauseAllStopsWhatRunsOrWaitsAndNothingElse() = runBlocking<Unit> {
        val queued = addWith("a", DownloadStatus.QUEUED, 1)
        val running = addWith("b", DownloadStatus.DOWNLOADING, 2)
        val noNetwork = addWith("c", DownloadStatus.WAITING_FOR_NETWORK, 3)
        val scheduled = addWith("d", DownloadStatus.SCHEDULED, 4) { it.copy(scheduledAt = Long.MAX_VALUE) }
        val saving = addWith("e", DownloadStatus.PUBLISHING, 5)
        val done = addWith("f", DownloadStatus.COMPLETED, 6)

        engine.pauseAll()

        listOf(queued, running, noNetwork).forEach { assertEquals(DownloadStatus.PAUSED, store.get(it)!!.status) }
        assertEquals("keeps its time", DownloadStatus.SCHEDULED, store.get(scheduled)!!.status)
        assertEquals(DownloadStatus.PUBLISHING, store.get(saving)!!.status)
        assertEquals(DownloadStatus.COMPLETED, store.get(done)!!.status)
    }

    @Test
    fun pausingAllNeverStartsTheNextInLine() = runBlocking<Unit> {
        val file = FileServer(Random.nextBytes(400_000), throttleBytes = 5_000)
        server.dispatcher = file
        val first = engine.enqueue(entity("first.bin"))
        val second = engine.enqueue(entity("second.bin"))
        awaitStatus(first, DownloadStatus.DOWNLOADING)
        val statuses = scope.recordStatuses(second)
        withTimeout(TIMEOUT_MS) { while (statuses.isEmpty()) delay(5) }

        engine.pauseAll()
        delay(300)

        assertEquals(DownloadStatus.PAUSED, store.get(first)!!.status)
        assertEquals(listOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED), statuses.toList().takeLast(2))
        assertFalse(DownloadStatus.CONNECTING in statuses || DownloadStatus.DOWNLOADING in statuses)
    }

    @Test
    fun resumeAllStartsPausedDownloadsButNotFailedOnesOrFinishedTorrents() = runBlocking<Unit> {
        // Nothing may start: what counts here is who is put in line.
        network.value = NetworkState(connected = false, unmetered = false)
        val paused = addWith("a", DownloadStatus.PAUSED, 1)
        val failed = addWith("b", DownloadStatus.FAILED, 2)
        val finishedTorrent = addWith("c", DownloadStatus.PAUSED, 3) {
            it.copy(kind = com.tailrace.app.domain.model.DownloadKind.TORRENT, completedAt = 1, totalBytes = 10, downloadedBytes = 10)
        }

        engine.resumeAll()

        assertTrue(store.get(paused)!!.status in setOf(DownloadStatus.QUEUED, DownloadStatus.WAITING_FOR_NETWORK))
        assertEquals(DownloadStatus.FAILED, store.get(failed)!!.status)
        assertEquals(DownloadStatus.PAUSED, store.get(finishedTorrent)!!.status)
    }

    @Test
    fun resumingChosenOnesRetriesTheFailedAmongThem() = runBlocking<Unit> {
        network.value = NetworkState(connected = false, unmetered = false)
        val paused = addWith("a", DownloadStatus.PAUSED, 1)
        val failed = addWith("b", DownloadStatus.FAILED, 2) { it.copy(error = DownloadError.CONNECTION_LOST) }
        val other = addWith("c", DownloadStatus.PAUSED, 3)

        engine.resumeAll(listOf(paused, failed))

        val inLine = setOf(DownloadStatus.QUEUED, DownloadStatus.WAITING_FOR_NETWORK)
        assertTrue(store.get(paused)!!.status in inLine)
        assertTrue(store.get(failed)!!.status in inLine)
        assertNull(store.get(failed)!!.error)
        assertEquals("not chosen", DownloadStatus.PAUSED, store.get(other)!!.status)
    }

    @Test
    fun pauseAllLeavesAFinishedTorrentThatWaitsToShare() = runBlocking<Unit> {
        val torrent = addWith("t", DownloadStatus.WAITING_FOR_VPN, 1) {
            it.copy(kind = com.tailrace.app.domain.model.DownloadKind.TORRENT, completedAt = 1, totalBytes = 10, downloadedBytes = 10)
        }

        engine.pauseAll()
        assertEquals("Resume all would leave it paused", DownloadStatus.WAITING_FOR_VPN, store.get(torrent)!!.status)

        engine.pauseAll(listOf(torrent))
        assertEquals("chosen by hand", DownloadStatus.PAUSED, store.get(torrent)!!.status)
    }
}
