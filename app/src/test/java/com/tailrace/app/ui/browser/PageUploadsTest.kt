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
