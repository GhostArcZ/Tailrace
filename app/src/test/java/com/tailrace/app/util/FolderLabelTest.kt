package com.tailrace.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class FolderLabelTest {
    @Test
    fun plainPathsFormatWithSpaces() {
        assertEquals("Download / Tailrace", folderLabel("Download/Tailrace"))
        assertEquals("Download", folderLabel("/Download/"))
    }

    @Test
    fun safDocumentIdsHandleRootAndSubfolders() {
        assertEquals("Internal storage", folderLabelFromDocId("primary:"))
        assertEquals("Internal storage", folderLabelFromDocId("home:"))
        assertEquals("Download / Movies", folderLabelFromDocId("primary:Download/Movies"))
        assertEquals("ABCD-1234", folderLabelFromDocId("ABCD-1234:"))
    }
}
