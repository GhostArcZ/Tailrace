package com.tailrace.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.tailrace.app.ui.browser.PageSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The picture of the page that the Browser tab shows while it slides back in. */
class PageSnapshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val blue = Color(0xFF336699)

    private fun capture(bottomChromePx: Int): PageSnapshot? {
        compose.setContent { Box(Modifier.fillMaxSize().background(blue)) }
        compose.waitForIdle()
        val window = compose.activity.window
        val done = CountDownLatch(1)
        var result: PageSnapshot? = null
        compose.runOnUiThread {
            PageSnapshot.capture(window, window.decorView, bottomChromePx) {
                result = it
                done.countDown()
            }
        }
        assertTrue("the copy finished", done.await(10, TimeUnit.SECONDS))
        return result
    }

    @Test
    fun copiesWhatIsOnScreenWithoutTheBottomChrome() {
        val snapshot = capture(bottomChromePx = 200)
        assertNotNull(snapshot)
        val bitmap = snapshot!!.image.asAndroidBitmap()
        val screenHeight = compose.activity.window.decorView.height
        assertEquals("the floating navigation's part is left out", screenHeight - 200, bitmap.height)
        assertEquals(blue.value, Color(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)).value)
    }

    @Test
    fun theFillIsTheColourOfThePagesEdge() {
        assertEquals(blue.value, capture(bottomChromePx = 200)!!.fill.value)
    }

    @Test
    fun nothingIsCopiedFromAViewThatIsNotOnScreen() {
        compose.setContent { Box(Modifier.fillMaxSize()) }
        compose.waitForIdle()
        var result: PageSnapshot? = null
        val detached = android.view.View(compose.activity)
        compose.runOnUiThread { PageSnapshot.capture(compose.activity.window, detached, 0) { result = it } }
        assertNull(result)
    }
}
