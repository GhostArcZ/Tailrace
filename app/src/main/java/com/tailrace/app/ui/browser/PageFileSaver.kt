package com.tailrace.app.ui.browser

import android.content.Context
import android.util.Log
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.domain.model.PAGE_MADE_LINK
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.UUID

/** Saves the files pages make themselves (see [PageFiles]) as finished downloads. */
internal class PageFileSaver(
    private val context: Context,
    private val downloads: DownloadRepository,
    /** Where to. */
    private val folder: suspend () -> String,
    /** A file was handed over, or couldn't be: its page needn't run for it any longer. */
    private val onHandedOver: () -> Unit,
) {
    private val name = MutableStateFlow<String?>(null)

    /** The names of those being saved; several pages can hand one over at once. Main thread. */
    private val running = ArrayList<String>()
    private val results = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)

    /** The name of the file being saved now, or null. */
    val saving: StateFlow<String?> = name

    /** How a save ended: the file's name, and whether it was saved. Kept until somebody reads it. */
    val saved: Flow<Pair<String, Boolean>> = results.receiveAsFlow()

    /** Saves [file] as [name]; [page]: the one that made it, null when the download isn't to tell. Main thread. */
    suspend fun save(file: PageFile, name: String, page: String?) {
        running += name
        this.name.value = name
        val saved = try {
            copy(file, name, page)
        } finally {
            running -= name
            this.name.value = running.lastOrNull()
            // Another one's page still has to run.
            if (running.isEmpty()) onHandedOver()
            file.release()
        }
        results.send(name to saved)
    }

    private suspend fun copy(file: PageFile, name: String, page: String?): Boolean {
        val dir = File(context.cacheDir, FOLDER)
        val id = UUID.randomUUID()
        val copy = File(dir, "$id")
        return try {
            withContext(Dispatchers.IO) {
                // Left by an app that was ended while it saved one.
                val old = System.currentTimeMillis() - KEEP_MS
                dir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
                dir.mkdirs()
            }
            file.writeTo(copy)
            val site = page?.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}/" }.orEmpty()
            downloads.addFile(copy, name, file.mimeType, "$PAGE_MADE_LINK$site$id", page, folder())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Tailrace", "Couldn't save a page's file", e)
            false
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { copy.delete() }
        }
    }

    private companion object {
        const val FOLDER = "page-files"
        const val KEEP_MS = 60 * 60 * 1000L
    }
}
