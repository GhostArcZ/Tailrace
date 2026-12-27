package com.tailrace.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.components.KeptThumbnails
import com.tailrace.app.ui.components.ThumbnailOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class)
class KeptThumbnailsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var dir: File
    private lateinit var video: File

    @Before
    fun setUp() {
        dir = File(folder.root, "thumbnails")
        video = folder.newFile("video.mp4").apply { setLastModified(1_000_000) }
    }

    private fun of(id: Long, location: String = video.path, bytes: Long = 5, finishedAt: Long = 1) = ThumbnailOf(id, location, FileCategory.VIDEO, bytes, finishedAt)

    private fun red() = Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }

    /** The app opened again: another [KeptThumbnails] on the same folder. */
    private fun read(file: ThumbnailOf) = KeptThumbnails(dir).read(file, PX)

    @Test
    fun aPictureIsThereWhenTheAppOpensAgain() {
        val document = of(2, "content://folder/document/video.mp4")
        KeptThumbnails(dir).write(of(1), PX, red())
        KeptThumbnails(dir).write(document, PX, red())
        for (file in listOf(of(1), document)) {
            val picture = read(file)!!
            assertEquals(PX, picture.width)
            assertTrue("still red", Color.red(picture.getPixel(PX / 2, PX / 2)) > 200)
        }
    }

    @Test
    fun anotherFileInItsPlaceGetsAPictureOfItsOwn() {
        KeptThumbnails(dir).write(of(1), PX, red())
        assertNull("another size", read(of(1, bytes = 6)))
        assertNull("another place", read(of(1, location = "/other.mp4")))
        video.setLastModified(9_000_000)
        assertNull("saved again", read(of(1)))
        KeptThumbnails(dir).write(of(1), PX, red())
        assertNotNull(read(of(1)))
        assertEquals("the old one is gone", 1, dir.listFiles()!!.size)
    }

    /** The same document and size, as when a damaged download is started over: the old picture isn't its. */
    @Test
    fun aDocumentDownloadedAgainGetsAPictureOfItsOwn() {
        val document = "content://folder/document/video.mp4"
        KeptThumbnails(dir).write(of(1, document), PX, red())
        assertNotNull(read(of(1, document)))
        assertNull(read(of(1, document, finishedAt = 2)))
    }

    @Test
    fun aDownloadsPictureGoesWithIt() {
        KeptThumbnails(dir).write(of(1), PX, red())
        KeptThumbnails(dir).write(of(12), PX, red())
        KeptThumbnails(dir).keepOnly(setOf(12L))
        assertNull(read(of(1)))
        assertNotNull(read(of(12)))
    }

    @Test
    fun aDamagedPictureIsNone() {
        KeptThumbnails(dir).write(of(1), PX, red())
        dir.listFiles()!!.single().writeText("no picture")
        assertNull(read(of(1)))
    }

    private companion object {
        const val PX = 147
    }
}
