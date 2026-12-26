package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import java.io.File

/** Part files in a temporary folder, for engine tests: download `id` is always written to `<id>.part`. */
open class TempPartFiles(private val dir: File) : PartFiles {
    fun partFile(id: Long) = File(dir, "$id.part")

    override suspend fun prepare(download: DownloadEntity): String =
        partFile(download.id).apply {
            parentFile?.mkdirs()
            createNewFile()
        }.absolutePath

    override fun openPart(location: String): PartHandle = FilePartHandle(File(location))
    override fun partSize(location: String) = File(location).takeIf { it.isFile }?.length()
    override fun streamDir(id: Long) = File(dir, "$id.stream")
    override fun reserve(part: PartHandle, totalBytes: Long) = Unit
    override fun availableBytes(folder: File): Long = folder.usableSpace
    override fun delete(download: DownloadEntity) {
        streamDir(download.id).deleteRecursively()
        partFile(download.id).delete()
    }
    override fun publish(download: DownloadEntity) = Published(partFile(download.id).absolutePath, download.fileName)
    override fun deleteFinal(path: String, fileName: String, askUser: Boolean) = FileRemoval.DELETED
    override fun open(path: String) = File(path).inputStream()
}
