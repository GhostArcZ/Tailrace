package com.tailrace.app.ui.newdownload

import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.stream.StreamContainer
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQuality
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadNamesTest {
    private fun file(name: String, fromServer: Boolean = false) = ProbeResult(
        finalUrl = "https://cdn.example.com/$name",
        fileName = name,
        category = FileCategory.VIDEO,
        mimeType = "video/mp4",
        totalBytes = 1_000,
        resumable = true,
        etag = null,
        lastModified = null,
        nameFromServer = fromServer,
    )

    private val stream = StreamInfo(
        manifestUrl = "https://cdn.example.com/v/master.m3u8",
        qualities = listOf(StreamQuality("720p", "https://cdn.example.com/v/720.m3u8", null, 1_000_000, 1280, 720)),
        durationSec = 60.0,
        container = StreamContainer.TRANSPORT_STREAM,
        audioOnly = false,
        fileName = "v.mp4",
    )

    @Test
    fun aVideoPickedFromThePageIsNamedAfterIt() {
        assertEquals("Lecture 3 - Sorting.mp4", DownloadNames.forFile(file("720p.mp4"), "Lecture 3: Sorting"))
        assertEquals("Lecture 3 - Sorting.webm", DownloadNames.forFile(file("a8f3c1.webm"), "Lecture 3: Sorting"))
        assertEquals("Lecture 3 - Sorting.mp4", DownloadNames.forStream(stream, "Lecture 3: Sorting"))
    }

    @Test
    fun slashesAndColonsInATitleDontCutTheName() {
        assertEquals("Part 1 - 3 - Intro.mp4", DownloadNames.forStream(stream, "Part 1/3: Intro"))
        assertEquals("AC - DC live.mp4", DownloadNames.forFile(file("x.mp4"), "AC/DC live"))
    }

    @Test
    fun aNameTheServerGaveIsKept() {
        assertEquals("Holiday 2024.mp4", DownloadNames.forFile(file("Holiday 2024.mp4", fromServer = true), "Some page"))
    }

    @Test
    fun anythingElseKeepsTheNameOfItsLink() {
        // A long-pressed link or a file a page started: no video title.
        assertEquals("720p.mp4", DownloadNames.forFile(file("720p.mp4"), null))
        assertEquals("v.mp4", DownloadNames.forStream(stream, null))
        assertEquals("720p.mp4", DownloadNames.forFile(file("720p.mp4"), "  "))
    }
}
