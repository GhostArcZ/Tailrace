package com.tailrace.app.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.components.FileTile
import com.tailrace.app.ui.components.LocalThumbnails
import com.tailrace.app.ui.components.ThumbnailOf
import com.tailrace.app.ui.components.Thumbnails
import com.tailrace.app.ui.components.thumbnailOf
import com.tailrace.app.ui.theme.TailraceTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class)
class FileTileTest {
    @get:Rule
    val compose = createComposeRule()

    private val asked = mutableListOf<String>()
    private val thumbnails = object : Thumbnails {
        override fun ready(file: ThumbnailOf, px: Int): ImageBitmap? = null
        override suspend fun load(context: Context, file: ThumbnailOf, px: Int): ImageBitmap {
            asked += file.location
            return ImageBitmap(px, px)
        }
    }

    /** Beside the list, Details goes from one download to the next: the tile must not keep the first one's picture. */
    @Test
    fun anotherFileGetsItsOwnPicture() {
        var file by mutableStateOf(thumbnailOf(1, "/a.jpg", FileCategory.IMAGE, 1, Instant.EPOCH))
        compose.setContent {
            TailraceTheme { CompositionLocalProvider(LocalThumbnails provides thumbnails) { FileTile(FileCategory.IMAGE, file) } }
        }
        compose.waitForIdle()
        file = thumbnailOf(1, "/b.jpg", FileCategory.IMAGE, 1, Instant.EPOCH)
        compose.waitForIdle()
        assertEquals(listOf("/a.jpg", "/b.jpg"), asked)
    }

    @Test
    fun onlyPhotosAndVideosThatAreThere() {
        assertNotNull(thumbnailOf(1, "/a.mp4", FileCategory.VIDEO, 1, Instant.EPOCH))
        assertNull(thumbnailOf(1, "/a.pdf", FileCategory.DOCUMENT, 1, Instant.EPOCH))
        assertNull(thumbnailOf(1, null, FileCategory.IMAGE, 1, Instant.EPOCH))
    }
}
