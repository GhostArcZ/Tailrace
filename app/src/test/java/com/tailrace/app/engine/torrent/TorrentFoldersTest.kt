package com.tailrace.app.engine.torrent

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.TempPartFiles
import com.tailrace.app.engine.canGoOnFrom
import com.tailrace.app.engine.holdsFiles
import com.tailrace.app.engine.meetsFiles
import com.tailrace.app.engine.needsNoNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Where a torrent is written when the folder already holds files under its name, and what of its link is shared. */
class TorrentFoldersTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `a torrent goes into the folder itself when nothing there has its name`() {
        val dir = temp.newFolder()
        File(dir, "Other.mkv").writeText("mine")
        assertEquals(dir, TempPartFiles(dir).torrentDirOfItsOwn(dir, "Movie", listOf("Movie/a.mkv")))
    }

    @Test
    fun `files already there under its name are left alone`() {
        val dir = temp.newFolder()
        File(dir, "Movie.mkv").writeText("mine")
        val files = TempPartFiles(dir)

        val own = files.torrentDirOfItsOwn(dir, "Movie.mkv", listOf("Movie.mkv"))
        assertEquals(File(dir, "Movie (1)"), own)
        assertTrue(own.isDirectory)
        assertEquals("the next one gets another", File(dir, "Movie (2)"), files.torrentDirOfItsOwn(dir, "Movie.mkv", listOf("Movie.mkv")))
        assertEquals("mine", File(dir, "Movie.mkv").readText())
    }

    @Test
    fun `empty folders and files under its name are no reason for another folder`() {
        val dir = temp.newFolder()
        File(dir, "Show/Season 1").mkdirs()
        File(dir, "Show/Season 1/a.mkv").createNewFile()
        assertEquals(dir, TempPartFiles(dir).torrentDirOfItsOwn(dir, "Show", listOf("Show/Season 1/a.mkv")))
    }

    @Test
    fun `another app's files are found though the folder's list leaves them out`() {
        val dir = temp.newFolder()
        // Android lists no other app's files, but tells of one asked for by its path.
        val hidden = object : File(dir, "Show") {
            override fun listFiles(): Array<File> = emptyArray()
        }
        File(dir, "Show").mkdirs()
        File(dir, "Show/a.mkv").writeText("another app's")
        assertFalse("not in the list", holdsFiles(hidden))
        assertTrue(meetsFiles(dir, "Show", listOf("Show/a.mkv", "Show/b.mkv")))
        assertFalse(meetsFiles(dir, "Elsewhere", listOf("Elsewhere/a.mkv")))

        val own = TempPartFiles(dir).torrentDirOfItsOwn(dir, "Show", listOf("Show/a.mkv", "Show/b.mkv"))
        assertEquals(File(dir, "Show (1)"), own)
        assertEquals("another app's", File(dir, "Show/a.mkv").readText())
    }

    @Test
    fun `a torrent can only go on from files it may open`() {
        val dir = temp.newFolder()
        val file = File(dir, "Show/a.mkv").apply { parentFile!!.mkdirs(); writeText("x") }
        val paths = listOf("Show/a.mkv", "Show/missing.mkv")
        assertTrue(canGoOnFrom(dir, paths))
        file.setWritable(false)
        assertFalse(canGoOnFrom(dir, paths))
        file.writeEmptyReadOnly()
        assertTrue("an empty one it can't write is in the way too", meetsFiles(dir, "Other", paths))
    }

    private fun File.writeEmptyReadOnly() {
        setWritable(true)
        writeText("")
        setWritable(false)
    }

    @Test
    fun `only an empty folder made for it is taken away`() {
        val dir = temp.newFolder("Movie (1)")
        val users = temp.newFolder("Movies")
        val files = TempPartFiles(temp.root)

        File(dir, "a").writeText("x")
        files.removeOwnTorrentDir(dir, "Movie.mkv")
        assertTrue("not empty", dir.exists())
        File(dir, "a").delete()
        files.removeOwnTorrentDir(dir, "Movie.mkv")
        assertFalse(dir.exists())
        files.removeOwnTorrentDir(users, "Movie.mkv")
        assertTrue("the user's own", users.exists())
    }

    @Test
    fun `the link to share has no web sources in it`() {
        val shared = TorrentTask.shareableMagnet(
            "magnet:?xt=urn:btih:abc&dn=Movie&tr=udp%3A%2F%2Ftracker&ws=http%3A%2F%2F127.0.0.1%3A4000%2Ftoken%2F&x.pe=10.0.0.2%3A1",
        )
        assertEquals("magnet:?xt=urn:btih:abc&dn=Movie&tr=udp%3A%2F%2Ftracker", shared)
        assertNull(TorrentTask.shareableMagnet(""))
    }

    @Test
    fun `copying a finished torrent to its folder needs no network`() {
        val d = DownloadEntity(
            url = "magnet:?xt=urn:btih:abc", fileName = "Movie", category = FileCategory.VIDEO, status = DownloadStatus.PUBLISHING,
            connections = 1, createdAt = 0, folder = "Download", kind = DownloadKind.TORRENT,
        )
        assertTrue(d.needsNoNetwork)
        assertFalse(d.copy(status = DownloadStatus.DOWNLOADING).needsNoNetwork)
    }
}
