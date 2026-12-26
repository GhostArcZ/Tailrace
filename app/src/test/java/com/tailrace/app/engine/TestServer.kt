package com.tailrace.app.engine

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A file server for engine tests. Honors `Range` (when [supportsRanges]) and `If-Range`
 * against [etag]; a mismatched `If-Range` gets the whole file with 200, as RFC 9110 requires.
 */
class FileServer(
    var body: ByteArray,
    var etag: String = "\"v1\"",
    private val supportsRanges: Boolean = true,
    /** The first N body responses drop the connection partway through. */
    disconnects: Int = 0,
    /** Bytes per 100 ms per response, to keep downloads running long enough to pause them. */
    var throttleBytes: Long? = null,
    /** Send headers, then stop sending the body. */
    var stallBody: Boolean = false,
) : Dispatcher() {
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val remainingDisconnects = AtomicInteger(disconnects)

    val gets: List<RecordedRequest> get() = requests.filter { it.method == "GET" }

    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        if (request.method == "HEAD") {
            return MockResponse.Builder()
                .code(200)
                .addHeader("Content-Length", body.size.toString())
                .apply { if (supportsRanges) addHeader("Accept-Ranges", "bytes") }
                .addHeader("ETag", etag)
                .build()
        }
        val range = request.headers["Range"]
        val ifRange = request.headers["If-Range"]
        if (supportsRanges && range != null && (ifRange == null || ifRange == etag)) {
            val (start, end) = parse(range)
            val last = if (end < 0) body.size - 1L else minOf(end, body.size - 1L)
            val slice = body.copyOfRange(start.toInt(), (last + 1).toInt())
            return withEffects(
                MockResponse.Builder()
                    .code(206)
                    .addHeader("Content-Range", "bytes $start-$last/${body.size}")
                    .addHeader("ETag", etag)
                    .body(Buffer().write(slice)),
                slice.size,
            ).build()
        }
        return withEffects(MockResponse.Builder().code(200).addHeader("ETag", etag).body(Buffer().write(body)), body.size).build()
    }

    private fun withEffects(builder: MockResponse.Builder, size: Int): MockResponse.Builder {
        throttleBytes?.let { builder.throttleBody(it, THROTTLE_PERIOD_MS, TimeUnit.MILLISECONDS) }
        if (stallBody) builder.onResponseBody(SocketEffect.Stall)
        if (size > DISCONNECT_MIN_BYTES && remainingDisconnects.getAndDecrement() > 0) {
            builder.onResponseBody(SocketEffect.CloseSocket())
        }
        return builder
    }

    private fun parse(range: String): Pair<Long, Long> {
        val spec = range.removePrefix("bytes=")
        val start = spec.substringBefore('-').toLong()
        val end = spec.substringAfter('-').ifEmpty { "-1" }.toLong()
        return start to end
    }

    private companion object {
        const val DISCONNECT_MIN_BYTES = 1024
        const val THROTTLE_PERIOD_MS = 100L
    }
}

/** Serves different files (or the same file from two "hosts") by path. */
class RoutingServer(private val routes: Map<String, FileServer>) : Dispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse =
        routes[request.url.encodedPath]?.dispatch(request) ?: MockResponse.Builder().code(404).build()
}
