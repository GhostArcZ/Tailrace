package com.tailrace.app.ui.details

import com.tailrace.app.domain.model.TorrentFile
import org.junit.Assert.assertEquals
import org.junit.Test

class FileChooserTest {
    @Test
    fun filesAreFoundByAnyWordsOfTheirPath() {
        val files = listOf("Show/Season 1/e01.mkv", "Show/Season 2/e01.mkv", "Show/cover.jpg").mapIndexed { i, path -> TorrentFile(index = i, path = path, sizeBytes = 1) }
        assertEquals(files, filesNamed(files, "  "))
        assertEquals(listOf(1), filesNamed(files, "e01 SEASON 2").map { it.index })
        assertEquals(listOf(2), filesNamed(files, "cover").map { it.index })
    }
}
