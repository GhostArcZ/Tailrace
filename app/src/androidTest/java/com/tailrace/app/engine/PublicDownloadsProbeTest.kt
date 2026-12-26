package com.tailrace.app.engine

import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** Probe: can the app use plain File paths in public Download with nothing granted? */
@RunWith(AndroidJUnit4::class)
class PublicDownloadsProbeTest {
    @Test
    fun partFileInPublicDownloads() {
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TailraceProbe")
        assertTrue("mkdirs", dir.mkdirs() || dir.isDirectory)
        val part = File(dir, "x.bin.part")
        part.delete()
        assertTrue("create", part.createNewFile())
        RandomAccessFile(part, "rw").use { it.setLength(1000); it.seek(10); it.write(1) }
        RandomAccessFile(part, "rw").use { it.seek(500); it.write(2) }
        RandomAccessFile(part, "rw").use { assertEquals(1000L, it.length()) }
        val fin = File(dir, "x.bin")
        fin.delete()
        assertTrue("rename", part.renameTo(fin))
        assertTrue("exists", fin.exists())
        assertTrue("delete", fin.delete())
        dir.delete()
    }
}
