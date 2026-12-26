package com.tailrace.app.ui.browser

import com.tailrace.app.data.repository.folderName
import com.tailrace.app.domain.model.HistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class BookmarkRowsTest {
    private fun mark(name: String, folder: String? = null) = HistoryEntry("https://$name.example/", name, "$name.example", Instant.EPOCH, folder)

    private val marks = listOf(mark("a"), mark("b", "work"), mark("c", "Home"), mark("d", "work"))

    private fun shown(open: List<String> = emptyList(), searching: Boolean = false) = bookmarkRows(marks, open, searching).map {
        when (it) {
            is BookmarkRow.Folder -> "${it.name} (${it.count})"
            is BookmarkRow.Mark -> it.entry.title
        }
    }

    @Test
    fun foldersComeFirstByNameAndClosed() = assertEquals(listOf("Home (1)", "work (2)", "a"), shown())

    @Test
    fun anOpenFolderShowsItsBookmarks() = assertEquals(listOf("Home (1)", "work (2)", "b", "d", "a"), shown(open = listOf("work", "gone")))

    @Test
    fun aSearchListsWhatMatchedWithoutFolders() = assertEquals(listOf("a", "b", "c", "d"), shown(searching = true))

    @Test
    fun aNameIsOneShortLine() {
        assertEquals("My links", folderName("  My\n links "))
        assertNull(folderName("  "))
        assertNull(folderName(null))
        assertEquals(60, folderName("x".repeat(200))?.length)
    }
}
