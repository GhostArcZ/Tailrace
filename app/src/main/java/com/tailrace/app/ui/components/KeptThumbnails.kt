package com.tailrace.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.tailrace.app.engine.writeAtomically
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * The pictures made before, one small file for each download, so that opening the app again doesn't
 * make them all anew. They are in the app's cache, which Android may empty when space is short.
 */
class KeptThumbnails(private val dir: File) {
    constructor(context: Context) : this(File(context.cacheDir, "thumbnails"))

    fun read(file: ThumbnailOf, px: Int): Bitmap? = BitmapFactory.decodeFile(fileFor(file, px).path)

    /** In place of the picture kept for the same download before, of a file it no longer has. */
    fun write(file: ThumbnailOf, px: Int, picture: Bitmap) {
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        val bytes = ByteArrayOutputStream().also { picture.compress(format, QUALITY, it) }.toByteArray()
        val target = fileFor(file, px)
        target.writeAtomically(bytes)
        dir.listFiles().orEmpty().filter { it != target && idOf(it) == file.downloadId }.forEach { it.delete() }
    }

    /** Deletes the pictures of downloads that are gone from the list. */
    fun keepOnly(downloadIds: Set<Long>) {
        dir.listFiles().orEmpty().filter { idOf(it) !in downloadIds }.forEach { it.delete() }
    }

    private fun idOf(kept: File): Long? = kept.name.substringBefore('-').toLongOrNull()

    /** Named after all that tells the file from another in its place, so a picture is never shown for the wrong one. */
    private fun fileFor(file: ThumbnailOf, px: Int): File {
        // A document's date would take a question to its folder's app each time: when it was finished tells enough.
        val changed = if (file.location.startsWith("content:")) 0 else file.path().lastModified()
        val version = UUID.nameUUIDFromBytes("${file.location}|${file.bytes}|${file.finishedAt}|$changed|$px".toByteArray())
        return File(dir, "${file.downloadId}-$version.webp")
    }

    private companion object {
        const val QUALITY = 85
    }
}
