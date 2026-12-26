package com.tailrace.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.repository.RoomBrowserHistoryRepository
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
class RoomBrowserHistoryTest {
    private lateinit var db: AppDatabase
    private val now = AtomicLong(1_000)
    private lateinit var history: RoomBrowserHistoryRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        history = RoomBrowserHistoryRepository(db, TimeSource { now.getAndAdd(10) })
    }

    @After
    fun tearDown() = db.close()

    private suspend fun urls() = history.entries.first().map { it.url }

    @Test
    fun visitsAreListedNewestFirst() = runBlocking {
        history.record("https://a.example/", "A")
        history.record("https://b.example/", "B")
        assertEquals(listOf("https://b.example/", "https://a.example/"), urls())
        assertEquals("B", history.entries.first().first().title)
        assertEquals("b.example", history.entries.first().first().host)
    }

    @Test
    fun visitingAgainMovesItToTheTopAndUpdatesTheTitle() = runBlocking {
        history.record("https://a.example/", "Old")
        history.record("https://b.example/", "B")
        history.record("https://a.example/#section", "New")
        assertEquals(listOf("https://a.example/", "https://b.example/"), urls())
        assertEquals("New", history.entries.first().first().title)
    }

    @Test
    fun aMissingTitleShowsTheHost() = runBlocking {
        history.record("https://a.example/page", null)
        history.record("https://b.example/page", "   ")
        assertEquals(listOf("b.example", "a.example"), history.entries.first().map { it.title })
    }

    @Test
    fun onlyWebPagesAreKept() = runBlocking {
        history.record("about:blank", "Blank")
        history.record("javascript:alert(1)", "Script")
        history.record("blob:https://a.example/1", "Blob")
        history.record("", "Nothing")
        assertTrue(urls().isEmpty())
    }

    @Test
    fun oneSiteCanBeRemoved() = runBlocking {
        history.record("https://a.example/", "A")
        history.record("https://b.example/", "B")
        history.remove("https://a.example/")
        assertEquals(listOf("https://b.example/"), urls())
    }

    @Test
    fun clearingEmptiesIt() = runBlocking {
        history.record("https://a.example/", "A")
        history.record("https://b.example/", "B")
        history.clear()
        assertTrue(urls().isEmpty())
    }

    @Test
    fun onlyTheRecentFiveHundredAreKept() = runBlocking {
        for (i in 1..520) history.record("https://site$i.example/", "Site $i")
        val rows = db.historyDao().observe(10_000).first()
        assertEquals(500, rows.size)
        assertEquals("https://site520.example/", rows.first().url)
        assertEquals("https://site21.example/", rows.last().url)
    }
}
