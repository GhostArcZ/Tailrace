package com.tailrace.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublishingTest {
    @Test
    fun keepsFoldersUnderDownload() {
        assertEquals("Download/Tailrace/", Publishing.relativeDownloadPath("Download/Tailrace"))
        assertEquals("Download/", Publishing.relativeDownloadPath("Download"))
        assertEquals("Download/ISOs/Linux/", Publishing.relativeDownloadPath("/Download/ISOs//Linux/"))
        assertEquals("Download/a b/", Publishing.relativeDownloadPath("download/a b"))
    }

    @Test
    fun anythingElseFallsBackToTheDefault() {
        assertEquals("MediaStore Downloads only allows Download/", "Download/", Publishing.relativeDownloadPath("Movies/Downloads"))
        assertEquals("Download/", Publishing.relativeDownloadPath("Download/../Android/data"))
        assertEquals("Download/", Publishing.relativeDownloadPath(""))
        assertEquals("Download/", Publishing.relativeDownloadPath("Download/a:b"))
    }

    @Test
    fun treeUris() {
        assertTrue(Publishing.isTreeUri("content://com.android.externalstorage.documents/tree/primary%3AMovies"))
        assertFalse(Publishing.isTreeUri("Download/Tailrace"))
    }
}
