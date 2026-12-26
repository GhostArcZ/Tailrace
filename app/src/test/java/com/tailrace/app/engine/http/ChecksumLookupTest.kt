package com.tailrace.app.engine.http

import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.Organize
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ChecksumLookupTest {
    private val server = MockWebServer()
    private val sha = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    @Test
    fun aSha256sumLineNamingTheFileIsFound() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/iso/disk.iso.sha256" -> MockResponse.Builder().body("0000000000000000000000000000000000000000000000000000000000000000  other.iso\n$sha  disk.iso\n").build()
                else -> MockResponse.Builder().code(404).build()
            }
        }
        val found = ChecksumLookup(OkHttpClient()).find(server.url("/iso/disk.iso?token=1").toString(), "disk.iso", null)
        assertEquals(HashAlgorithm.SHA256, found?.algorithm)
        assertEquals(sha, found?.hex)
    }

    @Test
    fun nothingPublishedIsNothingFound() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse.Builder().code(404).build()
        }
        assertNull(ChecksumLookup(OkHttpClient()).find(server.url("/a.zip").toString(), "a.zip", null))
    }

    @Test
    fun aFileOfSeveralHashesNamingAnotherFileGivesNone() {
        assertNull(ChecksumLookup.parse("$sha  one.iso\n$sha  two.iso", "three.iso", HashAlgorithm.SHA256))
        assertEquals(sha, ChecksumLookup.parse(sha, "x", HashAlgorithm.SHA256))
        assertEquals(sha, ChecksumLookup.parse("SHA256 (disk.iso) = $sha", "disk.iso", HashAlgorithm.SHA256))
    }

    @Test
    fun theLineForThisVeryFileIsUsedNotOneWhoseNameContainsIt() {
        val other = "a".repeat(64)
        // "mydisk.iso" and "disk.iso.torrent" contain "disk.iso" but are other files.
        val gnu = "$other  mydisk.iso\n$other *disk.iso.torrent\n$sha  disk.iso"
        assertEquals(sha, ChecksumLookup.parse(gnu, "disk.iso", HashAlgorithm.SHA256))
        val bsd = "SHA256 (mydisk.iso) = $other\nSHA256 (disk.iso) = $sha"
        assertEquals(sha, ChecksumLookup.parse(bsd, "disk.iso", HashAlgorithm.SHA256))
        assertEquals("a path before the name", sha, ChecksumLookup.parse("$other  ./x/mydisk.iso\n$sha  ./x/disk.iso", "disk.iso", HashAlgorithm.SHA256))
    }

    @Test
    fun foldersByTypeAndBySite() {
        assertEquals("Videos", Organize.BY_TYPE.subFolder(FileCategory.VIDEO, "https://a.example/x.mp4"))
        assertNull(Organize.BY_TYPE.subFolder(FileCategory.OTHER, "https://a.example/x.bin"))
        assertEquals("cdn.example.org", Organize.BY_SITE.subFolder(FileCategory.VIDEO, "https://www.CDN.example.org:8443/x?y=1"))
        assertNull(Organize.OFF.subFolder(FileCategory.VIDEO, "https://a.example/x.mp4"))
    }
}
