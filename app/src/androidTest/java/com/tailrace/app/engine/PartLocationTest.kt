package com.tailrace.app.engine

import android.content.ContentValues
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.android.AndroidPartFiles
import com.tailrace.app.engine.android.AndroidRemuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

/** Downloads are written straight into the destination as `<name>.part` and renamed when finished ("Storage" in ARCHITECTURE.md). */
@RunWith(AndroidJUnit4::class)
class PartLocationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val files = AndroidPartFiles(context, com.tailrace.app.engine.FolderRules.None)

    @Suppress("DEPRECATION")
    private val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TailracePartTest")

    private fun entity(id: Long, name: String) = DownloadEntity(
        id = id, url = "http://x/$name", fileName = name, category = FileCategory.OTHER,
        status = DownloadStatus.DOWNLOADING, connections = 1, createdAt = 0, folder = "Download/TailracePartTest",
    )

    @Before
    fun setUp() {
        dir.deleteRecursively()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun thePartIsInTheDestinationAndIsRenamedWhenFinished() = runBlocking {
        val d1 = entity(9001, "a.bin")
        val location = files.prepare(d1)
        assertEquals(File(dir, "a.bin.part").absolutePath, location)
        files.openPart(location).use { part ->
            part.setLength(5)
            part.channel.write(ByteBuffer.wrap("hello".toByteArray()), 0)
        }
        // A second download with the same name gets its own part.
        val d2 = entity(9002, "a.bin")
        val other = files.prepare(d2)
        assertNotEquals(location, other)
        assertTrue(File(other).exists())

        val placed = d1.copy(partLocation = location)
        val planned = files.finalLocation(placed)
        assertEquals(File(dir, "a.bin").absolutePath, planned)
        val published = files.publish(placed.copy(finalPath = planned))
        assertEquals(planned, published.location)
        assertFalse(File(location).exists())
        assertEquals("hello", File(published.location).readText())
        // Stopped after the rename and tried again: the file is found where it was planned.
        assertEquals(published, files.publish(placed.copy(finalPath = planned)))

        files.delete(d2.copy(partLocation = other))
        assertFalse(File(other).exists())
        Unit
    }

    @Test
    fun downloadsWithOneNameStartingAtOnceEachGetTheirOwnPart() = runBlocking {
        val locations = (0 until 8).map { i -> async(Dispatchers.IO) { files.prepare(entity(9200L + i, "same.bin")) } }.awaitAll()
        assertEquals(locations.toString(), 8, locations.toSet().size)
    }

    @Test
    fun downloadsWithOneNameFinishingAtOnceKeepEveryFile() = runBlocking {
        val placed = (0 until 6).map { i ->
            val d = entity(9300L + i, "twice.bin")
            val location = files.prepare(d)
            File(location).writeText("download $i")
            d.copy(partLocation = location).let { it.copy(finalPath = files.finalLocation(it)) }
        }
        // All planned under the same free name before any of them is renamed.
        assertEquals(1, placed.map { it.finalPath }.toSet().size)
        val published = placed.map { d -> async(Dispatchers.IO) { files.publish(d) } }.awaitAll()
        assertEquals(published.toString(), 6, published.map { it.location }.toSet().size)
        assertEquals((0 until 6).map { "download $it" }.toSet(), published.map { File(it.location).readText() }.toSet())
    }

    @Test
    fun aVeryLongNameIsShortenedToFitTheFolder() = runBlocking {
        listOf("x".repeat(250) + ".mp4", "長".repeat(100) + ".mp4").forEachIndexed { i, name ->
            val d = entity(9400L + i, name)
            val location = files.prepare(d)
            assertTrue(File(location).exists())
            assertTrue(File(location).name, File(location).name.endsWith(".mp4.part"))
            val placed = d.copy(partLocation = location)
            val published = files.publish(placed.copy(finalPath = files.finalLocation(placed)))
            assertTrue(published.displayName, published.displayName.endsWith(".mp4"))
            assertTrue(published.displayName.toByteArray().size <= 255)
            assertTrue(File(published.location).exists())
            // Left behind, a run's files take the name the next run asks for.
            File(published.location).delete()
        }
    }

    @Test
    fun aPartThatIsGoneIsMadeAgain() = runBlocking {
        val d = entity(9003, "b.bin")
        val location = files.prepare(d)
        File(location).delete()
        assertNull(files.partSize(location))
        val again = files.prepare(d.copy(partLocation = location))
        assertEquals(0L, files.partSize(again))
    }

    @Test
    fun dataOfAnOlderVersionMovesIntoTheDestination() = runBlocking {
        // 0.5.x kept an unfinished download in the app's own storage.
        val old = File(context.getExternalFilesDir(null), "parts/9004.part").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(3000) { it.toByte() })
        }
        val d = entity(9004, "c.bin")
        val location = files.migrateLegacy(d)!!
        assertEquals(File(dir, "c.bin.part").absolutePath, location)
        assertArrayEquals(ByteArray(3000) { it.toByte() }, File(location).readBytes())
        assertFalse(old.exists())
        // Nothing left to move.
        assertNull(files.migrateLegacy(d.copy(partLocation = location)))
    }

    @Test
    fun aPartOpenedThroughAContentUriIsWrittenInPlace() {
        // The same handle a picked folder's document gets: a file descriptor opened "rw".
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "doc-test.bin.part")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/TailracePartTest/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        try {
            val location = uri.toString()
            files.openPart(location).use { part ->
                part.setLength(10)
                part.channel.write(ByteBuffer.wrap("end".toByteArray()), 7)
                part.channel.write(ByteBuffer.wrap("abc".toByteArray()), 0)
                part.channel.force(false)
            }
            assertEquals(10L, files.partSize(location))
            val bytes = files.open(location).use { it.readBytes() }
            assertEquals("abc", String(bytes, 0, 3))
            assertEquals("end", String(bytes, 7, 3))
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    @Test
    fun aStreamIsMuxedStraightIntoThePart() = runBlocking {
        val d = entity(9101, "clip.mp4")
        val location = files.prepare(d)
        val joined = File(context.cacheDir, "part-test.ts").also { out ->
            out.outputStream().use { o -> listOf("seg0", "seg1", "seg2").forEach { n -> assets.open("hls/ts/$n.ts").use { it.copyTo(o) } } }
        }

        files.openPart(location).use { part -> AndroidRemuxer().mux(listOf(listOf(joined)), part.fd) }

        assertTrue("muxed ${File(location).length()} bytes", File(location).length() > 10_000)
        val e = MediaExtractor()
        try {
            e.setDataSource(location)
            val kinds = (0 until e.trackCount).map { e.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
            assertTrue("video in $kinds", kinds.any { it.startsWith("video/") })
            assertTrue("audio in $kinds", kinds.any { it.startsWith("audio/") })
        } finally {
            e.release()
        }
        // The pieces a stream keeps are private: not in the public folder.
        assertTrue(files.streamDir(d.id).path.contains(context.packageName))
        files.delete(d.copy(partLocation = location))
        Unit
    }
}
