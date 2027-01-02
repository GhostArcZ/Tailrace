package com.tailrace.app.engine.android

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.engine.ConsentRequiredException
import com.tailrace.app.engine.FilePartHandle
import com.tailrace.app.engine.FileRemoval
import com.tailrace.app.engine.FolderRules
import com.tailrace.app.engine.PartFiles
import com.tailrace.app.engine.PartHandle
import com.tailrace.app.engine.Published
import com.tailrace.app.engine.NameTakenException
import com.tailrace.app.engine.Publishing
import com.tailrace.app.engine.TransferException
import com.tailrace.app.engine.appendAll
import com.tailrace.app.engine.canGoOnFrom
import com.tailrace.app.engine.meetsFiles
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * A download is written straight into its destination as `<name>.part` and renamed when it is
 * finished ("Storage" in ARCHITECTURE.md): a file in the public Download folder (or the sub-folder chosen),
 * or a document in a folder picked with the system picker, written through its file descriptor.
 * Only the pieces of a streaming download stay in app storage until they are joined.
 */
@Singleton
class AndroidPartFiles @Inject constructor(
    @param:ApplicationContext private val context: Context,
    /** Settings → Sort into folders: the sub-folder a new part goes in. */
    private val rules: FolderRules,
) : PartFiles {
    private val resolver get() = context.contentResolver
    private val root: File get() = context.getExternalFilesDir(null) ?: context.filesDir
    private val partsDir: File get() = File(root, PARTS_DIR)

    /** Where files go on Android 8–10 without the storage permission: the app's own Download folder. */
    private val privateDownloads: File
        get() = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, FINISHED_DIR)

    /** Before 0.6: download id to a visible part file chosen for it. Only read to move old data. */
    private val legacyVisible by lazy { context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE) }

    override fun streamDir(id: Long): File = File(partsDir, "$id.stream")

    // region The part

    override suspend fun prepare(download: DownloadEntity): String {
        download.partLocation?.let { location -> if (partSize(location) != null) return location }
        return create(download, rules.subFolder(download))
    }

    /** [sub]: the sub-folder of the chosen folder it goes in, decided once, when it is first made. */
    private fun create(download: DownloadEntity, sub: String? = null): String = try {
        if (Publishing.isTreeUri(download.folder)) createDocument(download, sub) else createFile(download, sub).absolutePath
    } catch (e: TransferException) {
        throw e
    } catch (e: Exception) {
        throw TransferException(DownloadError.SAVE_FAILED, retryable = false, message = e.message ?: e.toString(), cause = e)
    }

    private fun createFile(download: DownloadEntity, sub: String?): File {
        val dir = fileDir(download.folder).let { if (sub == null) it else File(it, sub) }
        // Another download may make the folder at the same moment: only its absence afterwards is a failure.
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("Couldn't create the folder ${dir.path}")
        val name = "${download.fileName}.$PART_EXT"
        // Names that can't be made though no file has them: Android's media index can still list
        // a file another install of the app left there, and refuses that name to anyone else.
        val refused = HashSet<String>()
        var file = uniqueFile(dir, name, refused)
        // Another download can take the name between the check and the create (two with one name
        // starting at once): only a file this call made is used.
        while (!file.createNewFile()) {
            if (!file.exists()) {
                refused += file.name
                if (refused.size > MAX_REFUSED_NAMES) throw IOException("Couldn't create ${file.name} in ${dir.path}")
            }
            file = uniqueFile(dir, name, refused)
        }
        // Lists the file in Android's media index, which apps like Files read.
        if (!dir.startsWith(privateDownloads)) MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null, null)
        return file
    }

    private fun createDocument(download: DownloadEntity, sub: String?): String {
        val tree = download.folder.toUri()
        val granted = resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        if (!granted) throw TransferException(DownloadError.SAVE_FAILED, retryable = false, message = "Tailrace no longer has access to the chosen folder")
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val parent = if (sub == null) root else childFolder(tree, root, sub)
        // Document providers pick a unique name if this one is taken.
        val document = DocumentsContract.createDocument(resolver, parent, GENERIC_MIME, fitName("${download.fileName}.$PART_EXT"))
            ?: throw IOException("Couldn't create ${download.fileName} in the chosen folder")
        // Written at many places at once: the folder has to give a real file, as folders on the
        // device and the SD card do. Cloud folders don't.
        val writable = runCatching { resolver.openFileDescriptor(document, "rw")?.use { true } ?: false }.getOrDefault(false)
        if (!writable) {
            runCatching { DocumentsContract.deleteDocument(resolver, document) }
            throw TransferException(
                DownloadError.SAVE_FAILED,
                retryable = false,
                message = "The chosen folder can't be written to directly (a cloud folder?). Pick a folder on the device.",
            )
        }
        return document.toString()
    }

    /**
     * The folder [name] in [parent] of a picked folder, made when it isn't there yet. One at a
     * time: a provider asked twice makes "Videos" and "Videos (1)".
     */
    private fun childFolder(tree: Uri, parent: Uri, name: String): Uri = synchronized(folderLock) { findOrMakeFolder(tree, parent, name) }

    private val folderLock = Any()

    private fun findOrMakeFolder(tree: Uri, parent: Uri, name: String): Uri {
        findChildFolder(tree, parent, name)?.let { return it }
        return DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw IOException("Couldn't make the folder $name")
    }

    /**
     * The folder [document] is in, in a picked folder: the part may be in a sub-folder of it (Sort
     * into folders). The picked folder itself when the provider can't say.
     */
    fun documentParent(document: Uri, folder: String): Uri {
        val tree = folder.toUri()
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val path = runCatching { DocumentsContract.findDocumentPath(resolver, document)?.path }.getOrNull()
        val parentId = path?.takeIf { it.size >= 2 }?.get(path.size - 2) ?: return root
        return DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
    }

    /** The public Download folder (or its sub-folder [folder] names); the app's own on Android 8–10 without permission. */
    private fun fileDir(folder: String): File = if (canWritePublic()) publicDownloads(folder) else privateDownloads

    private fun canWritePublic(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun publicDownloads(folder: String): File {
        val sub = Publishing.relativeDownloadPath(folder).removePrefix("${Publishing.DOWNLOAD_DIR}/").trimEnd('/')
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return if (sub.isEmpty()) root else File(root, sub)
    }

    override fun openPart(location: String): PartHandle =
        if (isContent(location)) {
            val pfd = try {
                resolver.openFileDescriptor(location.toUri(), "rw")
            } catch (e: SecurityException) {
                throw TransferException(DownloadError.SAVE_FAILED, retryable = false, message = "Tailrace no longer has access to the chosen folder", cause = e)
            } ?: throw FileNotFoundException("can't open $location")
            DocumentPartHandle(pfd)
        } else {
            FilePartHandle(File(location))
        }

    override fun partSize(location: String): Long? =
        if (isContent(location)) {
            try {
                resolver.openFileDescriptor(location.toUri(), "r")?.use { it.statSize.coerceAtLeast(0) }
            } catch (e: FileNotFoundException) {
                null
            } catch (e: SecurityException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        } else {
            File(location).takeIf { it.isFile }?.length()
        }

    override fun reserve(part: PartHandle, totalBytes: Long) {
        val needed = totalBytes - part.channel.size()
        if (needed <= 0) return
        val storage = context.getSystemService(StorageManager::class.java)
        try {
            // Asks the system to clear cached data if needed, and fails if the space isn't there.
            storage.allocateBytes(part.fd, totalBytes)
        } catch (e: IOException) {
            // Some filesystems can't preallocate; fall back to the free space of the volume the
            // part is on (an SD card is not the one app storage is on).
            if (availableBytes(part) < needed) {
                throw TransferException(DownloadError.STORAGE_FULL, retryable = false, cause = e)
            }
        }
    }

    override fun availableBytes(folder: File): Long {
        val target = generateSequence(folder) { it.parentFile }.firstOrNull { it.exists() } ?: context.filesDir
        val storage = context.getSystemService(StorageManager::class.java)
        return runCatching { storage.getAllocatableBytes(storage.getUuidForPath(target)) }
            .recoverCatching { Os.statvfs(target.path).let { it.f_bavail * it.f_frsize } }
            .getOrDefault(Long.MAX_VALUE)
    }

    override fun availableBytes(part: PartHandle): Long =
        runCatching { Os.fstatvfs(part.fd).let { it.f_bavail * it.f_frsize } }.getOrDefault(Long.MAX_VALUE)

    override fun delete(download: DownloadEntity) {
        val id = download.id
        streamDir(id).deleteRecursively()
        if (download.kind == DownloadKind.TORRENT) {
            // Stored, and the app was stopped before it could be noted: a finished copy, which may be kept.
            if (download.finalPath != null && unfinishedCopies.getString(id.toString(), null) == download.finalPath) torrentCopyStored(id)
            dropUnfinishedCopy(id)
        }
        releaseName(id)
        download.partLocation?.let(::deletePart)
        legacyPrivatePart(id).delete()
        legacyVisiblePart(id)?.delete()
        legacyVisible.edit { remove(id.toString()) }
    }

    private fun deletePart(location: String) {
        if (isContent(location)) {
            runCatching { DocumentsContract.deleteDocument(resolver, location.toUri()) }
        } else {
            File(location).delete()
        }
    }

    // endregion

    // region Torrents

    /** Torrents saved to a picked folder: kept in internal storage until copied out. */
    private val torrentsRoot: File get() = torrentsRoot(context)

    override fun torrentScratch(id: Long): File = File(torrentsRoot, id.toString())

    override suspend fun torrentDir(download: DownloadEntity): File {
        // Decided once, when it first starts: a later change of Settings → Sort into folders doesn't move it.
        download.partLocation?.takeUnless(::isContent)?.let(::File)?.let { if (it.isDirectory) return it }
        // Finished (and started again to check its files): where its files are.
        download.finalPath?.takeUnless(::isContent)?.let(::File)?.parentFile?.let { if (it.isDirectory && !it.startsWith(torrentsRoot)) return it }
        val dir = plannedTorrentDir(download)
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw TransferException(DownloadError.SAVE_FAILED, retryable = false, message = "Couldn't create the folder ${dir.path}")
        }
        return dir
    }

    /** The folder a torrent that starts now is written in. */
    private suspend fun plannedTorrentDir(download: DownloadEntity): File =
        if (Publishing.isTreeUri(download.folder)) {
            // A picked folder that is a real folder libtorrent can write in (in Download or
            // Documents, or anywhere on the phone or an SD card with All files access) is written
            // straight away, as Download is; others (a cloud folder, or no access) can only be
            // written through Android, so the torrent is copied there.
            mappedTorrentDir(download) ?: torrentScratch(download.id)
        } else {
            val sub = rules.subFolder(download)
            fileDir(download.folder).let { if (sub == null) it else File(it, sub) }
        }

    override suspend fun torrentWouldMeet(download: DownloadEntity, root: String, paths: List<String>): Boolean = withContext(Dispatchers.IO) {
        val dir = plannedTorrentDir(download)
        !isTorrentScratch(dir) && meetsFiles(dir, root, paths) && canGoOnFrom(dir, paths)
    }

    override fun lostFolderAccess(download: DownloadEntity): Boolean {
        if (!Publishing.isTreeUri(download.folder) || AllFilesAccess.granted()) return false
        val dir = download.partLocation?.takeUnless(::isContent)?.let(::File)
            ?: download.finalPath?.takeUnless(::isContent)?.let(::File)?.parentFile
            ?: return false
        return !isTorrentScratch(dir) && treePath(download.folder) == null
    }

    override suspend fun mappedTorrentDir(download: DownloadEntity): File? {
        if (!Publishing.isTreeUri(download.folder)) return null
        val base = treePath(download.folder) ?: return null
        return rules.subFolder(download)?.let { File(base, it) } ?: base
    }

    override fun torrentFileLocation(root: String, relative: String?): String? = fileInTorrent(root, relative)

    override fun torrentWritesInPlace(folder: String): Boolean = !Publishing.isTreeUri(folder) || treePath(folder) != null

    override fun isTorrentScratch(dir: File): Boolean = dir.absoluteFile.startsWith(torrentsRoot.absoluteFile)

    override fun openableTorrentFile(file: File): String? =
        if (isTorrentScratch(file)) TorrentDataProvider.uriFor(context, file)?.toString() else file.absolutePath

    /**
     * The folder a picked folder is, as a path, when libtorrent can write in it by its path (see
     * [localPath]) and a file can be made in it; null for anything else.
     */
    private fun treePath(folder: String): File? {
        val uri = folder.toUri()
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        return localPath(uri.authority, id)?.takeIf { it.isDirectory && canMakeFilesIn(it) }
    }

    override fun localCopy(location: String): File? {
        if (!isContent(location)) return null
        val uri = location.toUri()
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        return localPath(uri.authority, id)?.takeIf { it.exists() && it.parentFile?.let(::canMakeFilesIn) == true }
    }

    /**
     * The path a document of the device's storage is, when an app may write there by path: inside
     * Download or Documents (where an app may make files of any kind), or, with All files access,
     * anywhere on the phone or an SD card but Android/data and Android/obb. Null for others.
     */
    private fun localPath(authority: String?, id: String): File? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        @Suppress("DEPRECATION")
        val storage = Environment.getExternalStorageDirectory()
        val anywhere = AllFilesAccess.granted()
        val path = when (authority) {
            EXTERNAL_STORAGE_AUTHORITY -> when {
                id.startsWith("primary:") -> File(storage, id.removePrefix("primary:"))
                // Some devices' "Documents" root.
                id.startsWith("home:") -> File(File(storage, Environment.DIRECTORY_DOCUMENTS), id.removePrefix("home:"))
                // A removable volume (an SD card, a USB drive): "<its id>:<path>".
                anywhere && id.contains(':') -> volumeDir(id.substringBefore(':'))?.let { File(it, id.substringAfter(':')) }
                else -> null
            }
            DOWNLOADS_AUTHORITY -> when {
                id.startsWith("raw:") -> File(id.removePrefix("raw:"))
                id == "downloads" -> File(storage, Environment.DIRECTORY_DOWNLOADS)
                else -> null
            }
            else -> null
        } ?: return null
        val file = runCatching { path.canonicalFile }.getOrNull() ?: return null
        if (anywhere) {
            // Each volume's Android/data and Android/obb are other apps' own (and FUSE-guarded).
            val volume = volumeRoots().firstOrNull { file.startsWith(it) } ?: return null
            val android = File(volume, "Android")
            return file.takeUnless { it.startsWith(File(android, "data")) || it.startsWith(File(android, "obb")) }
        }
        val allowed = listOf(Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_DOCUMENTS).mapNotNull { runCatching { File(storage, it).canonicalFile }.getOrNull() }
        return file.takeIf { allowed.any { file.startsWith(it) } }
    }

    /** The folders of the phone's storage volumes (its own and any SD card or USB drive mounted). */
    private fun volumeRoots(): List<File> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val manager = context.getSystemService(android.os.storage.StorageManager::class.java) ?: return emptyList()
        return manager.storageVolumes.mapNotNull { v -> v.directory?.let { runCatching { it.canonicalFile }.getOrNull() } }
    }

    /** The folder of the removable volume whose id (its file system's, "1234-ABCD") is [uuid]. */
    private fun volumeDir(uuid: String): File? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val manager = context.getSystemService(android.os.storage.StorageManager::class.java) ?: return null
        return manager.storageVolumes.firstOrNull { it.uuid.equals(uuid, ignoreCase = true) }?.directory
    }

    /** A file can be made (and removed) in [dir] by its path. */
    private fun canMakeFilesIn(dir: File): Boolean = runCatching {
        val probe = File(dir, ".tailrace-${System.nanoTime()}.tmp")
        probe.createNewFile().also { probe.delete() }
    }.getOrDefault(false)

    override fun announceFiles(paths: List<String>) {
        if (paths.isEmpty() || paths.all { it.startsWith(privateDownloads.path) }) return
        MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
    }

    override suspend fun exportTorrent(download: DownloadEntity, content: File): Published = withContext(Dispatchers.IO) {
        try {
            if (!content.exists()) throw FileNotFoundException("missing ${content.name}")
            if (!Publishing.isTreeUri(download.folder)) {
                Published(content.absolutePath, content.name)
            } else {
                exportToDocuments(download, content)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: TransferException) {
            throw e
        } catch (e: Exception) {
            val full = com.tailrace.app.engine.DiskErrors.isOutOfSpace(e)
            throw TransferException(if (full) DownloadError.STORAGE_FULL else DownloadError.SAVE_FAILED, retryable = false, message = e.message ?: e.toString(), cause = e)
        }
    }

    /** Into a folder picked with the system picker: a folder (or file) of its own, never merged into one already there. */
    private suspend fun exportToDocuments(download: DownloadEntity, content: File): Published {
        val tree = download.folder.toUri()
        val granted = resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        if (!granted) throw TransferException(DownloadError.SAVE_FAILED, retryable = false, message = "Tailrace no longer has access to the chosen folder")
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        // One the app was stopped in the middle of, or couldn't store: it would stay beside the new one.
        dropUnfinishedCopy(download.id)
        try {
            val top = copyIntoDocuments(tree, root, content) { made ->
                // Written down before anything is copied into it, for when the app is stopped meanwhile.
                unfinishedCopies.edit(commit = true) { putString(download.id.toString(), made.toString()) }
            }
            return Published(top.toString(), displayName(top) ?: content.name)
        } catch (e: Throwable) {
            // Half a copy is of no use, and nothing else knows of it (a full disk, a pause, a removal).
            dropUnfinishedCopy(download.id)
            throw e
        }
    }

    /** Copies into picked folders under way, by download: the document made for it. */
    private val unfinishedCopies by lazy { context.getSharedPreferences(COPIES_PREFS, Context.MODE_PRIVATE) }

    private fun dropUnfinishedCopy(id: Long) {
        val copy = unfinishedCopies.getString(id.toString(), null) ?: return
        runCatching { DocumentsContract.deleteDocument(resolver, copy.toUri()) }
        unfinishedCopies.edit { remove(id.toString()) }
    }

    override fun torrentCopyStored(id: Long) = unfinishedCopies.edit(commit = true) { remove(id.toString()) }

    /**
     * Copies [source] (a file, or a folder with all it holds) into the document folder [parent].
     * [onTop]: it is the torrent's content itself, and this is told the document made for it.
     */
    private suspend fun copyIntoDocuments(tree: Uri, parent: Uri, source: File, onTop: ((Uri) -> Unit)? = null): Uri {
        currentCoroutineContext().ensureActive()
        if (source.isDirectory) {
            // The torrent's own folder is always a new one (the provider picks a free name): deleting
            // the download later deletes it whole, so it must never be a folder that was already there.
            val folder = if (onTop != null) {
                DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, fitName(source.name))
                    ?.also(onTop) ?: throw IOException("Couldn't make the folder ${source.name}")
            } else {
                childFolder(tree, parent, fitName(source.name))
            }
            source.listFiles().orEmpty().sortedBy { it.name }.forEach { copyIntoDocuments(tree, folder, it) }
            return folder
        }
        val document = DocumentsContract.createDocument(resolver, parent, mimeTypeOf(source.name, null), fitName(source.name))
            ?: throw IOException("Couldn't create ${source.name} in the chosen folder")
        onTop?.invoke(document)
        try {
            val out = resolver.openOutputStream(document, "w") ?: throw IOException("can't write $document")
            out.use { output ->
                source.inputStream().use { input -> copyCancellable(input, output) }
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, document) }
            throw e
        }
        return document
    }

    private suspend fun copyCancellable(input: java.io.InputStream, output: java.io.OutputStream) {
        val ctx = currentCoroutineContext()
        val buffer = ByteArray(COPY_BUFFER)
        while (true) {
            ctx.ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            output.write(buffer, 0, n)
        }
    }

    override fun deleteTorrentFiles(dir: String, relativePaths: List<String>) {
        val base = File(dir).canonicalFile
        val gone = relativePaths.map { File(base, it).canonicalFile.absolutePath }
        super.deleteTorrentFiles(dir, relativePaths)
        // Gone from Android's media index too.
        if (gone.isNotEmpty() && !base.startsWith(privateDownloads)) MediaScannerConnection.scanFile(context, gone.toTypedArray(), null, null)
    }

    override suspend fun importTorrent(download: DownloadEntity, into: File, rootName: String): Boolean = withContext(Dispatchers.IO) {
        val top = download.finalPath?.takeIf(::isContent)?.toUri() ?: return@withContext false
        val tree = download.folder.toUri()
        // Without access to the picked folder its copy can't be read, nor a mended one made: said now, not after fetching it all.
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isWritePermission }) {
            throw TransferException(DownloadError.SAVE_FAILED, retryable = false, message = "Tailrace no longer has access to the chosen folder")
        }
        try {
            copyFromDocuments(tree, top, into, rootName)
            true
        } catch (e: FileNotFoundException) {
            // The copy is gone (deleted in the picked folder): nothing to bring back, it is all fetched again.
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: TransferException) {
            throw e
        } catch (e: Exception) {
            val full = com.tailrace.app.engine.DiskErrors.isOutOfSpace(e)
            throw TransferException(if (full) DownloadError.STORAGE_FULL else DownloadError.SAVE_FAILED, retryable = false, message = e.message ?: e.toString(), cause = e)
        }
    }

    /** Copies [document] (a file, or a folder with all it holds) into the folder [into], as [name] or its own name. */
    private suspend fun copyFromDocuments(tree: Uri, document: Uri, into: File, name: String? = null) {
        currentCoroutineContext().ensureActive()
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        // A document that is gone: providers answer with nothing, or with an exception.
        val (ownName, mime) = runCatching {
            resolver.query(document, columns, null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) to c.getString(1) else null }
        }.getOrNull() ?: throw FileNotFoundException("missing $document")
        // The provider's name for it: one that would leave [into] is no name.
        val target = File(into, name ?: ownName?.takeUnless { it.isEmpty() || it == "." || it == ".." || '/' in it } ?: throw IOException("no name for $document"))
        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
            if (!target.mkdirs() && !target.isDirectory) throw IOException("Couldn't make ${target.path}")
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(document))
            val ids = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }.orEmpty()
            ids.forEach { copyFromDocuments(tree, DocumentsContract.buildDocumentUriUsingTree(tree, it), target) }
        } else {
            val input = resolver.openInputStream(document) ?: throw IOException("can't read $document")
            input.use { source -> target.outputStream().use { copyCancellable(source, it) } }
        }
    }

    override fun deleteTorrentDocument(uri: String) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri.toUri()) }
    }

    // endregion

    // region Data from before 0.6

    private fun legacyPrivatePart(id: Long): File = File(partsDir, "$id.part")

    private fun legacyVisiblePart(id: Long): File? = legacyVisible.getString(id.toString(), null)?.let(::File)

    override suspend fun migrateLegacy(download: DownloadEntity): String? {
        val id = download.id
        // A visible part already sits in the download folder: it only has to be remembered here.
        legacyVisiblePart(id)?.let { visible ->
            legacyVisible.edit { remove(id.toString()) }
            if (visible.isFile) return visible.absolutePath
        }
        val old = legacyPrivatePart(id)
        if (!old.isFile) return null
        val location = create(download)
        try {
            if (isContent(location) || !old.renameTo(File(location))) {
                openPart(location).use { part ->
                    val context = currentCoroutineContext()
                    old.inputStream().channel.use { from -> part.channel.appendAll(from, at = 0) { context.ensureActive() } }
                    part.channel.force(false)
                }
            }
        } catch (e: Throwable) {
            // Also when it is cancelled: half a copy is of no use, and nothing else knows of it.
            deletePart(location)
            throw e
        }
        old.delete()
        return location
    }

    // endregion

    // region Finishing

    override fun finalLocation(download: DownloadEntity): String? {
        val part = download.partLocation?.takeUnless(::isContent)?.let(::File) ?: return null
        val dir = part.parentFile ?: return null
        val planned = download.finalPath?.takeUnless(::isContent)?.let(::File)?.takeIf { it.parentFile == dir }
        return synchronized(renameLock) {
            // Names other downloads were promised a moment ago and haven't taken yet are no longer free.
            val promised = plannedNames.filterValues { it != download.id }.keys
            plannedNames.values.remove(download.id)
            val name = when {
                // Planned before: still free, or already taken by this download's own rename.
                planned != null && planned.absolutePath !in promised && (!planned.exists() || !part.exists()) -> planned
                else -> uniqueFile(dir, download.fileName, promised.map(::File).filter { it.parentFile == dir }.mapTo(HashSet()) { it.name })
            }
            name.absolutePath.also { plannedNames[it] = download.id }
        }
    }

    override fun releaseName(id: Long) {
        synchronized(renameLock) { plannedNames.values.remove(id) }
    }

    /** Finished names given out by [finalLocation] and not taken yet, by path: whose each is. */
    private val plannedNames = HashMap<String, Long>()

    override fun publish(download: DownloadEntity): Published {
        val location = download.partLocation ?: throw FileNotFoundException("no part file for ${download.fileName}")
        val mime = mimeTypeOf(download.fileName, download.mimeType)
        return if (isContent(location)) publishDocument(location.toUri(), download, mime) else publishFile(File(location), download, mime)
    }

    private fun publishFile(part: File, download: DownloadEntity, mime: String): Published {
        val planned = download.finalPath?.takeUnless(::isContent)?.let(::File)
        if (!part.exists()) {
            // Renamed already, and the app stopped before it could say so.
            if (planned != null && planned.isFile) return Published(planned.absolutePath, planned.name)
            throw FileNotFoundException("missing ${part.name}")
        }
        val dir = part.parentFile ?: throw IOException("no folder for ${part.name}")
        // A rename replaces a file already under the target name: two downloads finishing under
        // one name at once must not both take it, so the check and the rename go one at a time.
        val target = synchronized(renameLock) {
            // The stored name was taken meanwhile: another is stored first, or an app stopped right
            // after this rename would find that other file under the stored one.
            if (planned != null && planned.parentFile == dir && planned.exists()) throw NameTakenException(planned.name)
            plannedNames.values.remove(download.id)
            val target = planned?.takeIf { it.parentFile == dir } ?: uniqueFile(dir, download.fileName)
            if (!part.renameTo(target)) throw IOException("Couldn't rename ${part.name} to ${target.name}")
            target
        }
        if (!dir.startsWith(privateDownloads)) MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return Published(target.absolutePath, target.name)
    }

    private fun publishDocument(part: Uri, download: DownloadEntity, mime: String): Published {
        if (partSize(part.toString()) == null) {
            // Renamed already, and the app stopped before it could say so: the provider may have
            // given the document a new id, so it is found by its name and size.
            renamedBefore(part, download)?.let { return Published(it.toString(), displayName(it) ?: download.fileName) }
            throw FileNotFoundException("missing ${download.fileName}.$PART_EXT")
        }
        // Null: the provider failed at it (one whose document keeps its address gives that address).
        val renamed = try {
            DocumentsContract.renameDocument(resolver, part, fitName(download.fileName))
        } catch (e: UnsupportedOperationException) {
            null
        }
        if (renamed != null) return Published(renamed.toString(), displayName(renamed) ?: download.fileName)
        // A folder that can't rename: a new document with the real name beside the part, then the part goes.
        val parent = documentParent(part, download.folder)
        val document = DocumentsContract.createDocument(resolver, parent, mime, fitName(download.fileName))
            ?: throw IOException("Couldn't create ${download.fileName} in the chosen folder")
        try {
            val out = resolver.openOutputStream(document, "w") ?: throw IOException("can't write $document")
            out.use { output ->
                open(part.toString()).use { input ->
                    val buffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        // Deleted or started over meanwhile (see [Finisher.publish]).
                        if (Thread.interrupted()) throw InterruptedException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                    }
                }
            }
        } catch (e: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, document) }
            throw e
        }
        deletePart(part.toString())
        return Published(document.toString(), displayName(document) ?: download.fileName)
    }

    /** Finds an existing sub-folder [name] inside [parent] without creating one. */
    private fun findChildFolder(tree: Uri, parent: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return runCatching {
            resolver.query(children, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == name && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        return@runCatching DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                    }
                }
                null
            }
        }.getOrNull()
    }

    /** The finished document in the chosen folder (or its Sort-into-folders sub-folder): name and full size. */
    private fun renamedBefore(part: Uri, download: DownloadEntity): Uri? = runCatching {
        val size = download.totalBytes ?: download.downloadedBytes
        val tree = download.folder.toUri()
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val candidateSubs = listOfNotNull(
            com.tailrace.app.domain.model.Organize.BY_TYPE.subFolder(download.category, download.url),
            com.tailrace.app.domain.model.Organize.BY_SITE.subFolder(download.category, download.url),
        ).distinct()
        val searchDirs = buildList {
            add(documentParent(part, download.folder))
            candidateSubs.forEach { sub -> findChildFolder(tree, root, sub)?.let { add(it) } }
            add(root)
        }.distinct()
        val expectedName = fitName(download.fileName)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE)
        for (parent in searchDirs) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
            resolver.query(children, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == expectedName && !c.isNull(2) && c.getLong(2) == size) {
                        return@runCatching DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                    }
                }
            }
        }
        null
    }.getOrNull()

    // endregion

    // region Deleting a finished file

    override fun deleteFinal(path: String, fileName: String, askUser: Boolean): FileRemoval {
        if (!isContent(path)) {
            val file = File(path)
            return when {
                !file.exists() -> FileRemoval.ALREADY_GONE
                file.delete() -> FileRemoval.DELETED
                // Not ours any more (after a reinstall): Android 11+ can ask the user for photos, videos and audio.
                else -> {
                    if (!askUser) return FileRemoval.LEFT_ON_DEVICE
                    val uri = mediaUriFor(file) ?: return FileRemoval.LEFT_ON_DEVICE
                    val request = deleteRequestFor(listOf(uri to fileName)) ?: return FileRemoval.LEFT_ON_DEVICE
                    throw ConsentRequiredException(request)
                }
            }
        }
        val uri = path.toUri()
        return try {
            if (uri.authority == MediaStore.AUTHORITY) deleteMedia(uri, fileName, askUser) else deleteDocument(uri)
        } catch (e: FileNotFoundException) {
            FileRemoval.ALREADY_GONE
        } catch (e: SecurityException) {
            if (!askUser) return FileRemoval.LEFT_ON_DEVICE
            throw consentFor(uri, fileName, e) ?: return FileRemoval.LEFT_ON_DEVICE
        }
    }

    private fun deleteMedia(uri: Uri, fileName: String, askUser: Boolean): FileRemoval {
        if (resolver.delete(uri, null, null) > 0) return FileRemoval.DELETED
        // Nothing deleted. Android 11+ hides files the app no longer owns (after a reinstall)
        // instead of refusing, so tell "already gone" from "there, but not ours" by opening it.
        return when (probe(uri)) {
            Visibility.MISSING -> FileRemoval.ALREADY_GONE
            Visibility.NOT_OURS -> {
                // Asked once only: an approval the system can't act on must not ask again.
                if (!askUser) return FileRemoval.LEFT_ON_DEVICE
                val request = deleteRequestFor(listOf(uri to fileName)) ?: return FileRemoval.LEFT_ON_DEVICE
                throw ConsentRequiredException(request)
            }
            Visibility.VISIBLE -> FileRemoval.LEFT_ON_DEVICE
        }
    }

    private fun deleteDocument(uri: Uri): FileRemoval =
        if (DocumentsContract.deleteDocument(resolver, uri)) FileRemoval.DELETED else FileRemoval.LEFT_ON_DEVICE

    private enum class Visibility { VISIBLE, MISSING, NOT_OURS }

    private fun probe(uri: Uri): Visibility = try {
        resolver.openFileDescriptor(uri, "r")?.use { Visibility.VISIBLE } ?: Visibility.MISSING
    } catch (e: FileNotFoundException) {
        Visibility.MISSING
    } catch (e: SecurityException) {
        Visibility.NOT_OURS
    }

    /** The media index's entry for a file in shared storage (Android 11+), for the system's delete dialog. */
    private fun mediaUriFor(file: File): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        return runCatching {
            @Suppress("DEPRECATION")
            resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DATA} = ?", arrayOf(file.absolutePath), null)
                ?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null }
        }.getOrNull()
    }

    override fun deleteRequest(files: List<Pair<String, String>>): Any? =
        deleteRequestFor(
            files.mapNotNull { (location, name) ->
                if (isContent(location)) location.toUri() to name else mediaUriFor(File(location))?.let { it to name }
            },
        )

    /**
     * The system's "Allow Tailrace to delete these files?" dialog (Android 11+). It only takes
     * URIs of the image, audio and video collections (Downloads and Files URIs are refused), and
     * on approval deletes only items that really are photos, videos or audio. Other files the app
     * no longer owns can't be deleted by it at all, so they get no dialog.
     */
    private fun deleteRequestFor(items: List<Pair<Uri, String>>): IntentSender? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val uris = items.filter { it.first.authority == MediaStore.AUTHORITY }.mapNotNull { (uri, name) -> asMediaUri(uri, name) }
        if (uris.isEmpty()) return null
        return try {
            MediaStore.createDeleteRequest(resolver, uris).intentSender
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun asMediaUri(uri: Uri, fileName: String): Uri? {
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0 } ?: return null
        val volume = runCatching { MediaStore.getVolumeName(uri) }.getOrNull() ?: return null
        val mime = mimeTypeOf(fileName, null)
        return when {
            mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(volume, id)
            mime.startsWith("audio/") -> MediaStore.Audio.Media.getContentUri(volume, id)
            mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(volume, id)
            else -> null
        }
    }

    /** Android 10 refuses with a RecoverableSecurityException that carries its own dialog. */
    private fun consentFor(uri: Uri, fileName: String, e: SecurityException): ConsentRequiredException? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri.authority == MediaStore.AUTHORITY ->
            deleteRequestFor(listOf(uri to fileName))?.let(::ConsentRequiredException)
        Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && e is RecoverableSecurityException ->
            ConsentRequiredException(e.userAction.actionIntent.intentSender)
        else -> null
    }

    // endregion

    override fun writeCompanion(download: DownloadEntity, name: String, mimeType: String, bytes: ByteArray): String? {
        val part = download.partLocation ?: return null
        if (!isContent(part)) {
            val dir = File(part).parentFile ?: return null
            val file = synchronized(renameLock) { uniqueFile(dir, name).also { it.writeBytes(bytes) } }
            if (!dir.startsWith(privateDownloads)) MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mimeType), null)
            return file.absolutePath
        }
        val parent = documentParent(part.toUri(), download.folder)
        val document = DocumentsContract.createDocument(resolver, parent, mimeType, fitName(name)) ?: return null
        val written = runCatching {
            resolver.openOutputStream(document, "w")?.use { it.write(bytes); true } ?: false
        }.getOrDefault(false)
        if (!written) {
            runCatching { DocumentsContract.deleteDocument(resolver, document) }
            return null
        }
        return document.toString()
    }

    override fun open(path: String): InputStream =
        if (isContent(path)) {
            resolver.openInputStream(path.toUri()) ?: throw IOException("can't open $path")
        } else {
            File(path).inputStream()
        }

    internal fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun uniqueFile(dir: File, wanted: String, refused: Set<String> = emptySet()): File {
        val name = fitName(wanted)
        fun taken(f: File) = f.exists() || f.name in refused
        var candidate = File(dir, name)
        if (!taken(candidate)) return candidate
        // "video.mp4.part" is numbered "video (1).mp4.part": the number before the file's own extension.
        val part = if (name.endsWith(".$PART_EXT")) ".$PART_EXT" else ""
        val stem = name.removeSuffix(part)
        val base = stem.substringBeforeLast('.', stem)
        val ext = stem.substringAfterLast('.', "").let { if (it.isEmpty() || it == stem) "" else ".$it" } + part
        var n = 1
        // [fitName] leaves room for " (n)".
        while (taken(candidate)) candidate = File(dir, "$base (${n++})$ext")
        return candidate
    }

    private fun isContent(location: String) = location.startsWith("content://")

    private val renameLock = Any()

    /** A document's file descriptor, opened for reading and writing. */
    private class DocumentPartHandle(private val pfd: ParcelFileDescriptor) : PartHandle {
        private val stream = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        override val channel: FileChannel get() = stream.channel
        override val fd: FileDescriptor get() = pfd.fileDescriptor

        override fun setLength(bytes: Long) {
            try {
                Os.ftruncate(pfd.fileDescriptor, bytes)
            } catch (e: ErrnoException) {
                throw IOException("Couldn't size the file: ${e.message}", e)
            }
        }

        override fun close() = stream.close()
    }

    companion object {
        private const val PARTS_DIR = "parts"
        private const val TORRENTS_DIR = "torrent-data"

        /** Where torrents for picked folders libtorrent can't write in are kept until copied out. */
        fun torrentsRoot(context: Context): File = File(context.noBackupFilesDir, TORRENTS_DIR)
        private const val FINISHED_DIR = "downloads"
        private const val PART_EXT = "part"
        private const val COPIES_PREFS = "unfinished_copies"
        private const val LEGACY_PREFS = "visible_parts"
        private const val COPY_BUFFER = 1 shl 20
        private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

        /** See [PartFiles.torrentFileLocation]. */
        fun fileInTorrent(root: String, relative: String?): String? {
            if (!root.startsWith("content://")) return if (relative == null) root else File(root, relative).absolutePath
            if (relative == null) return root
            // The device's own storage names its documents by path: a file's is its folder's plus its path.
            val uri = root.toUri()
            if (uri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
            return runCatching {
                val tree = DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri))
                DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(uri) + "/" + relative).toString()
            }.getOrNull()
        }
        private const val DOWNLOADS_AUTHORITY = "com.android.providers.downloads.documents"
        private const val GENERIC_MIME = "application/octet-stream"

        /** Names the media index refuses (see createFile) tried before giving up. */
        private const val MAX_REFUSED_NAMES = 20

        /** Bytes a file name may have (Linux NAME_MAX), less room for " (99)" when the name is taken. */
        private const val NAME_BYTES = 255 - 8

        /**
         * [name] shortened to what a folder takes, its extension kept: `<name>.part` can be too
         * long where the finished name fits, and a name in Chinese or Japanese takes three bytes a
         * character.
         */
        fun fitName(name: String, bytes: Int = NAME_BYTES): String {
            if (name.toByteArray().size <= bytes) return name
            // A part keeps the finished name's extension too: "<…>.mp4.part".
            val part = ".$PART_EXT"
            if (name.endsWith(part) && name.length > part.length) return fitName(name.removeSuffix(part), bytes - part.length) + part
            val ext = name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 16 }?.let { ".$it" } ?: ""
            var base = name.removeSuffix(ext)
            while (base.isNotEmpty() && (base + ext).toByteArray().size > bytes) {
                // Never cut a surrogate pair in half.
                base = base.dropLast(if (base.length >= 2 && base[base.length - 1].isLowSurrogate()) 2 else 1)
            }
            return base + ext
        }

        /** The server's type when it's specific, else one guessed from the extension. */
        fun mimeTypeOf(fileName: String, serverType: String?): String {
            serverType?.takeIf { it.isNotBlank() && it != GENERIC_MIME }?.let { return it }
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: GENERIC_MIME
        }

        /** Opens the system's Downloads view. */
        fun viewDownloadsIntent(): Intent = Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
    }
}
