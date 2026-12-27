package com.tailrace.app.engine

import android.app.Application
import android.content.Context
import com.tailrace.app.FakeDocuments
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.android.AndroidPartFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** A torrent's copy in a picked folder is noted while it is made: what a removal does with the note. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class TorrentCopyTest {
    @get:Rule val temp = TemporaryFolder()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val files by lazy { AndroidPartFiles(context, FolderRules.None) }
    private lateinit var documents: FakeDocuments
    private lateinit var copy: File

    @Before
    fun setUp() {
        documents = FakeDocuments.start(temp.root)
        copy = temp.newFile("Show").apply { writeText("whole") }
        notes().edit().putString("7", documents.uri("Show").toString()).commit()
    }

    private fun notes() = context.getSharedPreferences("unfinished_copies", Context.MODE_PRIVATE)

    private fun torrent(finalPath: String?) = DownloadEntity(
        id = 7, url = "magnet:?xt=urn:btih:abc", fileName = "Show", category = FileCategory.VIDEO, status = DownloadStatus.COMPLETED,
        connections = 1, createdAt = 0, folder = "Download", kind = DownloadKind.TORRENT, finalPath = finalPath,
    )

    @Test
    fun `a finished copy the app was stopped just after is not taken for a leftover`() {
        files.delete(torrent(finalPath = documents.uri("Show").toString()))
        assertEquals("whole", copy.readText())
        assertTrue("the note goes", notes().all.isEmpty())
    }

    @Test
    fun `half a copy goes with the download`() {
        files.delete(torrent(finalPath = null))
        assertFalse(copy.exists())
        assertTrue(notes().all.isEmpty())
    }
}
