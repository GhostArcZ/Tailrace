package com.tailrace.app.engine

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Errors of the disk, said the same way wherever they are met. */
object DiskErrors {
    /** The disk is full: "No space left on device" (ENOSPC), in [e] or anything that caused it. */
    fun isOutOfSpace(e: Throwable?): Boolean = generateSequence(e) { it.cause }.any { isOutOfSpace(it.message) }

    /** The same for an error's text alone (libtorrent's, for one). */
    fun isOutOfSpace(message: String?): Boolean =
        message.orEmpty().let { it.contains("ENOSPC") || it.contains("No space left", ignoreCase = true) }
}

/**
 * Writes [bytes] to this file through a temporary one beside it, fsynced and renamed into place:
 * a crash midway leaves the old content, never half of the new.
 */
fun File.writeAtomically(bytes: ByteArray) {
    parentFile?.mkdirs()
    val tmp = File(parentFile, "$name.tmp")
    FileOutputStream(tmp).use { out ->
        out.write(bytes)
        out.flush()
        runCatching { out.fd.sync() }
    }
    if (!tmp.renameTo(this)) {
        if (exists() && !delete()) {
            tmp.delete()
            throw IOException("Couldn't replace $path")
        }
        if (!tmp.renameTo(this)) {
            tmp.delete()
            throw IOException("Couldn't rename ${tmp.path} to $path")
        }
    }
}
