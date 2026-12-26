package com.tailrace.app.ui.details

import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.TorrentFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class FolderTreeTest {
    private fun file(index: Int, path: String) = TorrentFile(index, path, sizeBytes = 10L * (index + 1))

    @Test
    fun topFilesThenFoldersByNameWithTheirOwnFolders() {
        val files = listOf(
            file(0, "movie.mkv"),
            file(1, "Subtitles/en.srt"),
            file(2, "Extras/poster.jpg"),
            file(3, "Extras/Making of/part1.mp4"),
            file(4, "readme.txt"),
            file(5, "Extras/Making of/part2.mp4"),
        )
        val root = folderTree(files)
        assertEquals(listOf(0, 4), root.files.map { it.index })
        assertEquals(listOf("Extras", "Subtitles"), root.folders.map { it.name })
        val extras = root.folders[0]
        assertEquals("Extras", extras.path)
        assertEquals(listOf(2), extras.files.map { it.index })
        assertEquals(listOf("Making of"), extras.folders.map { it.name })
        assertEquals("Extras/Making of", extras.folders[0].path)
        assertEquals(listOf(3, 5), extras.folders[0].files.map { it.index })
        // A folder's priority and size cover its folders too.
        assertEquals(setOf(2, 3, 5), extras.allFiles.map { it.index }.toSet())
    }

    @Test
    fun aFolderHoldingOnlyFoldersHasNoFilesOfItsOwn() {
        val root = folderTree(listOf(file(0, "A/B/c.bin"), file(1, "A/B/d.bin")))
        assertEquals(emptyList<TorrentFile>(), root.files)
        val a = root.folders.single()
        assertEquals(emptyList<TorrentFile>(), a.files)
        assertEquals("A/B", a.folders.single().path)
        assertEquals(2, a.allFiles.size)
    }

    private fun names(rows: List<FileRow>) = rows.map {
        when (it) {
            is FileRow.Folder -> "${it.depth} ${it.node.name}/"
            is FileRow.File -> "${it.depth} #${it.index}"
            is FileRow.ShowAll -> "${it.depth} all ${it.count}"
        }
    }

    private val show = listOf(file(0, "a.mkv"), file(1, "S01/b.mkv"), file(2, "S01/Extras/c.mkv"), file(3, "S02/d.mkv"))

    @Test
    fun onlyOpenFoldersShowWhatIsInThem() {
        val root = folderTree(show)
        assertEquals(listOf("0 #0", "0 S01/", "0 S02/"), names(fileRows(root, null, setOf("/"), emptySet())))
        assertEquals(listOf("0 #0", "0 S01/", "0 #1", "1 Extras/", "0 S02/"), names(fileRows(root, null, setOf("/", "S01"), emptySet())))
        // A folder open inside a closed one doesn't show.
        assertEquals(listOf("0 #0", "0 S01/", "0 S02/"), names(fileRows(root, null, setOf("/", "S01/Extras"), emptySet())))
    }

    @Test
    fun theTorrentsOwnFolderHoldsEverythingAStepIn() {
        val root = folderTree(show)
        assertEquals(listOf("0 Show/", "0 #0", "1 S01/", "1 #1", "2 Extras/", "1 S02/"), names(fileRows(root, "Show", setOf("/", "S01"), emptySet())))
        assertEquals(listOf("0 Show/"), names(fileRows(root, "Show", setOf("S01"), emptySet())))
    }

    @Test
    fun aLongFolderShowsItsFirstFilesUntilAllAreAskedFor() {
        val root = folderTree(List(60) { file(it, "Big/$it.bin") } + List(10) { file(100 + it, "$it.txt") })
        val some = fileRows(root, null, setOf("/", "Big"), emptySet())
        assertEquals(8 + 1 + 1 + 50 + 1, some.size)
        val all = fileRows(root, null, setOf("/", "Big"), setOf("/", "Big"))
        assertEquals(10 + 1 + 1 + 60 + 1, all.size)
        assertEquals("each row has a key of its own", all.size, all.map { it.key }.toSet().size)
    }

    @Test
    fun progressAloneKeepsTheFolders() {
        val folders = TorrentFolders(setOf("/"), emptySet())
        val tree = folders.treeOf(show)
        assertSame(tree, folders.treeOf(show.map { it.copy(downloadedBytes = 5) }))
        val skipped = show.map { if (it.index == 1) it.copy(priority = FilePriority.SKIP) else it }
        val other = folders.treeOf(skipped)
        assertNotSame(tree, other)
        assertEquals(3, other.wantedCount)
        assertEquals(show.sumOf { it.sizeBytes } - show[1].sizeBytes, other.wantedBytes)
        assertEquals(null, other.root.folders.first().sharedPriority)
    }
}
