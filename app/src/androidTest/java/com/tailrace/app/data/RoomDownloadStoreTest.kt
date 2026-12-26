package com.tailrace.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.LinkHistoryEntity
import com.tailrace.app.data.db.RetryingRowsCallback
import com.tailrace.app.data.db.RoomDownloadStore
import com.tailrace.app.data.db.SegmentEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.LinkReason
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real Room store on a device: what the engine relies on to resume after process death. */
@RunWith(AndroidJUnit4::class)
class RoomDownloadStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "store-test.db"
    private lateinit var db: AppDatabase

    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, name).build()

    @Before
    fun setUp() {
        context.deleteDatabase(name)
        db = open()
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(name)
    }

    private fun entity() = DownloadEntity(
        url = "https://example.com/big.iso",
        fileName = "big.iso",
        category = FileCategory.ARCHIVE,
        totalBytes = 300,
        status = DownloadStatus.DOWNLOADING,
        resumable = true,
        connections = 3,
        createdAt = 1L,
        folder = "Download/Tailrace",
    )

    private fun plan(id: Long) = listOf(
        SegmentEntity(id, 0, 0, 99),
        SegmentEntity(id, 1, 100, 199),
        SegmentEntity(id, 2, 200, 299),
    )

    @Test
    fun aDownloadSavedAsRetryingByAnOlderVersionGoesBackInTheQueue() = runBlocking {
        val store = RoomDownloadStore(db)
        val id = store.insert(entity())
        // As an older version left it: a status that no longer exists.
        db.openHelper.writableDatabase.execSQL("UPDATE downloads SET status = 'RETRYING' WHERE id = $id")
        db.close()

        db = Room.databaseBuilder(context, AppDatabase::class.java, name).addCallback(RetryingRowsCallback).build()
        assertEquals(DownloadStatus.QUEUED, RoomDownloadStore(db).get(id)!!.status)
    }

    @Test
    fun savedProgressSurvivesReopeningTheDatabase() = runBlocking {
        val store = RoomDownloadStore(db)
        val id = store.insert(entity())
        store.replaceSegments(id, plan(id))
        store.saveProgress(id, longArrayOf(100, 40, 7))

        // Like a process death: close, open again, read back.
        db.close()
        db = open()
        val reopened = RoomDownloadStore(db)
        assertEquals(listOf(100L, 40L, 7L), reopened.segments(id).sortedBy { it.idx }.map { it.written })
        assertEquals(147L, reopened.get(id)?.downloadedBytes)
        assertTrue(reopened.segments(id).first { it.idx == 0 }.isComplete)
    }

    @Test
    fun replacingTheSegmentPlanDropsTheOldOne() = runBlocking {
        val store = RoomDownloadStore(db)
        val id = store.insert(entity())
        store.replaceSegments(id, plan(id))
        store.replaceSegments(id, listOf(SegmentEntity(id, 0, 0, 299)))
        assertEquals(listOf(SegmentEntity(id, 0, 0, 299)), store.segments(id))
    }

    @Test
    fun deletingADownloadDeletesItsSegmentsAndLinks() = runBlocking {
        val store = RoomDownloadStore(db)
        val id = store.insert(entity())
        store.replaceSegments(id, plan(id))
        store.addLink(LinkHistoryEntity(downloadId = id, url = "https://mirror.example/big.iso", addedAt = 2, reason = LinkReason.entries.first()))

        store.delete(id)
        assertNull(store.get(id))
        assertTrue(store.segments(id).isEmpty())
        assertTrue(db.downloadDao().observeLinks(id).first().isEmpty())
    }

    @Test
    fun updateIsAtomicAndSkipsNoOps() = runBlocking {
        val store = RoomDownloadStore(db)
        val id = store.insert(entity())
        val paused = store.update(id) { it.copy(status = DownloadStatus.PAUSED) }
        assertEquals(DownloadStatus.PAUSED, paused?.status)
        assertEquals(DownloadStatus.PAUSED, store.get(id)?.status)
        assertNull(store.update(id + 1) { it.copy(status = DownloadStatus.FAILED) })
    }
}
