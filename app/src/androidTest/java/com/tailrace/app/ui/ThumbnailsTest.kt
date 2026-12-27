package com.tailrace.app.ui

import android.graphics.Color
import android.os.Environment
import android.provider.DocumentsContract
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.components.KeptThumbnails
import com.tailrace.app.ui.components.SystemThumbnails
import com.tailrace.app.ui.components.ThumbnailOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Pictures of finished videos, made by Android from real files. */
@RunWith(AndroidJUnit4::class)
class ThumbnailsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Suppress("DEPRECATION")
    private val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TailraceThumbnailTest")
    private val video = File(dir, "red.mp4")

    @Before
    fun setUp() {
        KeptThumbnails(context).keepOnly(emptySet())
        dir.mkdirs()
        instrumentation.context.assets.open("thumbnails/red.mp4").use { input -> video.outputStream().use { input.copyTo(it) } }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
        KeptThumbnails(context).keepOnly(emptySet())
    }

    @Test
    fun aVideoInDownloads() = runBlocking { assertRed(load(ThumbnailOf(1, video.path, FileCategory.VIDEO, video.length()))) }

    /** Android's own provider has no picture of a video in a picked folder: the frame is read here. The next opening of the app has it at hand. */
    @Test
    fun aVideoInAPickedFolder() = runBlocking {
        val id = "primary:Download/${dir.name}"
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
        val file = ThumbnailOf(2, DocumentsContract.buildDocumentUriUsingTree(tree, "$id/${video.name}").toString(), FileCategory.VIDEO, video.length())
        // The shell may read any document, as if the folder had been picked.
        instrumentation.uiAutomation.adoptShellPermissionIdentity()
        try {
            assertRed(load(file))
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
        // The document can't be read any more, so this one was kept.
        assertRed(load(file))
        assertNull(load(file.copy(downloadId = 3)))
    }

    /** With nothing in memory, as when the app has just been opened. */
    private suspend fun load(file: ThumbnailOf): ImageBitmap? = SystemThumbnails().load(context, file, PX)

    private fun assertRed(picture: ImageBitmap?) {
        assertNotNull(picture)
        assertEquals(PX, picture!!.width)
        assertEquals(PX, picture.height)
        val middle = picture.asAndroidBitmap().getPixel(PX / 2, PX / 2)
        assertTrue("#%08x".format(middle), Color.red(middle) > 180 && Color.green(middle) < 70 && Color.blue(middle) < 70)
    }

    private companion object {
        const val PX = 147
    }
}
