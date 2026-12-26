package com.tailrace.app.data

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.repository.UnchangedRows
import com.tailrace.app.data.repository.toDomain
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.LiveStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class UnchangedRowsTest {
    private val rows = UnchangedRows()

    private fun entity(id: Long, status: DownloadStatus = DownloadStatus.COMPLETED) = DownloadEntity(
        id = id,
        url = "https://example.com/$id",
        fileName = "$id.bin",
        category = FileCategory.OTHER,
        status = status,
        connections = 4,
        folder = "Download",
        createdAt = 0,
    )

    private fun of(list: List<DownloadEntity>, live: Map<Long, LiveStats> = emptyMap()): List<Download> =
        rows.of(list) { d -> listOf(live[d.id]) to { d.toDomain(live[d.id]) } }

    private fun moving(bytes: Long) = LiveStats(bytesPerSecond = 10, etaSeconds = 1, downloadedBytes = bytes)

    @Test
    fun `only the row that moved is made again`() {
        val first = of(listOf(entity(1), entity(2, DownloadStatus.DOWNLOADING)), mapOf(2L to moving(5)))
        // As the database hands it over after a write: equal, but new objects.
        val second = of(listOf(entity(1), entity(2, DownloadStatus.DOWNLOADING)), mapOf(2L to moving(6)))
        assertSame(first[0], second[0])
        assertNotSame(first[1], second[1])
        assertEquals(6, second[1].downloadedBytes)
    }

    @Test
    fun `a row that changed, left or came back is as it is now`() {
        of(listOf(entity(1), entity(2)))
        assertEquals(DownloadStatus.PAUSED, of(listOf(entity(2, DownloadStatus.PAUSED))).single().status)
        assertEquals(listOf(1L, 2L), of(listOf(entity(1), entity(2))).map { it.id })
        assertEquals(emptyList<Download>(), of(emptyList()))
    }
}
