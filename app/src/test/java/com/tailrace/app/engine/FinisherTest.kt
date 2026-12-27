package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.engine.hash.Hasher
import com.tailrace.app.engine.stream.StreamTask
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FinisherTest {
    @get:Rule val temp = TemporaryFolder()

    private val store = FakeDownloadStore()

    /** Saves every video as "clip (1).mp4", as when "clip.mp4" is taken, and keeps what is written beside it. */
    private inner class RenamingFiles(dir: File) : TempPartFiles(dir) {
        val companions = mutableMapOf<String, String>()

        override fun publish(download: DownloadEntity) = Published(partFile(download.id).absolutePath, "clip (1).mp4")

        override fun writeCompanion(download: DownloadEntity, name: String, mimeType: String, bytes: ByteArray): String {
            companions[name] = String(bytes)
            return "/saved/$name"
        }
    }

    private suspend fun waitingToBeSaved(files: TempPartFiles, subtitles: String? = null): Long {
        val id = store.insert(
            DownloadEntity(
                url = "https://example.com/clip.m3u8",
                fileName = "clip.mp4",
                category = FileCategory.VIDEO,
                status = DownloadStatus.PUBLISHING,
                connections = 1,
                createdAt = 0,
                folder = "Download",
                kind = DownloadKind.STREAM,
                subtitleUrl = subtitles?.let { "https://example.com/subs/en" },
                subtitleLanguage = subtitles?.let { "en" },
            ),
        )
        files.prepare(store.get(id)!!).let { part -> store.update(id) { it.copy(partLocation = part) } }
        if (subtitles != null) {
            files.streamDir(id).apply { mkdirs() }.resolve(StreamTask.SUBTITLES_FILE).writeText(subtitles)
        }
        return id
    }

    @Test
    fun subtitlesAreNamedAfterTheNameTheVideoWasSavedUnder() = runBlocking {
        val files = RenamingFiles(temp.newFolder())
        val id = waitingToBeSaved(files, subtitles = "WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n")

        assertTrue(Finisher(store, files, TimeSource { 1 }).publish(id))

        assertEquals(setOf("clip (1).en.vtt"), files.companions.keys)
        val done = store.get(id)!!
        assertEquals("clip (1).mp4", done.fileName)
        assertEquals("/saved/clip (1).en.vtt", done.subtitlePath)
        assertFalse("the stream's folder is cleared", files.streamDir(id).exists())
    }

    @Test
    fun onlyTheCallThatCompletesADownloadSaysSo() = runBlocking {
        val files = RenamingFiles(temp.newFolder())
        val id = waitingToBeSaved(files)
        val finisher = Finisher(store, files, TimeSource { 1 })

        assertTrue(finisher.publish(id))
        // A second Keep anyway, or a reconcile that read the list before: nothing to do, and the
        // finish actions (unpacking an archive) must not run again.
        assertFalse(finisher.publish(id))
        assertEquals(DownloadStatus.COMPLETED, store.get(id)!!.status)
        assertTrue(files.companions.isEmpty())
    }

    /** The hash settings are edited (once) while the file is being read. */
    private inner class EditedWhileRead(dir: File, private val edit: suspend () -> Unit) : TempPartFiles(dir) {
        var reads = 0

        override fun open(path: String) = super.open(path).also { if (reads++ == 0) runBlocking { edit() } }
    }

    @Test
    fun anAlgorithmPickedDuringTheCheckIsTheOneThatCounts() = runBlocking {
        val body = ByteArray(1_000) { it.toByte() }
        var id = 0L
        val files = EditedWhileRead(temp.newFolder()) {
            store.update(id) { it.copy(hashAlgorithm = HashAlgorithm.MD5, expectedHash = Hasher.hexOf(HashAlgorithm.MD5, body)) }
        }
        id = waitingToBeSaved(files)
        files.partFile(id).writeBytes(body)
        store.update(id) { it.copy(status = DownloadStatus.VERIFYING, hashAlgorithm = HashAlgorithm.SHA256, expectedHash = Hasher.hexOf(HashAlgorithm.SHA256, body)) }

        assertTrue(Finisher(store, files, TimeSource { 1 }).verifyBeforePublish(id))

        val done = store.get(id)!!
        assertEquals(2, files.reads)
        assertEquals(VerifyState.VERIFIED, done.verifyState)
        assertEquals(Hasher.hexOf(HashAlgorithm.MD5, body), done.computedHash)
    }

    @Test
    fun aNameTakenJustBeforeTheRenameIsPlannedAgain() = runBlocking {
        val dir = temp.newFolder()
        var planned = 0
        val files = object : TempPartFiles(dir) {
            override fun finalLocation(download: DownloadEntity) = File(dir, "clip (${++planned}).mp4").absolutePath

            override fun publish(download: DownloadEntity): Published {
                // The name must be stored before the rename: the app may be stopped right after it.
                assertEquals(download.finalPath, runBlocking { store.get(download.id) }!!.finalPath)
                if (planned < 3) throw NameTakenException("clip ($planned).mp4")
                return Published(download.finalPath!!, "clip ($planned).mp4")
            }
        }
        val id = waitingToBeSaved(files)

        assertTrue(Finisher(store, files, TimeSource { 1 }).publish(id))
        assertEquals("clip (3).mp4", store.get(id)!!.fileName)
    }
}
