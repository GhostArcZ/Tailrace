package com.tailrace.app.engine.android

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri
import com.tailrace.app.background.DownloadNotifications
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.engine.CompletionActions
import com.tailrace.app.engine.ExtractTarget
import com.tailrace.app.engine.Publishing
import com.tailrace.app.engine.ZipExtractor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Settings → When a download finishes, the part that runs without the app on screen: a finished
 * ZIP archive is unpacked into a folder beside it ("photos.zip" → "photos/"), in the Download
 * folder or in a folder picked with the system picker. The result is a notification.
 */
@Singleton
class AndroidCompletionActions @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val files: AndroidPartFiles,
    private val notifications: DownloadNotifications,
) : CompletionActions {
    override suspend fun onCompleted(download: DownloadEntity) {
        if (!settings.settings.first().extractZips || !isZipArchive(download.fileName, download.mimeType)) return
        val location = download.finalPath ?: return
        if (!location.startsWith("content://") && File(location).isDirectory) return
        val job = currentCoroutineContext().job
        withContext(Dispatchers.IO) {
            val archiveSize = download.totalBytes ?: 0L
            val target = try {
                targetFor(download, location)
            } catch (e: Exception) {
                Log.w(TAG, "No folder to extract ${download.fileName} into", e)
                notifications.showExtractFailed(download, e.message)
                return@withContext
            }
            try {
                val result = files.open(location).use { input ->
                    ZipExtractor.extract(input, target.target, maxBytes = limitFor(archiveSize, location)) { job.ensureActive() }
                }
                (target.target as? FolderTarget)?.announce()
                notifications.showExtracted(download, result.files, target.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't extract ${download.fileName}", e)
                notifications.showExtractFailed(download, e.message)
            }
        }
    }

    /**
     * At most what the disk has free (less a margin), what a ZIP can reasonably grow to (it seldom
     * shrinks things more than tenfold, a bomb a thousandfold), and never past [MAX_BYTES].
     */
    private fun limitFor(archiveSize: Long, location: String): Long {
        val free = if (location.startsWith("content://")) {
            Long.MAX_VALUE
        } else {
            runCatching { StatFs(File(location).parent).availableBytes - FREE_MARGIN }.getOrDefault(Long.MAX_VALUE)
        }
        val ratio = if (archiveSize > 0) archiveSize * MAX_RATIO else MAX_BYTES
        return minOf(free, ratio, MAX_BYTES).coerceAtLeast(0)
    }

    private class Named(val target: ExtractTarget, val name: String)

    private fun targetFor(download: DownloadEntity, location: String): Named {
        val base = ZipExtractor.folderName(download.fileName)
        if (!location.startsWith("content://")) {
            val parent = File(location).parentFile ?: throw IOException("No folder for ${download.fileName}")
            var root = File(parent, base)
            var n = 1
            while (root.exists()) root = File(parent, "$base (${n++})")
            if (!root.mkdirs()) throw IOException("Couldn't make ${root.name}")
            return Named(FolderTarget(root), root.name)
        }
        if (!Publishing.isTreeUri(download.folder)) throw IOException("The archive isn't in a folder Tailrace can write to")
        // Beside the archive, which may be in a sub-folder of the picked folder (Sort into folders).
        val parent = files.documentParent(location.toUri(), download.folder)
        val root = DocumentsContract.createDocument(context.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, base)
            ?: throw IOException("Couldn't make the folder $base")
        return Named(DocumentTarget(root), files.displayName(root) ?: base)
    }

    /** A folder on the device, through file paths (the Download folder). */
    private inner class FolderTarget(private val root: File) : ExtractTarget {
        private val created = ArrayList<String>()

        override fun file(path: List<String>): OutputStream {
            val file = File(root, path.joinToString(File.separator))
            file.parentFile?.mkdirs()
            created += file.absolutePath
            return file.outputStream()
        }

        fun announce() {
            if (created.isNotEmpty()) files.announceFiles(created)
        }

        override fun discard() {
            created.clear()
            root.deleteRecursively()
        }
    }

    /** A folder picked with the system picker: its sub-folders and files are documents. */
    private inner class DocumentTarget(private val root: Uri) : ExtractTarget {
        private val folders = HashMap<List<String>, Uri>()

        private fun folder(path: List<String>): Uri {
            if (path.isEmpty()) return root
            folders[path]?.let { return it }
            val made = DocumentsContract.createDocument(context.contentResolver, folder(path.dropLast(1)), DocumentsContract.Document.MIME_TYPE_DIR, path.last())
                ?: throw IOException("Couldn't make the folder ${path.last()}")
            folders[path] = made
            return made
        }

        override fun file(path: List<String>): OutputStream {
            val name = path.last()
            val doc = DocumentsContract.createDocument(context.contentResolver, folder(path.dropLast(1)), AndroidPartFiles.mimeTypeOf(name, null), name)
                ?: throw IOException("Couldn't make $name")
            return context.contentResolver.openOutputStream(doc, "w") ?: throw IOException("Couldn't write $name")
        }

        override fun discard() {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, root) }
        }
    }

    private companion object {
        const val TAG = "Tailrace"
        const val MAX_RATIO = 100L
        const val MAX_BYTES = 20L shl 30
        const val FREE_MARGIN = 100L shl 20
    }
}

/**
 * Whether a finished file is an archive to unpack. Servers send APKs, Word files, EPUBs and comics
 * as `application/zip` too (they are ZIPs inside): a name with another extension is not one.
 */
internal fun isZipArchive(fileName: String, mimeType: String?): Boolean {
    if (fileName.endsWith(".zip", ignoreCase = true)) return true
    val zipType = mimeType == "application/zip" || mimeType == "application/x-zip-compressed"
    return zipType && '.' !in fileName
}
