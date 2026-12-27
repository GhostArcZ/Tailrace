package com.tailrace.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import org.robolectric.Robolectric
import java.io.File

/** The phone's own file app, as far as a picked file is read, written and deleted: documents are files in [dir]. */
class FakeDocuments : ContentProvider() {
    lateinit var dir: File

    /** A full disk, or a cloud folder that is offline: no file can be written. */
    var refusesWriting = false

    fun uri(name: String): Uri = Uri.parse("content://$AUTHORITY/document/$name")

    private fun file(uri: Uri) = File(dir, uri.lastPathSegment!!)

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
        if (refusesWriting && 'w' in mode) null else ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == "android:deleteDocument") {
            @Suppress("DEPRECATION")
            file(extras!!.getParcelable("uri")!!).deleteRecursively()
        }
        return Bundle()
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    companion object {
        private const val AUTHORITY = "com.example.documents"

        fun start(dir: File): FakeDocuments = Robolectric.buildContentProvider(FakeDocuments::class.java).create(AUTHORITY).get().also { it.dir = dir }
    }
}
