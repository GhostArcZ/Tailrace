package com.tailrace.app.engine

import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.engine.hash.FileHasher
import com.tailrace.app.engine.hash.HashInput
import com.tailrace.app.engine.stream.StreamTask
import com.tailrace.app.engine.stream.Subtitles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What happens to a download once its bytes are all in: the check against its expected hash
 * (a mismatch keeps the file back, "quarantined"), then the rename that gives the part its real
 * name. Also hashes a file when the user asks. [DownloadEngine] decides when these run (once per
 * download, see `launchFinish`); this class only does them, each step guarded by the status, so a
 * step that is late or repeated changes nothing.
 */
internal class Finisher(
    private val store: DownloadStore,
    private val files: PartFiles,
    private val time: TimeSource,
    /** The name of libtorrent's file of pieces shared with skipped files, for a torrent. */
    private val partsFile: (Long) -> String? = { null },
) {
    private val _hashProgress = MutableStateFlow<Map<Long, Float>>(emptyMap())

    /** 0..1 while a file is being hashed (automatic check or manual verify). */
    val hashProgress: StateFlow<Map<Long, Float>> = _hashProgress.asStateFlow()

    fun clearProgress(id: Long) {
        _hashProgress.update { it - id }
    }

    /** True when the file matches; otherwise it is quarantined (kept private, not published). */
    suspend fun verifyBeforePublish(id: Long): Boolean {
        // Only a download waiting for its check: see [publish].
        var d = store.update(id) {
            if (it.status == DownloadStatus.VERIFYING) it.copy(verifyState = VerifyState.VERIFYING) else it
        } ?: return false
        if (d.status != DownloadStatus.VERIFYING) return false
        while (true) {
            val algorithm = d.hashAlgorithm ?: HashAlgorithm.Default
            val computed = try {
                hashFile(d, algorithm)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                store.update(id) {
                    // Paused or removed at the same moment: the user's choice stands.
                    if (it.status != DownloadStatus.VERIFYING) return@update it
                    it.copy(status = DownloadStatus.FAILED, error = DownloadError.UNKNOWN, errorDetail = e.message, verifyState = VerifyState.NONE)
                }
                return false
            }
            // Judged by the hash settings as they are now: they can be edited while the file is read.
            val after = store.update(id) {
                when {
                    // Another algorithm was picked meanwhile: the file is hashed again, with that one.
                    (it.hashAlgorithm ?: HashAlgorithm.Default) != algorithm -> it
                    verdict(it.expectedHash, computed) == VerifyState.MISMATCH -> it.copy(
                        status = DownloadStatus.QUARANTINED,
                        verifyState = VerifyState.MISMATCH,
                        computedHash = computed,
                        error = DownloadError.HASH_MISMATCH,
                    )
                    else -> it.copy(verifyState = verdict(it.expectedHash, computed), computedHash = computed)
                }
            } ?: return false
            if (after.verifyState != VerifyState.VERIFYING) return after.status == DownloadStatus.VERIFYING
            d = after
        }
    }

    /**
     * Gives the finished part its real name in its folder; the download is then complete. True
     * only when this call completed it.
     */
    suspend fun publish(id: Long): Boolean {
        // Only a download that is waiting to be saved (checked, or kept anyway from quarantine).
        // reconcile decides from a list read earlier: a save that failed or finished since then
        // must not run again, which would save a finished file twice or hide a failure.
        var d = store.update(id) {
            if (it.status in awaitingSave) it.copy(status = DownloadStatus.PUBLISHING, error = null, errorDetail = null) else it
        } ?: return false
        if (d.status != DownloadStatus.PUBLISHING) return false
        if (d.kind == DownloadKind.TORRENT) return publishTorrent(d)
        try {
            // The finished name is stored before the rename: if the app stops right after it, the
            // next try finds the file under that name instead of a missing part.
            var published: Published? = null
            var tries = 0
            while (published == null) {
                withContext(Dispatchers.IO) { files.finalLocation(d) }?.let { planned ->
                    if (planned != d.finalPath) d = store.update(id) { it.copy(finalPath = planned) } ?: return false
                }
                published = try {
                    // Interruptible: a folder that can't rename gets a copy, which can take minutes.
                    runInterruptible(Dispatchers.IO) { files.publish(d) }
                } catch (e: NameTakenException) {
                    if (++tries == MAX_NAMES) throw e
                    null
                }
            }
            val subtitles = withContext(Dispatchers.IO) { saveSubtitles(d, published.displayName) }
            store.update(id) {
                it.copy(
                    status = DownloadStatus.COMPLETED,
                    subtitlePath = subtitles ?: it.subtitlePath,
                    completedAt = time.nowMs(),
                    finalPath = published.location,
                    fileName = published.displayName,
                    // The part is the finished file now. Kept, a later download that gets the
                    // same part name (or a folder that keeps the id on rename) would have its
                    // data deleted along with this entry.
                    partLocation = null,
                )
            }
            withContext(Dispatchers.IO) { files.streamDir(id).deleteRecursively() }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Anything the storage APIs throw (I/O, revoked folder access, a name they reject).
            // Left uncaught it would crash the app, and again on every start while "saving".
            val error = if (DiskErrors.isOutOfSpace(e)) DownloadError.STORAGE_FULL else DownloadError.SAVE_FAILED
            // A planned name is this download's only once its part was renamed to it: until then a
            // file under that name is somebody else's, and nothing may delete it with this download.
            val renamed = withContext(Dispatchers.IO) { files.ownsFinal(d) }
            store.update(id) {
                it.copy(status = DownloadStatus.FAILED, error = error, errorDetail = e.message ?: e.toString(), finalPath = it.finalPath.takeIf { renamed })
            }
            return false
        } finally {
            files.releaseName(id)
        }
    }

    /** A finished torrent: its files are listed where they are, or copied into a picked folder. */
    private suspend fun publishTorrent(d: DownloadEntity): Boolean = try {
        val published = withContext(Dispatchers.IO) { files.publishTorrent(d, partsFile(d.id)) }
        // Both or neither: stopped between them, the finished copy would stay noted as an unfinished one.
        withContext(NonCancellable) {
            store.update(d.id) {
                // When it first finished: pausing after sharing doesn't move it to the top of the day.
                it.copy(status = DownloadStatus.COMPLETED, completedAt = it.completedAt ?: time.nowMs(), finalPath = published.location, partLocation = null)
            }
            files.torrentCopyStored(d.id)
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val error = if (DiskErrors.isOutOfSpace(e)) DownloadError.STORAGE_FULL else DownloadError.SAVE_FAILED
        store.update(d.id) { it.copy(status = DownloadStatus.FAILED, error = error, errorDetail = e.message ?: e.toString()) }
        false
    }

    /**
     * A stream's subtitles (fetched into its folder by StreamTask), saved beside the video as
     * `<video>.<language>.vtt`, named after the name the video was saved under, so players pair
     * them. Null when there are none or they can't be written: the video is complete without them.
     */
    private fun saveSubtitles(d: DownloadEntity, videoName: String): String? {
        if (d.subtitlePath != null) return null
        val fetched = File(files.streamDir(d.id), StreamTask.SUBTITLES_FILE).takeIf { it.isFile } ?: return null
        val language = d.subtitleLanguage?.let(Subtitles::safeTag) ?: "subtitles"
        val name = videoName.substringBeforeLast('.', videoName) + ".$language.vtt"
        return runCatching { files.writeCompanion(d, name, "text/vtt", fetched.readBytes()) }.getOrNull()
    }

    suspend fun hashFile(d: DownloadEntity, algorithm: HashAlgorithm): String {
        val (open, size) = source(d) ?: throw java.io.IOException("no file for download ${d.id}")
        return FileHasher.hash(open, size, algorithm) { progress ->
            _hashProgress.update { it + (d.id to progress) }
        }
    }

    /** The finished file when published, otherwise the private part file (incl. quarantine). */
    fun source(d: DownloadEntity): Pair<() -> java.io.InputStream, Long?>? {
        val path = d.finalPath
        if (d.status == DownloadStatus.COMPLETED && path != null) return Pair({ files.open(path) }, d.totalBytes)
        val location = d.partLocation ?: return null
        val size = files.partSize(location) ?: return null
        return Pair({ files.open(location) }, size)
    }

    companion object {
        /** Finished names tried when each is taken before the rename. */
        private const val MAX_NAMES = 5

        /** What a computed hash says against the expected one. */
        fun verdict(expected: String?, computed: String?): VerifyState = when {
            computed == null || expected.isNullOrBlank() -> VerifyState.NONE
            HashInput.matches(expected, computed) -> VerifyState.VERIFIED
            else -> VerifyState.MISMATCH
        }

        /** The states a download is saved from: see [publish]. */
        private val awaitingSave = setOf(DownloadStatus.VERIFYING, DownloadStatus.PUBLISHING, DownloadStatus.QUARANTINED)
    }
}
