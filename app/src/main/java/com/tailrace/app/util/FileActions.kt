package com.tailrace.app.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.tailrace.app.engine.Publishing
import com.tailrace.app.engine.android.AndroidPartFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Opening, sharing and locating finished files. Results say why something didn't work. */
object FileActions {
    enum class Result { DONE, MISSING, NO_APP, TOO_MANY }

    /** Android hands what is shared to the other app in one piece, which holds only so many addresses. */
    const val MAX_SHARED = 300

    /** A URI other apps can read: content URIs as they are, file paths via FileProvider. */
    fun shareableUri(context: Context, location: String): Uri? =
        if (location.startsWith("content://")) {
            location.toUri()
        } else {
            val file = File(location)
            // A file outside the folders the provider shares can't be handed out: null, never a crash.
            if (!file.isFile) null else runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", file) }.getOrNull()
        }

    /** Whether the file is there: a document is opened to see that, which its app may take a while over. */
    suspend fun exists(context: Context, location: String): Boolean = withContext(Dispatchers.IO) {
        if (location.startsWith("content://")) {
            runCatching { context.contentResolver.openFileDescriptor(location.toUri(), "r")?.use { true } ?: false }.getOrDefault(false)
        } else {
            File(location).isFile
        }
    }

    /** The folder the user picked that the document at [location] is in; null for a file anywhere else. */
    fun pickedFolderOf(location: String): String? =
        location.takeIf { it.startsWith("content://") && "/tree/" in it && "/document/" in it }?.substringBefore("/document/")

    /** An app: opening it would be to install it. */
    fun isApk(fileName: String, mimeType: String?): Boolean =
        fileName.endsWith(".apk", ignoreCase = true) || mimeType.isType("application/vnd.android.package-archive")

    fun isTorrent(fileName: String, mimeType: String?): Boolean =
        fileName.endsWith(".torrent", ignoreCase = true) || mimeType.isType("application/x-bittorrent")

    /** As servers write them: in any case, and maybe with something after a semicolon. */
    private fun String?.isType(type: String): Boolean = this?.substringBefore(';')?.trim().equals(type, ignoreCase = true)

    fun viewIntent(context: Context, location: String, fileName: String, mimeType: String?): Intent? {
        val uri = shareableUri(context, location) ?: return null
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, AndroidPartFiles.mimeTypeOf(fileName, mimeType))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    suspend fun open(context: Context, location: String?, fileName: String, mimeType: String?): Result =
        if (location == null || !exists(context, location)) Result.MISSING else openNow(context, location, fileName, mimeType)

    /** [open] without a look at whether a document is still there. */
    fun openNow(context: Context, location: String, fileName: String, mimeType: String?): Result {
        val intent = viewIntent(context, location, fileName, mimeType) ?: return Result.MISSING
        // A torrent file opens in Tailrace's own Add torrent sheet, not in whichever app claims it.
        if (isTorrent(fileName, mimeType)) intent.setDataAndType(intent.data, "application/x-bittorrent").setPackage(context.packageName)
        // Launched directly (not via a chooser): Android still asks which app, and when none
        // can open it we get ActivityNotFoundException and can say so ourselves.
        return launch(context, intent)
    }

    suspend fun share(context: Context, location: String?, fileName: String, mimeType: String?): Result {
        if (location == null || !exists(context, location)) return Result.MISSING
        val uri = shareableUri(context, location) ?: return Result.MISSING
        val send = Intent(Intent.ACTION_SEND)
            .setType(AndroidPartFiles.mimeTypeOf(fileName, mimeType))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // ClipData carries the grant through the chooser; the chooser itself also needs read
        // access to show the file's name and preview instead of a bare ID.
        val clip = ClipData.newRawUri(fileName, uri)
        send.clipData = clip
        val chooser = Intent.createChooser(send, fileName).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        chooser.clipData = clip
        return launch(context, chooser)
    }

    /** Sends several files to one app at once; files that are gone are left out. [files]: location, name and type. */
    suspend fun shareMany(context: Context, files: List<Triple<String, String, String?>>): Result {
        if (files.size > MAX_SHARED) return Result.TOO_MANY
        // Each one is opened to see that it is there, which takes a moment for hundreds.
        val shared = withContext(Dispatchers.IO) {
            files.mapNotNull { (location, name, mime) ->
                if (!exists(context, location)) return@mapNotNull null
                shareableUri(context, location)?.let { Triple(it, name, mime) }
            }
        }
        if (shared.isEmpty()) return Result.MISSING
        val types = shared.map { AndroidPartFiles.mimeTypeOf(it.second, it.third) }.distinct()
        // One kind for all ("image/*" for several kinds of images), "*/*" for a mix.
        val type = types.singleOrNull() ?: types.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*"
        val send = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType(type)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(shared.map { it.first }))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val clip = ClipData.newRawUri(shared.first().second, shared.first().first)
        shared.drop(1).forEach { clip.addItem(ClipData.Item(it.first)) }
        send.clipData = clip
        val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        chooser.clipData = clip
        return launch(context, chooser)
    }

    /** The folder holding the file: the picked SAF folder, else the system Downloads view. */
    fun openFolder(context: Context, folder: String): Result {
        if (Publishing.isTreeUri(folder)) {
            val tree = folder.toUri()
            val document = runCatching {
                DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            }.getOrNull()
            if (document != null) {
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(document, DocumentsContract.Document.MIME_TYPE_DIR)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (launch(context, intent) == Result.DONE) return Result.DONE
            }
        }
        return launch(context, AndroidPartFiles.viewDownloadsIntent())
    }

    private fun launch(context: Context, intent: Intent): Result = try {
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        Result.DONE
    } catch (e: ActivityNotFoundException) {
        Result.NO_APP
    } catch (e: SecurityException) {
        Result.MISSING
    } catch (e: RuntimeException) {
        // More than Android hands over at once, after all (long names).
        if (e.cause is android.os.TransactionTooLargeException) Result.TOO_MANY else throw e
    }
}
