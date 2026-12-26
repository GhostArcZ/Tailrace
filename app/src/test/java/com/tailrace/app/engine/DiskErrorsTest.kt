package com.tailrace.app.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class DiskErrorsTest {
    @Test
    fun outOfSpaceFoundInCauses() {
        assertTrue(DiskErrors.isOutOfSpace(IOException("write failed", IOException("write failed: ENOSPC (No space left on device)"))))
        assertTrue(DiskErrors.isOutOfSpace("No space left on device"))
        assertFalse(DiskErrors.isOutOfSpace(IOException("Connection reset")))
        // libtorrent's other errors that merely mention "space" are not a full disk.
        assertFalse(DiskErrors.isOutOfSpace("invalid address space"))
        assertFalse(DiskErrors.isOutOfSpace(null as String?))
    }

    @Test
    fun atomicWriteReplacesAndLeavesNoTemporary() {
        val dir = Files.createTempDirectory("atomic").toFile()
        val file = File(dir, "a.resume")
        file.writeAtomically(byteArrayOf(1, 2))
        file.writeAtomically(byteArrayOf(3))
        assertArrayEquals(byteArrayOf(3), file.readBytes())
        assertFalse(File(dir, "a.resume.tmp").exists())
        dir.deleteRecursively()
    }
}
