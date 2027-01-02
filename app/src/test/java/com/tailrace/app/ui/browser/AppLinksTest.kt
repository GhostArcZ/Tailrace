package com.tailrace.app.ui.browser

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Links of other apps: what a page can have opened with one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AppLinksTest {
    private val own = "com.tailrace.app"
    private val context: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `only the address and the app are the page's to say`() {
        val intent = BrowserWebView.appIntent(
            "intent://room/1#Intent;scheme=chat;package=org.chat;action=android.intent.action.DELETE;category=android.intent.category.HOME;component=org.chat/.Inner;S.key=value;launchFlags=0x1;end",
            own,
        )!!
        assertEquals("chat://room/1", intent.dataString)
        assertEquals("org.chat", intent.`package`)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(setOf(Intent.CATEGORY_BROWSABLE), intent.categories)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertNull(intent.component)
        assertNull(intent.extras)
    }

    @Test
    fun `a page can't open this app, or a file`() {
        assertNull(BrowserWebView.appIntent("intent://x#Intent;scheme=magnet;package=$own;end", own))
        assertNull(BrowserWebView.appIntent("intent://x#Intent;scheme=file;end", own))
        assertNull(BrowserWebView.appIntent("content://$own/1", own))
        assertEquals("chat:x", BrowserWebView.appIntent("chat:x", own)?.dataString)
    }

    @Test
    fun `only the page itself is taken to the address an app's link names instead`() {
        val link = "intent://x#Intent;scheme=chat;S.browser_fallback_url=https%3A%2F%2Fchat.example%2F;end"
        var loaded: String? = null
        assertTrue(BrowserWebView.openExternally(context, link) { loaded = it })
        assertEquals("https://chat.example/", loaded)
        assertFalse("tapped in a frame: the user is asked", BrowserWebView.openExternally(context, link, null))
    }
}
