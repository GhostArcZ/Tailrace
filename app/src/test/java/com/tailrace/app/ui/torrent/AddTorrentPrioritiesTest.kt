package com.tailrace.app.ui.torrent

import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import org.junit.Assert.assertEquals
import org.junit.Test

class AddTorrentPrioritiesTest {
    @Test
    fun eachPriorityGoesToItsFileIndexPastPaddingFiles() {
        // A hybrid torrent: padding files at 1 and 3 are never listed.
        val files = listOf(
            TorrentFile(0, "a.mkv", 10, priority = FilePriority.HIGH),
            TorrentFile(2, "b.mkv", 10, priority = FilePriority.SKIP),
            TorrentFile(4, "c.mkv", 10, priority = FilePriority.LOW),
        )
        assertEquals("21013", prioritiesByIndex(files))
    }

    @Test
    fun noFilesNoPriorities() {
        assertEquals("", prioritiesByIndex(emptyList()))
    }
}
