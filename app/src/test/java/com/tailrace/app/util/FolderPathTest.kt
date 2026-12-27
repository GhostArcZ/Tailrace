package com.tailrace.app.util

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class FolderPathTest {
    private val phone = "/storage/emulated/0"
    private val tree = "content://com.android.externalstorage.documents/tree"

    @Test
    fun aFolderInDownloadHasItsWholePath() {
        assertEquals("$phone/Download", folderPath("Download", phone))
        assertEquals("$phone/Download/Tailrace", folderPath("Download/Tailrace", phone))
        assertEquals("$phone/Download", folderPath("/Download/", phone))
    }

    @Test
    fun aPickedFolderHasItsPathOnThePhoneOrTheCard() {
        assertEquals("$phone/Movies/Films", folderPath("$tree/primary%3AMovies%2FFilms", phone))
        assertEquals(phone, folderPath("$tree/primary%3A", phone))
        assertEquals("$phone/Documents/Books", folderPath("$tree/home%3ABooks", phone))
        assertEquals("/storage/ABCD-1234/Movies", folderPath("$tree/ABCD-1234%3AMovies", phone))
        assertEquals("/storage/ABCD-1234", folderPath("$tree/ABCD-1234%3A", phone))
    }

    @Test
    fun aFolderPickedUnderDownloadsHasItsPathToo() {
        val downloads = "content://com.android.providers.downloads.documents/tree"
        assertEquals("$phone/Download", folderPath("$downloads/downloads", phone))
        assertEquals("$phone/Download/Films", folderPath("$downloads/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2FFilms", phone))
    }

    @Test
    fun anotherAppsFolderKeepsItsName() {
        assertNull(documentPath("com.example.cloud", "root:Films", phone))
        assertEquals("Films", folderPath("content://com.example.cloud/tree/root%3AFilms", phone))
    }

    @Test
    fun aDownloadSaysTheFolderItsFileIsIn() {
        // Sorted into a folder of its kind, finished and while it is made.
        assertEquals("$phone/Download/Videos", savedPath("Download", "$phone/Download/Videos/film.mp4", storage = phone))
        assertEquals("$phone/Download/Videos", savedPath("Download", null, "$phone/Download/Videos/film.mp4.part", phone))
        assertEquals("$phone/Movies/Videos", savedPath("$tree/primary%3AMovies", "$tree/primary%3AMovies/document/primary%3AMovies%2FVideos%2Ffilm.mp4", storage = phone))
        // Not started, or made in the app's own storage first.
        assertEquals("$phone/Download", savedPath("Download", null, storage = phone))
        assertEquals("$phone/Download", savedPath("Download", null, "$phone/Android/data/com.tailrace.app/files/parts/7.part", phone))
        val scratch = "/data/user/0/com.tailrace.app/no_backup/torrent-data/7"
        assertEquals("$phone/Movies", savedPath("$tree/primary%3AMovies", "$scratch/Films", scratch, phone))
        assertEquals("Films", savedPath("content://com.example.cloud/tree/root%3AFilms", "$scratch/Films", scratch, phone))
        // A torrent written in the picked folder by its path, also sorted into a folder there.
        assertEquals("$phone/Movies", savedPath("$tree/primary%3AMovies", "$phone/Movies/Film", "$phone/Movies", phone))
        assertEquals("$phone/Movies/Videos", savedPath("$tree/primary%3AMovies", "$phone/Movies/Videos/Film", "$phone/Movies/Videos", phone))
        // A folder whose name only starts the same is another one.
        assertEquals("$phone/Movies", savedPath("$tree/primary%3AMovies", "$phone/Movies2/film.mp4", storage = phone))
        // Listed by Android's media index, which doesn't say where.
        assertEquals("$phone/Download", savedPath("Download", "content://media/external/downloads/7", storage = phone))
    }
}
