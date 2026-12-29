package com.tailrace.app.domain

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.of
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.TorrentState
import com.tailrace.app.engine.torrent.PriorityPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentModelTest {
    private val magnet = "magnet:?xt=urn:btih:08ADA5A7A6183AAE1E09D831DF6748D566095A10&dn=Sintel+%282010%29&tr=udp%3A%2F%2Ft.example%3A1337"

    @Test
    fun magnetLinksAreFoundReadAndNamed() {
        assertTrue(MagnetLinks.isMagnet(magnet))
        assertFalse(MagnetLinks.isMagnet("magnet:?dn=nothing"))
        assertFalse(MagnetLinks.isMagnet("https://example.com/a.torrent"))
        assertEquals(magnet, MagnetLinks.find("Get it here: $magnet thanks"))
        assertNull(MagnetLinks.find("no link at all"))
        assertEquals("08ada5a7a6183aae1e09d831df6748d566095a10", MagnetLinks.infoHash(magnet))
        assertEquals("Sintel (2010)", MagnetLinks.displayName(magnet))
        // A base32 (v1) hash is the same one, written in fewer letters.
        assertEquals("08a17329d9165554abd7bf21f7931b451822c105", MagnetLinks.infoHash("magnet:?xt=urn:btih:BCQXGKOZCZKVJK6XX4Q7PEY3IUMCFQIF"))
    }

    @Test
    fun aMagnetLinkWithThousandsOfTrackersIsKeptShort() {
        assertEquals(magnet, MagnetLinks.shortened(magnet))
        val long = "magnet:?dn=A+name&" + magnet.substringAfter('?') + (1..50_000).joinToString("") { "&tr=udp%3A%2F%2Ft$it.example%3A1337" }
        val short = MagnetLinks.shortened(long)
        assertTrue(short.length in 10_000..40_000)
        assertEquals(MagnetLinks.infoHash(magnet), MagnetLinks.infoHash(short))
        assertEquals("A name", MagnetLinks.displayName(short))
        assertTrue("the first trackers stay", "&tr=udp%3A%2F%2Ft1.example%3A1337&" in short)
        // A name as long as that is the part to go.
        assertEquals("magnet:?xt=urn:btih:08ADA5A7A6183AAE1E09D831DF6748D566095A10", MagnetLinks.shortened("magnet:?xt=urn:btih:08ADA5A7A6183AAE1E09D831DF6748D566095A10&dn=" + "n".repeat(100_000)))
    }

    @Test
    fun sharingGoalsAreReachedAtTheirRatio() {
        assertTrue(SeedGoal.OFF.reached(0f))
        assertFalse(SeedGoal.RATIO_1.reached(0.99f))
        assertTrue(SeedGoal.RATIO_1.reached(1f))
        assertFalse(SeedGoal.RATIO_2.reached(1.5f))
        // "Always" shares until the user stops it.
        assertFalse(SeedGoal.ALWAYS.reached(100f))
    }

    @Test
    fun filePrioritiesAreStoredOneCharacterEach() {
        val d = DownloadEntity(url = magnet, fileName = "t", category = FileCategory.OTHER, status = DownloadStatus.QUEUED, connections = 1, createdAt = 0, folder = "Download")
        assertEquals(FilePriority.NORMAL, d.priorityOf(3))
        val skipped = d.withPriorities(mapOf(1 to FilePriority.SKIP, 3 to FilePriority.HIGH))
        assertEquals("1012", skipped.torrentFilePriorities)
        assertEquals(FilePriority.SKIP, skipped.priorityOf(1))
        assertEquals(FilePriority.HIGH, skipped.priorityOf(3))
        assertEquals(FilePriority.NORMAL, skipped.priorityOf(9))
        assertEquals("1112", skipped.withPriorities(mapOf(1 to FilePriority.NORMAL)).torrentFilePriorities)
        assertEquals(FilePriority.NORMAL, FilePriority.of(null))
    }

    @Test
    fun firstAndLastPiecesAreOnePercentAtEachEnd() {
        assertEquals(setOf(5), PriorityPlan.firstAndLast(5, 5))
        assertEquals(setOf(0, 9), PriorityPlan.firstAndLast(0, 9))
        // 1,000 pieces: ten at each end.
        val big = PriorityPlan.firstAndLast(0, 999)
        assertEquals(20, big.size)
        assertTrue((0..9).all { it in big } && (990..999).all { it in big })
        assertTrue(PriorityPlan.firstAndLast(7, 3).isEmpty())
    }

    @Test
    fun theMainFileIsTheBiggestWantedOne() {
        val state = TorrentState(
            infoHash = "x",
            files = listOf(
                TorrentFile(0, "a.mkv", 900, priority = FilePriority.SKIP),
                TorrentFile(1, "b.mkv", 500),
                TorrentFile(2, "c.srt", 5),
            ),
            uploadedBytes = 250,
        )
        assertEquals(1, state.mainFile?.index)
        assertEquals(2, state.wantedFiles.size)
        assertEquals(0.5f, state.ratio(500), 0.001f)
    }

    @Test
    fun filesOnDiskFollowTheTorrentsOwnFolder() {
        val folder = com.tailrace.app.engine.torrent.TorrentMeta(
            name = "Pack", infoHash = "ab", files = listOf(TorrentFile(0, "clip.mkv", 5)), pieceSize = 1, pieceCount = 1, trackers = 0,
            magnet = "", bytes = ByteArray(0), root = "Pack", rootIsFolder = true,
        )
        // One file, in a folder all the same: it is there, not at the top.
        assertEquals("Pack/clip.mkv", folder.onDisk(folder.files[0]))
        assertEquals(listOf("Pack/clip.mkv", ".ab.parts"), folder.allOnDisk())
        val single = folder.copy(root = "movie.mkv", rootIsFolder = false, files = listOf(TorrentFile(0, "movie.mkv", 5)))
        assertEquals("movie.mkv", single.onDisk(single.files[0]))
    }

    @Test
    fun deletingATorrentLeavesOtherFilesInItsFolder() {
        val dir = kotlin.io.path.createTempDirectory("torrent").toFile()
        try {
            val pack = java.io.File(dir, "Pack").apply { mkdirs() }
            java.io.File(pack, "Extras").mkdirs()
            java.io.File(pack, "clip.mkv").writeText("x")
            java.io.File(pack, "Extras/poster.jpg").writeText("x")
            java.io.File(pack, "mine.txt").writeText("the user's own file")
            java.io.File(dir, "other.zip").writeText("unrelated")
            val files = object : com.tailrace.app.engine.PartFiles {
                override suspend fun prepare(download: DownloadEntity) = ""
                override fun openPart(location: String) = throw UnsupportedOperationException()
                override fun partSize(location: String): Long? = null
                override fun streamDir(id: Long) = dir
                override fun reserve(part: com.tailrace.app.engine.PartHandle, totalBytes: Long) = Unit
                override fun delete(download: DownloadEntity) = Unit
                override fun publish(download: DownloadEntity) = throw UnsupportedOperationException()
                override fun deleteFinal(path: String, fileName: String, askUser: Boolean) = com.tailrace.app.engine.FileRemoval.DELETED
                override fun open(path: String) = throw UnsupportedOperationException()
            }
            files.deleteTorrentFiles(dir.path, listOf("Pack/clip.mkv", "Pack/Extras/poster.jpg", ".ab.parts", "../escape.txt"))
            assertFalse(java.io.File(pack, "clip.mkv").exists())
            // The empty folder it made goes; the folder with the user's file stays, with the file.
            assertFalse(java.io.File(pack, "Extras").exists())
            assertTrue(java.io.File(pack, "mine.txt").exists())
            assertTrue(java.io.File(dir, "other.zip").exists())
            assertTrue(dir.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
