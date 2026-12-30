package com.tailrace.app.engine

import com.tailrace.app.engine.android.isZipArchive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipExtractorTest {
    @get:Rule val temp = TemporaryFolder()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { z ->
            entries.forEach { (name, data) ->
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
    }.toByteArray()

    private inner class Folder(val root: File) : ExtractTarget {
        override fun file(path: List<String>): OutputStream = File(root, path.joinToString("/")).also { it.parentFile?.mkdirs() }.outputStream()
        override fun discard() {
            root.deleteRecursively()
        }
    }

    @Test
    fun filesAndFoldersAreUnpacked() {
        val root = temp.newFolder("out")
        val result = ZipExtractor.extract(
            ByteArrayInputStream(zip("a.txt" to "one".toByteArray(), "docs/b.txt" to "two".toByteArray(), "docs/" to ByteArray(0))),
            Folder(root),
            maxBytes = 1_000,
        )
        assertEquals(2, result.files)
        assertEquals("one", File(root, "a.txt").readText())
        assertEquals("two", File(root, "docs/b.txt").readText())
    }

    @Test
    fun anEntryClimbingOutIsRefusedAndNothingStays() {
        val root = temp.newFolder("out")
        try {
            ZipExtractor.extract(ByteArrayInputStream(zip("ok.txt" to "x".toByteArray(), "../evil.txt" to "x".toByteArray())), Folder(root), maxBytes = 1_000)
            fail("extracted an entry outside the folder")
        } catch (e: ZipExtractor.Refused) {
            // Expected.
        }
        assertFalse(root.exists())
        assertFalse(File(temp.root, "evil.txt").exists())
    }

    @Test
    fun tooMuchUnpackedIsRefused() {
        val root = temp.newFolder("out")
        try {
            ZipExtractor.extract(ByteArrayInputStream(zip("big.bin" to ByteArray(100_000))), Folder(root), maxBytes = 10_000)
            fail("unpacked past the limit")
        } catch (e: ZipExtractor.Refused) {
            assertTrue(e.message!!.contains("more than"))
        }
    }

    @Test
    fun pathsAreCheckedAndCleaned() {
        assertNull(ZipExtractor.safePath("/etc/passwd"))
        assertNull(ZipExtractor.safePath("C:\\Windows\\x"))
        assertNull(ZipExtractor.safePath("a/../../b"))
        assertEquals(listOf("a", "b.txt"), ZipExtractor.safePath("./a//b.txt"))
        assertEquals(listOf("a_b.txt"), ZipExtractor.safePath("a:b.txt"))
        assertNull("deeper than folders go", ZipExtractor.safePath("a/".repeat(5_000) + "b"))
        assertNull("nothing left out may make it climb", ZipExtractor.safePath("a/.\u202e./b"))
        assertEquals("photos", ZipExtractor.folderName("photos.zip"))
        assertEquals("photos", ZipExtractor.folderName("photos.ZiP"))
    }

    @Test
    fun onlyArchivesAreUnpacked() {
        assertTrue(isZipArchive("photos.ZIP", null))
        assertTrue(isZipArchive("photos", "application/zip"))
        // ZIPs inside, but not archives to anyone who downloads them.
        for (name in listOf("app.apk", "report.docx", "book.epub", "library.jar", "comic.cbz")) {
            assertFalse(name, isZipArchive(name, "application/zip"))
        }
        assertFalse(isZipArchive("photos", "application/pdf"))
    }

    @Test
    fun namesOfOlderToolsAreReadInTheirOldEncoding() {
        // "Café.txt" as DOS tools wrote it, and "über.txt" in UTF-8 that doesn't say it is.
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out, charset("IBM437")).use { z -> z.putNextEntry(ZipEntry("Café.txt")); z.write(1); z.closeEntry() }
        }.toByteArray()
        val names = mutableListOf<String>()
        val target = object : ExtractTarget {
            override fun file(path: List<String>) = ByteArrayOutputStream().also { names += path.joinToString("/") }
            override fun discard() = Unit
        }
        ZipExtractor.extract(ByteArrayInputStream(bytes), target, maxBytes = 1_000)
        assertEquals(listOf("Café.txt"), names)
        assertEquals("über.txt", ZipNames.decode(java.nio.ByteBuffer.wrap("über.txt".toByteArray())).toString())
        assertEquals("日本.txt", ZipNames.decode(java.nio.ByteBuffer.wrap("日本.txt".toByteArray())).toString())
    }
}
