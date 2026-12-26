package com.tailrace.app.data.backup

import android.content.Context
import android.provider.DocumentsContract
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject

/** A folder picked with Android's folder picker. */
class DocumentBackupFolder @Inject constructor(@param:ApplicationContext private val context: Context) : BackupFolder {
    override fun create(folder: String, name: String): String {
        val tree = folder.toUri()
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return DocumentsContract.createDocument(context.contentResolver, parent, "application/json", name)?.toString()
            ?: throw IOException("Can't create a file in the folder")
    }

    override fun open(file: String): OutputStream =
        context.contentResolver.openOutputStream(file.toUri(), "wt") ?: throw IOException("Can't write the file")

    override fun delete(file: String): Boolean = try {
        DocumentsContract.deleteDocument(context.contentResolver, file.toUri())
    } catch (e: FileNotFoundException) {
        true // The user deleted it.
    }
}
