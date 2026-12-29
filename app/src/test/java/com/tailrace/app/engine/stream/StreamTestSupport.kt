package com.tailrace.app.engine.stream

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okio.Buffer
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Serves bytes by path, with `Range`, and records every request. [fail] can answer a path with an
 * error status instead, a chosen number of times.
 */
class HlsServer(private val content: MutableMap<String, ByteArray> = HashMap()) : Dispatcher() {
    val requests = CopyOnWriteArrayList<String>()

    /** The same requests with their query: `/v/media.m3u8?t=1`. */
    val urls = CopyOnWriteArrayList<String>()
    private val failures = HashMap<String, Pair<Int, AtomicInteger>>()

    /** Every answer waits this long first: keeps a download running long enough to pause it. */
    @Volatile var delayMs: Long = 0

    /** Off: a server that sends the whole file whatever range is asked for. */
    @Volatile var ranges = true

    /** On: any request for a range is refused with this, a plain one is served. */
    @Volatile var refuseRanges: Int? = null

    /** How far a range starts after the one asked for: a server that answers with other bytes. */
    @Volatile var rangesOffBy = 0

    /** Paths whose bytes come a few at a time. */
    val trickling = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** The bytes sent as bodies, by path. */
    val sent = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun put(path: String, bytes: ByteArray) {
        content[path] = bytes
    }

    fun put(path: String, text: String) = put(path, text.toByteArray())

    /** Mounts a fixture folder (`ts`, `fmp4`, ...) under [path]: every file in it. */
    fun mount(path: String, fixtureDir: String, names: List<String>) {
        names.forEach { put("$path/$it", HlsFixtures.bytes("$fixtureDir/$it")) }
    }

    /** Answers [path] with [code] for the next [times] requests. */
    fun fail(path: String, code: Int, times: Int = 1) {
        failures[path] = code to AtomicInteger(times)
    }

    private val slow = HashMap<String, Long>()

    /** Answers [path] only after [ms]: a server that hangs. */
    fun slow(path: String, ms: Long) {
        slow[path] = ms
    }

    private val cut = HashSet<String>()

    /** Every answer to [path] is cut off partway through its body: a server that never gets to the end. */
    fun cut(path: String) {
        cut += path
    }

    /** When set, only `?t=[token]` links are served (a master playlist needs none); others get 403, as expired ones do. */
    @Volatile var token: String? = null

    private val afterwards = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()

    /** Runs [action] once, when [path] is asked for, after the answer to that request is settled. */
    fun after(path: String, action: () -> Unit) {
        afterwards[path] = action
    }

    fun requestsFor(prefix: String) = requests.filter { it.startsWith(prefix) }

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse =
        answer(request).also { afterwards.remove(request.url.encodedPath)?.invoke() }

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        requests += path
        urls += path + (request.url.encodedQuery?.let { "?$it" } ?: "")
        failures[path]?.let { (code, left) -> if (left.getAndDecrement() > 0) return MockResponse.Builder().code(code).build() }
        token?.let { if (!path.endsWith("/master.m3u8") && request.url.queryParameter("t") != it) return MockResponse.Builder().code(403).build() }
        val body = content[path] ?: return MockResponse.Builder().code(404).build()
        if (request.method == "HEAD") return MockResponse.Builder().code(200).addHeader("Content-Length", body.size.toString()).build()
        val range = request.headers["Range"]
        refuseRanges?.let { if (range != null) return MockResponse.Builder().code(it).build() }
        if (range != null && ranges) {
            val (a, b) = range.removePrefix("bytes=").split('-')
            val start = a.toInt() + rangesOffBy
            val end = if (b.isEmpty()) body.size - 1 else minOf(b.toInt(), body.size - 1)
            sent.merge(path, end + 1L - start, Long::plus)
            return MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes $start-$end/${body.size}")
                .body(Buffer().write(body.copyOfRange(start, end + 1))).build()
        }
        sent.merge(path, body.size.toLong(), Long::plus)
        return MockResponse.Builder().code(200).headersDelay(slow[path] ?: delayMs, java.util.concurrent.TimeUnit.MILLISECONDS).body(Buffer().write(body))
            .apply { if (path in trickling) throttleBody(5, 10, java.util.concurrent.TimeUnit.MILLISECONDS) }
            .apply { if (path in cut) onResponseBody(mockwebserver3.SocketEffect.CloseSocket()) }
            .build()
    }
}

/** Joins the input files into the output, so a test can see exactly what the task handed over. */
class RecordingRemuxer(private val failWith: IOException? = null) : Remuxer {
    /** Per call, per input: all of its files joined. */
    val calls = CopyOnWriteArrayList<List<ByteArray>>()

    /** Per call, per input: how many files it was given (more than one where the stream had discontinuities). */
    val fileCounts = CopyOnWriteArrayList<List<Int>>()

    /** Per call, per input: the files' bytes, one entry per file. */
    val files = CopyOnWriteArrayList<List<List<ByteArray>>>()

    override fun mux(inputs: List<List<File>>, output: FileDescriptor) {
        val bytes = inputs.map { input -> input.map { it.readBytes() } }
        files.add(bytes)
        fileCounts += inputs.map { it.size }
        calls += bytes.map { chunks -> chunks.fold(ByteArray(0)) { a, b -> a + b } }
        failWith?.let { throw it }
        // Not closed: the descriptor belongs to the caller.
        val out = FileOutputStream(output)
        bytes.forEach { chunks -> chunks.forEach { out.write(it) } }
        out.flush()
    }
}

/** Joins growing files into the output as they come in, and like [RecordingRemuxer] when asked for whole ones. */
class GrowingRemuxer(private val failWith: IOException? = null) : Remuxer {
    val whole = RecordingRemuxer()

    /** How many times it was asked to combine files that still grow, and what came of the last one. */
    val started = AtomicInteger()
    val read = java.util.concurrent.atomic.AtomicLong()

    override fun mux(inputs: List<List<File>>, output: FileDescriptor) = whole.mux(inputs, output)

    override fun muxGrowing(inputs: List<List<GrowingFile>>, output: FileDescriptor): Boolean {
        started.incrementAndGet()
        read.set(0)
        val out = FileOutputStream(output)
        val buffer = ByteArray(7_000)
        for (file in inputs.flatten()) {
            var at = 0L
            while (true) {
                val n = file.readAt(at, buffer, 0, buffer.size)
                if (n < 0) break
                out.write(buffer, 0, n)
                file.read(at, n)
                at += n
                read.addAndGet(n.toLong())
            }
        }
        failWith?.let { throw it }
        return true
    }
}
