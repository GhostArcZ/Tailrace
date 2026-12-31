package com.tailrace.app.ui.browser

import android.app.Application
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PageUploadsTest {
    @Test
    fun `the picker shows what the page takes`() {
        val known = mapOf("pdf" to "application/pdf", "jpg" to "image/jpeg")
        fun types(vararg accept: String) = PageUploads.typesOf(arrayOf(*accept), known::get)
        assertEquals(listOf("image/*"), types("image/*"))
        assertEquals(listOf("image/jpeg", "application/pdf"), types("image/jpeg, .PDF", ".jpg"))
        assertEquals("any file", emptyList<String>(), types(""))
        assertEquals("any file", emptyList<String>(), types("*/*", "image/png"))
        assertEquals("one it can't name: any file", emptyList<String>(), types(".xyz", ".pdf"))
    }

    @Test
    fun `a page only gets what another app shares`() {
        val shared = Uri.parse("content://media/external/images/1")
        val picked = listOf(
            shared,
            null,
            Uri.parse("file:///data/data/com.tailrace.app/databases/app.db"),
            Uri.parse("content://com.tailrace.app.files/root/app.db"),
            Uri.parse("content://0@com.tailrace.app.torrentdata/1"),
            Uri.parse("content:///nothing"),
        )
        assertEquals(listOf(shared), PageUploads.toSend(picked, "com.tailrace.app"))
    }
}
