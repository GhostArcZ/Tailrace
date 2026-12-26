package com.tailrace.app.engine

import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.engine.android.AndroidPartFiles
import com.tailrace.app.engine.android.TorrentDataProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A torrent's file in app storage, read by another app before it is whole; nothing else. */
class TorrentDataProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(AndroidPartFiles.torrentsRoot(context), "9999/Show/Season 1")

    @After
    fun cleanUp() {
        File(AndroidPartFiles.torrentsRoot(context), "9999").deleteRecursively()
    }

    @Test
    fun aFileInAppStorageIsReadAsItIs() {
        dir.mkdirs()
        val file = File(dir, "Episode 1.mkv").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        val uri = TorrentDataProvider.uriFor(context, file)
        assertNotNull(uri)
        val bytes = context.contentResolver.openInputStream(uri!!)!!.use { it.readBytes() }
        assertEquals(4096, bytes.size)
        assertEquals(7.toByte(), bytes[7])
        // It can seek, as a player does.
        context.contentResolver.openFileDescriptor(uri, "r")!!.use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).use { stream ->
                stream.channel.position(4000)
                assertEquals((4000 % 256).toByte(), stream.read().toByte())
            }
        }
        context.contentResolver.query(uri, null, null, null, null)!!.use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Episode 1.mkv", c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(4096L, c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
    }

    @Test
    fun nothingOutsideItsFolder() {
        val outside = File(context.filesDir, "secret.txt").apply { writeText("no") }
        assertNull(TorrentDataProvider.uriFor(context, outside))
        // A path that climbs out of the folder is refused too.
        val climb = Uri.parse("content://${context.packageName}.torrentdata/..%2F..%2Ffiles%2Fsecret.txt")
        val read = runCatching { context.contentResolver.openInputStream(climb)?.use { it.readBytes() } }
        assertTrue(read.isFailure || read.getOrNull() == null)
        outside.delete()
    }

    @Test
    fun itCannotBeWritten() {
        dir.mkdirs()
        val file = File(dir, "a.txt").apply { writeText("x") }
        val uri = TorrentDataProvider.uriFor(context, file)!!
        assertTrue(runCatching { context.contentResolver.openOutputStream(uri)?.close() }.isFailure)
        assertEquals("x", file.readText())
    }
}
