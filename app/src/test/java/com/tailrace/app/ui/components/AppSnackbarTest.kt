package com.tailrace.app.ui.components

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.ui.theme.TailraceTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The messages over the screens go with the app's theme. With `TAILRACE_SCREENS` set, they are saved as pictures. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class AppSnackbarTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var dark by mutableStateOf(false)
    private var pressed = 0
    private var dismissed = 0

    private fun data(shown: SnackbarVisuals) = object : SnackbarData {
        override val visuals = shown
        override fun performAction() { pressed++ }
        override fun dismiss() { dismissed++ }
    }

    private class Message(override val message: String, override val actionLabel: String? = null, override val withDismissAction: Boolean = false) : SnackbarVisuals {
        override val duration = SnackbarDuration.Short
    }

    @Test
    fun aDownloadBeingCombinedSaysSo() {
        val video = SampleData.downloads().first { it.status == DownloadStatus.DOWNLOADING }
        var shown by mutableStateOf<Download?>(video)
        compose.setContent { TailraceTheme(dynamicColor = false) { StartedSnackbar(data(StartedVisuals(video.id, "Download started", "View")), shown) } }
        compose.onNodeWithText("B/s", substring = true).assertExists()
        shown = video.copy(status = DownloadStatus.PROCESSING, downloadedBytes = video.totalBytes!!, bytesPerSecond = 0)
        compose.waitForIdle()
        // All of it is here, and no data moves: neither a percentage nor "0 B/s".
        compose.onNodeWithText("%", substring = true).assertDoesNotExist()
        compose.onNodeWithText("B/s", substring = true).assertDoesNotExist()
    }

    @Test
    fun itGoesWhenItsDownloadIsRemoved() {
        val video = SampleData.downloads().first { it.status == DownloadStatus.DOWNLOADING }
        // Not read yet is not removed.
        var shown by mutableStateOf<Download?>(null)
        val message = data(StartedVisuals(video.id, "Download started", "View"))
        compose.setContent { TailraceTheme(dynamicColor = false) { StartedSnackbar(message, shown) } }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        shown = video
        compose.waitForIdle()
        assertEquals(0, dismissed)
        shown = null
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun largeTextKeepsHalfTheCardForTheMessage() {
        val message = "Statistik gel\u00f6scht"
        var scale by mutableStateOf(1f)
        val shown = data(Message(message, "R\u00fcckg\u00e4ngig", withDismissAction = true))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, scale)) {
                TailraceTheme(dynamicColor = false) { Box(Modifier.width(320.dp)) { AppSnackbar(shown) } }
            }
        }
        fun top(text: String) = compose.onNodeWithText(text).getBoundsInRoot().top
        listOf(1f, 2f).forEach {
            scale = it
            compose.waitForIdle()
            val room = compose.onNodeWithText(message).getBoundsInRoot()
            assertTrue("$it: ${room.width}", room.width >= 120.dp)
        }
        // Under it, and all of the word in sight.
        assertTrue(top("R\u00fcckg\u00e4ngig") > compose.onNodeWithText(message).getBoundsInRoot().bottom)
        assertTrue(compose.onNodeWithText("R\u00fcckg\u00e4ngig").getBoundsInRoot().right <= 320.dp)
    }

    /** How bright the card is just inside its left end, halfway down the first message (0 to 1). */
    private fun brightness(): Float {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        System.getenv("TAILRACE_SCREENS")?.let { folder ->
            File(folder).mkdirs()
            File(folder, "messages-${if (dark) "dark" else "light"}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val density = compose.density.density
        val color = android.graphics.Color.valueOf(bitmap.getPixel((22 * density).toInt(), (40 * density).toInt()))
        return color.luminance()
    }

    @Test
    fun theyAreDarkOnADarkScreenAndLightOnALightOne() {
        compose.setContent {
            TailraceTheme(darkTheme = dark, dynamicColor = false) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    AppSnackbar(data(Message("Link copied")))
                    AppSnackbar(data(Message("Tab closed", "Undo", withDismissAction = true)))
                    AppSnackbar(data(Message("This page can't be saved here because the site asks for a sign-in first", "Try again")))
                    StartedSnackbar(data(StartedVisuals(1, "Download started", "View")), null)
                    listOf(DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED, DownloadStatus.COMPLETED, DownloadStatus.FAILED).forEach { status ->
                        SampleData.downloads().firstOrNull { it.status == status }?.let { StartedSnackbar(data(StartedVisuals(it.id, "Download started", "View")), it) }
                    }
                }
            }
        }
        val light = brightness()
        assertTrue("$light", light > 0.6f)
        dark = true
        val inDark = brightness()
        assertTrue("$inDark", inDark < 0.1f)
        compose.onNodeWithText("Undo").performClick()
        assertEquals(1, pressed)
    }
}
