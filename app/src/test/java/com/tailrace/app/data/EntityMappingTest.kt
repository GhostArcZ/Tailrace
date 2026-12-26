package com.tailrace.app.data

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.repository.toDomain
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import org.junit.Assert.assertEquals
import org.junit.Test

class EntityMappingTest {
    private fun entity(kind: DownloadKind, connections: Int) = DownloadEntity(
        url = "https://example.com/v",
        fileName = "clip.mp4",
        mimeType = "video/mp4",
        category = FileCategory.VIDEO,
        status = DownloadStatus.DOWNLOADING,
        connections = connections,
        createdAt = 0,
        folder = "Download",
        kind = kind,
    )

    @Test
    fun aStreamShowsTheConnectionsItReallyUses() {
        assertEquals(8, entity(DownloadKind.STREAM, 16).toDomain(live = null).connections)
        assertEquals(4, entity(DownloadKind.STREAM, 4).toDomain(live = null).connections)
    }

    @Test
    fun aFileShowsTheConnectionsChosen() {
        assertEquals(16, entity(DownloadKind.FILE, 16).toDomain(live = null).connections)
    }
}
