package com.tailrace.app.ui.browser

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.stream.ManifestFetcher
import com.tailrace.app.engine.stream.StreamAddress
import com.tailrace.app.engine.stream.StreamLoader
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Streams whose addresses don't say what they are, and reads that fail once. */
class StreamAddressDetectionTest {
    private val server = MockWebServer()
    private val media = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST\n"
    private val dash = """<MPD type="static" mediaPresentationDuration="PT2S"><Period><AdaptationSet mimeType="video/mp4">
        <Representation id="v" bandwidth="1" codecs="avc1.4d401e"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet></Period></MPD>"""

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    @Test
    fun addressesThatMayBeStreams() {
        listOf(
            "https://cdn.example/v/master.m3u8",
            "https://cdn.example/v/master.m3u8/",
            "https://cdn.example/v/master.m3u8;jsessionid=1",
            "https://media.example/video.ism/Manifest(format=m3u8-aapl)",
            "https://media.example/video.ism/Manifest(format=mpd-time-csf)",
            "https://cdn.example/v.m3u8/index",
            "https://cdn.example/list.m3u",
            "https://api.example/stream?id=4&format=hls",
            "https://api.example/play?type=DASH",
        ).forEach { assertTrue(it, StreamAddress.mightBeStream(it)) }
        listOf(
            "https://cdn.example/v.m3u8/seg1.ts",
            "https://cdn.example/v.mpd/chunk-1.m4s",
            "https://example.com/watch?v=1",
            "https://api.example/stream?id=4&format=json",
        ).forEach { assertFalse(it, StreamAddress.mightBeStream(it)) }
        assertTrue(StreamAddress.isHls("https://media.example/video.ism/Manifest(format=m3u8-aapl)"))
        assertTrue(StreamAddress.isDash("https://media.example/video.ism/Manifest(format=mpd-time-csf)"))
    }

    @Test
    fun aStreamWithAnAddressThatSaysNothingIsToldApartByItsContent() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/api/hls" -> MockResponse.Builder().body(media).build()
                "/api/dash" -> MockResponse.Builder().body(dash).build()
                "/api/page" -> MockResponse.Builder().body("<html></html>").build()
                else -> MockResponse.Builder().code(503).build()
            }
        }
        val loader = StreamLoader(OkHttpClient())
        assertTrue(loader.look(server.url("/api/hls?format=hls").toString(), null).parts.usable)
        assertTrue(loader.look(server.url("/api/dash?format=dash").toString(), null).parts.usable)
        val page = loader.look(server.url("/api/page?format=hls").toString(), null).parts
        assertFalse(page.usable)
        assertFalse(page.failed)
        // An error answer may pass: it is a failure, to be tried again.
        assertTrue(loader.look(server.url("/api/down?format=hls").toString(), null).parts.failed)
    }

    @Test
    fun aStreamRequestCarriesThePagesOrigin() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse.Builder().body(media).build()
        }
        ManifestFetcher(OkHttpClient()).fetch(server.url("/a.m3u8").toString(), BrowserSession("UA", "https://www.site.example:8443/watch/1", null))
        assertEquals("https://www.site.example:8443", server.takeRequest().headers["Origin"])
    }
}
