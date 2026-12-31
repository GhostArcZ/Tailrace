package com.tailrace.app.data.backup

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.tailrace.app.di.AutoBackupDataStore
import com.tailrace.app.engine.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** Automatic backups as Settings shows them; off while there is no [folder]. */
data class AutoBackupState(
    /** The picked folder, as a tree URI. */
    val folder: String? = null,
    /** They are locked with a password. */
    val locked: Boolean = false,
    val lastSaved: Instant? = null,
    /** The last try didn't work: the folder is gone, full, or no longer allowed. */
    val failing: Boolean = false,
) {
    val on: Boolean get() = folder != null
}

/** Writes the backup itself: [BackupManager]. */
fun interface BackupSource {
    /** Writes everything to [out], locked with [key] if there is one. */
    suspend fun export(out: OutputStream, key: BackupKey?)
}

/** The files in the folder the user picked. */
interface BackupFolder {
    /** A new, empty file [name] in [folder]: its URI. */
    fun create(folder: String, name: String): String

    fun open(file: String): OutputStream

    /** False when the file is still there. */
    fun delete(file: String): Boolean
}

/** Runs [AutoBackup.run] every week. */
interface AutoBackupSchedule {
    /** From now on: the first one at once. */
    fun start()

    /** Goes on as it was, if the phone has forgotten about it. */
    fun keep()

    fun stop()
}

/**
 * A backup in a folder the user picked, every week, keeping the last few. Which files are its own
 * is written down as they are made, and only those are ever deleted: whatever else is in the
 * folder, another phone's backups too, is left alone. Its settings stay on this phone: they are in
 * no backup, since the folder's permission and the password's key belong to this install.
 */
@Singleton
class AutoBackup @Inject constructor(
    private val source: BackupSource,
    private val files: BackupFolder,
    private val schedule: AutoBackupSchedule,
    @param:AutoBackupDataStore private val store: DataStore<Preferences>,
    private val time: TimeSource,
) {
    /** One at a time: a backup, or a change to how they are made. */
    private val mutex = Mutex()

    /** Counts the calls of [setPassword]. */
    private val passwords = AtomicLong()

    val state: Flow<AutoBackupState> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            AutoBackupState(
                folder = p[Keys.folder],
                locked = p[Keys.key] != null,
                lastSaved = p[Keys.lastSaved]?.let(Instant::ofEpochMilli),
                failing = p[Keys.failing] ?: false,
            )
        }

    /** The picked folder, or null when it is off. Throws [IOException] when that can't be read. */
    suspend fun folder(): String? = store.data.first()[Keys.folder]

    /** Backs up to [folder] from now on. */
    suspend fun turnOn(folder: String) = mutex.withLock {
        store.edit { p ->
            // The ones in the folder used before stay there: they can't be deleted without its permission.
            if (p[Keys.madeIn] != folder) p.remove(Keys.made)
            p[Keys.madeIn] = folder
            p[Keys.folder] = folder
            p[Keys.failing] = false
        }
        schedule.start()
    }

    /** No more backups; those made stay where they are, and so does the password's key. */
    suspend fun turnOff() = mutex.withLock {
        store.edit { p ->
            p.remove(Keys.folder)
            p.remove(Keys.failing)
        }
        schedule.stop()
    }

    /** Locks the backups from the next one on, which is made at once; null: no longer locked. */
    suspend fun setPassword(password: String?) {
        val mine = passwords.incrementAndGet()
        val key = password?.let { withContext(Dispatchers.Default) { BackupKey.of(it) } }
        mutex.withLock {
            // Another one was set, or this one taken away, while its key was being made: the last word counts.
            if (mine != passwords.get()) return
            val on = store.edit { p -> if (key == null) p.remove(Keys.key) else p[Keys.key] = key.encoded() }[Keys.folder] != null
            if (on) schedule.start()
        }
    }

    /** At each start of the app. */
    suspend fun resume() {
        if (state.first().on) schedule.keep()
    }

    /** Makes one backup and deletes the oldest beyond [KEEP]; false when it couldn't be saved. */
    suspend fun run(): Boolean = mutex.withLock {
        val p = try {
            store.data.first()
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't read how the automatic backups are set up", e)
            return false
        }
        val folder = p[Keys.folder] ?: return true
        // The app was stopped in the middle of the last one: half a backup is none.
        p[Keys.unfinished]?.let(::discard)
        var file: String? = null
        try {
            // A key that can't be read must not turn into a backup without a lock.
            val key = p[Keys.key]?.let { BackupKey.decode(it) ?: throw IOException("The password's key is damaged") }
            val made = files.create(folder, name())
            file = made
            store.edit { it[Keys.unfinished] = made }
            files.open(made).use { source.export(it, key) }
            val all = p[Keys.made].orEmpty().lines().filter { it.isNotEmpty() } + made
            store.edit {
                it[Keys.made] = all.joinToString("\n")
                it[Keys.lastSaved] = time.nowMs()
                it[Keys.failing] = false
                it.remove(Keys.unfinished)
            }
            // Only once the new one is safe, and written down.
            deleteOld(all)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save the automatic backup", e)
            file?.let(::discard)
            // The phone's own storage may be what is full: that it failed is still said.
            keepTrack {
                it.remove(Keys.unfinished)
                it[Keys.failing] = true
            }
            return false
        }
        true
    }

    /** Deletes the oldest of [made] beyond [KEEP]. One that can't be deleted now is tried again next time. */
    private suspend fun deleteOld(made: List<String>) {
        val old = made.dropLast(KEEP)
        val left = old.takeLast(KEEP).filterNot(::discard)
        if (old.isNotEmpty()) keepTrack { it[Keys.made] = (left + made.takeLast(KEEP)).joinToString("\n") }
    }

    private suspend fun keepTrack(change: (MutablePreferences) -> Unit) {
        try {
            store.edit { change(it) }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't write down the state of the automatic backups", e)
        }
    }

    private fun discard(file: String): Boolean = try {
        files.delete(file)
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't delete an old backup", e)
        false
    }

    /** To the minute: two on one day don't clash, and it never is the name "Export" suggests. */
    private fun name(): String =
        "tailrace-auto-backup-${nameFormat.format(Instant.ofEpochMilli(time.nowMs()).atZone(ZoneId.systemDefault()))}.json"

    private object Keys {
        val folder = stringPreferencesKey("folder")
        val key = stringPreferencesKey("key")
        val lastSaved = longPreferencesKey("last_saved")
        val failing = booleanPreferencesKey("failing")

        /** The backups made and kept, oldest first, one URI a line, and the folder they are in. */
        val made = stringPreferencesKey("made")
        val madeIn = stringPreferencesKey("made_in")

        /** The one being written. */
        val unfinished = stringPreferencesKey("unfinished")
    }

    companion object {
        /** How many are kept. */
        const val KEEP = 5
        private const val TAG = "Tailrace"
        private val nameFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.ROOT)
    }
}
