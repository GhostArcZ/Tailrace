package com.tailrace.app.engine.stream

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class StreamAddressTest {
    @Test
    fun aRepresentationRoundTrips() {
        val link = StreamAddress.withRepresentation("https://h.example/m.mpd#old", "video 1/hd")
        assertEquals("video 1/hd", StreamAddress.representationOf(link))
    }

    @Test
    fun aBrokenEscapeNamesNoRepresentation() {
        assertNull(StreamAddress.representationOf("https://h.example/m.mpd#rep=%zz"))
        assertNull(StreamAddress.representationOf("https://h.example/m.mpd"))
    }

    @Test
    fun anAddressOkHttpCantUseIsNeitherReadNorThrown() = runTest {
        val loader = StreamLoader(OkHttpClient())
        // Not an http(s) address at all: OkHttp refuses to build the request.
        assertFalse(loader.look("ftp://h.example/a.m3u8", null).parts.usable)
        assertFalse(loader.look("ftp://h.example/a.mpd", null).parts.usable)
        assertEquals(StreamProbe.Unreachable, loader.probe("ftp://h.example/a.m3u8", null))
    }
}
