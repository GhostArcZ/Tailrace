package com.tailrace.app.data

import android.app.Application
import androidx.room.Room
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.repository.RoomBookmarksRepository
import com.tailrace.app.data.repository.RoomBrowserHistoryRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A page chooses its own address and title: neither may keep the history or the bookmarks from being read again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PagesKeptTest {
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a very long title is cut and a very long address isn't kept`() = runBlocking {
        val history = RoomBrowserHistoryRepository(db, time = { 1 })
        history.record("https://e.example/a", "t".repeat(3_000_000))
        history.record("https://e.example/" + "b".repeat(3_000_000), "Long")
        val kept = history.entries.first().single()
        assertEquals("https://e.example/a", kept.url)
        assertEquals(500, kept.title.length)

        val bookmarks = RoomBookmarksRepository(db, time = { 1 })
        bookmarks.add("https://e.example/a", "t".repeat(3_000_000))
        assertEquals(500, bookmarks.bookmarks.first().single().title.length)
    }

    @Test
    fun `an entry whose address names a place on the page can be taken off`() = runBlocking {
        val history = RoomBrowserHistoryRepository(db, time = { 1 })
        history.record("https://e.example/a#part", "A")
        history.record("https://e.example/b", "B")
        history.remove(history.entries.first().single { it.title == "A" }.url)
        assertEquals(listOf("B"), history.entries.first().map { it.title })
    }
}
