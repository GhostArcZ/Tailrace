package com.tailrace.app.data.backup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant

class AutoBackupTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() = scope.cancel()

    private var now = 1_000_000L

    /** The phone's own storage is full: not even the settings can be written. */
    private var phoneFull = false

    /** Files by URI; a folder that is [gone] takes and gives none. */
    private val files = object : BackupFolder {
        val saved = LinkedHashMap<String, ByteArray>()
        var gone = false
        var full = false

        override fun create(folder: String, name: String): String {
            if (gone) throw SecurityException("no longer allowed")
            return "$folder/$name#${saved.size}-$now".also { saved[it] = ByteArray(0) }
        }

        override fun open(file: String): OutputStream = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (full) throw IOException("No space left")
                super.write(b, off, len)
            }

            override fun close() {
                saved[file] = toByteArray()
            }
        }

        override fun delete(file: String): Boolean {
            if (gone) return false
            saved.remove(file)
            return true
        }
    }

    private val schedule = object : AutoBackupSchedule {
        val calls = mutableListOf<String>()

        override fun start() { calls += "start" }
        override fun keep() { calls += "keep" }
        override fun stop() { calls += "stop" }
    }

    private val auto by lazy {
        AutoBackup(
            source = { out, key -> out.write("backup at $now".toByteArray().let { if (key == null) it else BackupLock.lock(it, key) }) },
            files = files,
            schedule = schedule,
            store = object : DataStore<Preferences> {
                private val real = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "auto.preferences_pb") }
                override val data = real.data
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    if (phoneFull) throw IOException("No space left")
                    return real.updateData(transform)
                }
            },
            time = TimeSource { now },
        )
    }

    private suspend fun weeks(count: Int) = repeat(count) {
        now += 7L * 24 * 60 * 60 * 1000
        assertTrue(auto.run())
    }

    @Test
    fun theLastFewAreKeptAndNothingElseIsTouched() = runBlocking {
        files.saved["content://a/holiday.jpg"] = ByteArray(1)
        assertTrue("off: nothing to do", auto.run())
        assertEquals(1, files.saved.size)

        auto.turnOn("content://a")
        assertEquals(listOf("start"), schedule.calls)
        weeks(AutoBackup.KEEP + 3)
        assertEquals("the photo and the last few", AutoBackup.KEEP + 1, files.saved.size)
        assertTrue("content://a/holiday.jpg" in files.saved)
        assertEquals("backup at $now", files.saved.values.last().decodeToString())
        assertEquals(Instant.ofEpochMilli(now), auto.state.first().lastSaved)

        // In another folder it starts over; the ones in the first stay.
        auto.turnOn("content://b")
        weeks(AutoBackup.KEEP + 1)
        assertEquals(AutoBackup.KEEP * 2 + 1, files.saved.size)

        auto.turnOff()
        assertEquals("stop", schedule.calls.last())
        assertFalse(auto.state.first().on)
        assertEquals(AutoBackup.KEEP * 2 + 1, files.saved.size)
    }

    @Test
    fun aFailedOneDeletesNoneAndLeavesNoHalfFile() = runBlocking {
        auto.turnOn("content://a")
        weeks(AutoBackup.KEEP)
        val before = files.saved.keys.toList()
        files.full = true
        assertFalse(auto.run())
        assertEquals(before, files.saved.keys.toList())
        assertTrue(auto.state.first().failing)
        files.full = false
        files.gone = true
        assertFalse(auto.run())
        assertEquals(before, files.saved.keys.toList())
        files.gone = false
        phoneFull = true
        assertFalse("said, not thrown", auto.run())
        assertEquals(before, files.saved.keys.toList())
        phoneFull = false
        weeks(1)
        assertFalse(auto.state.first().failing)
        assertEquals(before.drop(1), files.saved.keys.toList().dropLast(1))
    }

    @Test
    fun aPasswordTakenAwayWhileItsKeyIsMadeStaysAway() = runBlocking {
        // Up to where the key is being made, which takes a good part of a second.
        val setting = launch(start = CoroutineStart.UNDISPATCHED) { auto.setPassword("correct horse") }
        auto.setPassword(null)
        setting.join()
        assertFalse(auto.state.first().locked)
    }

    @Test
    fun aPasswordLocksThemFromThenOn() = runBlocking {
        auto.setPassword("correct horse")
        assertEquals("off: nothing to start", emptyList<String>(), schedule.calls)
        auto.turnOn("content://a")
        assertTrue(auto.state.first().locked)
        weeks(1)
        val locked = files.saved.values.last()
        assertEquals("backup at $now", BackupLock.unlock(locked, "correct horse").decodeToString())
        auto.setPassword(null)
        assertEquals("one without it is made at once", listOf("start", "start"), schedule.calls)
        weeks(1)
        assertFalse(BackupLock.isLocked(files.saved.values.last()))
    }
}
