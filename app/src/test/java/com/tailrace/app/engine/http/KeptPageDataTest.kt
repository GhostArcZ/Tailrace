package com.tailrace.app.engine.http

import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.domain.model.BrowserSession
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

class KeptPageDataTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                return if (request.method == "POST") {
                    MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 0-0/5000000").addHeader("Content-Type", "video/mp4").body("x").build()
                } else {
                    MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>").build()
                }
            }
        }
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun client(kept: KeptPageData) = OkHttpClient.Builder().addInterceptor(kept.interceptor).build()

    private fun KeptPageData.get(url: String): Response = client(this).newCall(Request.Builder().url(url).build()).execute()

    @Test
    fun aKeptPlaylistIsReadLikeAnyOther() {
        val kept = KeptPageData(null)
        val url = kept.playlist("#EXTM3U\nhttps://cdn.example/1.ts", "site.example", dash = false, private = false)
        assertEquals("the same text, the same address", url, kept.playlist("#EXTM3U\nhttps://cdn.example/1.ts", "site.example", dash = false, private = false))
        kept.get(url).use {
            assertEquals(200, it.code)
            assertEquals("#EXTM3U\nhttps://cdn.example/1.ts", it.body.string())
            assertEquals(url, it.request.url.toString())
        }
        assertEquals("one never kept has run out", 410, kept.get(url.replace(Regex("[0-9a-f]{32}"), "0".repeat(32))).use { it.code })
        assertTrue("no server was asked", asked.isEmpty())
    }

    @Test
    fun whatPrivatePagesGaveGoesWithThemUnlessItIsBeingDownloaded() {
        val kept = KeptPageData(temp.newFolder())
        val open = kept.playlist("#EXTM3U\n1", "a", dash = false, private = false)
        val seen = kept.playlist("#EXTM3U\n2", "a", dash = false, private = true)
        val running = kept.playlist("#EXTM3U\n3", "a", dash = false, private = true)
        kept.forgetPrivate(inUse = listOf(running, "https://example.com/a.mp4"))
        assertEquals(200, kept.get(open).use { it.code })
        assertEquals(410, kept.get(seen).use { it.code })
        assertEquals(200, kept.get(running).use { it.code })
    }

    @Test
    fun whatIsDownloadedOutlivesTheAppAndNothingElseDoes() {
        val dir = temp.newFolder()
        val kept = KeptPageData(dir)
        val saved = kept.playlist("#EXTM3U\n1", "a", dash = false, private = false)
        val seen = kept.playlist("#EXTM3U\n2", "a", dash = false, private = false)
        val private = kept.playlist("#EXTM3U\n3", "a", dash = false, private = true)
        kept.persist(saved)
        kept.persist(private)
        kept.persist("https://example.com/a.mp4")

        assertEquals(1, dir.listFiles()!!.size)
        val later = KeptPageData(dir)
        assertEquals("#EXTM3U\n1", later.get(saved).use { it.body.string() })
        assertEquals(410, later.get(seen).use { it.code })
        assertEquals("a private tab's is never written", 410, later.get(private).use { it.code })
    }

    @Test
    fun aFormsLinkIsAskedForWithTheForm() = runBlocking {
        val kept = KeptPageData(null)
        val link = kept.form(server.url("/get/post.mp4").toString(), "op=download2&id=7", private = false)
        val session = BrowserSession("agent", "https://site.example/page?x=1")

        val outcome = HttpProber(client(kept)).probe(link, session) as ProbeOutcome.Success

        assertEquals("video/mp4", outcome.result.mimeType)
        assertEquals(5_000_000L, outcome.result.totalBytes)
        assertEquals(link, outcome.result.finalUrl)
        assertEquals("never asked for without the form", listOf("POST"), asked.map { it.method })
        assertEquals("op=download2&id=7", asked.single().body?.utf8())
        assertEquals("https://site.example", asked.single().headers["Origin"])
        assertEquals("bytes=0-0", asked.single().headers["Range"])
    }

    @Test
    fun aFormsMarkOnAnotherLinkSendsNothing() {
        val kept = KeptPageData(null)
        val mark = kept.form(server.url("/a").toString(), "secret=1", private = false).substringAfter('#')
        assertEquals(410, kept.get(server.url("/b").toString() + "#" + mark).use { it.code })
        assertTrue(asked.isEmpty())
        // An ordinary link with a fragment is as ever.
        assertFalse(kept.get(server.url("/c").toString() + "#top").use { it.request.method == "POST" })
    }
}
