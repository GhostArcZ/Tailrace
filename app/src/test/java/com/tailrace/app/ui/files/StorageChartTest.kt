package com.tailrace.app.ui.files

import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.SortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageChartTest {
    @Test
    fun topThreeCategoriesThenOther() {
        val chart = storageChart(SampleData.storage)
        assertEquals(listOf(FileCategory.VIDEO, FileCategory.ARCHIVE, FileCategory.APP, null), chart.segments.map { it.category })
        assertEquals(8_000_000_000, chart.segments.last().bytes)
        assertEquals(45_700_000_000, chart.freeBytes)
    }

    @Test
    fun categoryFilterNarrowsRecentFiles() {
        val all = SampleData.storedFiles()
        val state = buildFilesUiState(SampleData.storage, all, "", FileCategory.DOCUMENT)
        assertEquals(all.count { it.category == FileCategory.DOCUMENT }, state.recent.size)
        assertEquals(FileCategory.DOCUMENT, state.selectedCategory)
    }

    @Test
    fun gridFollowsDesignOrderAndFillsMissing() {
        val state = buildFilesUiState(SampleData.storage.copy(byCategory = emptyList()), emptyList(), "")
        assertEquals(CategoryGridOrder, state.categories.map { it.category })
        assertEquals(0, state.categories.sumOf { it.fileCount })
    }

    @Test
    fun selectionOnlyCountsFilesInTheList() {
        val all = SampleData.storedFiles()
        val document = all.first { it.category == FileCategory.DOCUMENT }.downloadId
        val other = all.first { it.category != FileCategory.DOCUMENT }.downloadId
        // The checked non-document is hidden by the category filter, so it isn't selected.
        val state = buildFilesUiState(SampleData.storage, all, "", FileCategory.DOCUMENT, selected = setOf(document, other))
        assertEquals(setOf(document), state.selection)
        assertTrue(state.selecting)
    }

    @Test
    fun allSelectedMeansEveryFileInTheList() {
        val all = SampleData.storedFiles()
        val documents = all.filter { it.category == FileCategory.DOCUMENT }.map { it.downloadId }.toSet()
        val state = buildFilesUiState(SampleData.storage, all, "", FileCategory.DOCUMENT, selected = all.map { it.downloadId }.toSet())
        assertEquals(documents, state.selection)
        assertTrue(state.allSelected)
        assertFalse(buildFilesUiState(SampleData.storage, all, "", null, selected = documents).allSelected)
    }

    @Test
    fun searchNarrowsTheSelectionToo() {
        val all = SampleData.storedFiles()
        val needle = all.first().name.take(6)
        val state = buildFilesUiState(SampleData.storage, all, needle, null, selected = all.map { it.downloadId }.toSet())
        assertEquals(state.recent.map { it.downloadId }.toSet(), state.selection)
        assertTrue(state.selection!!.size < all.size)
    }

    @Test
    fun notSelectingByDefault() {
        val state = buildFilesUiState(SampleData.storage, SampleData.storedFiles(), "")
        assertFalse(state.selecting)
        assertFalse(state.allSelected)
    }

    private fun recent(sort: SortOrder) = buildFilesUiState(SampleData.storage, SampleData.storedFiles(), "", sort = sort).recent

    @Test
    fun filesAreNewestFirstByDefault() {
        val dates = buildFilesUiState(SampleData.storage, SampleData.storedFiles(), "").recent.map { it.completedAt }
        assertEquals(dates.sortedDescending(), dates)
    }

    @Test
    fun filesSortByOldestNameAndSize() {
        assertEquals(recent(SortOrder.NEWEST).reversed().map { it.downloadId }, recent(SortOrder.OLDEST).map { it.downloadId })
        val names = recent(SortOrder.NAME).map { it.name }
        assertEquals(names.sortedBy { it.lowercase() }, names)
        val sizes = recent(SortOrder.SIZE).map { it.sizeBytes }
        assertEquals(sizes.sortedDescending(), sizes)
    }

    @Test
    fun sortingDoesNotChangeWhatSelectionCounts() {
        val all = SampleData.storedFiles()
        val ids = all.take(2).map { it.downloadId }.toSet()
        val state = buildFilesUiState(SampleData.storage, all, "", selected = ids, sort = SortOrder.NAME)
        assertEquals(ids, state.selection)
    }
}
