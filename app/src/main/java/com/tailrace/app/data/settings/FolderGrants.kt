package com.tailrace.app.data.settings

import android.content.Context
import android.content.Intent
import com.tailrace.app.data.backup.AutoBackup
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.Publishing
import com.tailrace.app.util.launchAction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Access to folders picked with the system picker is kept across restarts, and Android lets an
 * app keep only so many. Folders neither the default, automatic backups nor any download uses any more (picked once,
 * then replaced) are let go at each start.
 */
@Singleton
class FolderGrants @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: DownloadStore,
    private val settings: SettingsRepository,
    private val autoBackup: AutoBackup,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    /**
     * A picked default folder comes back with Android's own restore on a new phone, the right to write
     * there doesn't, and every download would fail: Download is the default again.
     */
    fun replaceLostDefault() {
        scope.launchAction("Check the default folder") {
            val folder = settings.readDefaultFolderOrNull()?.takeIf(Publishing::isTreeUri) ?: return@launchAction
            val granted = context.contentResolver.persistedUriPermissions.any { it.uri.toString() == folder && it.isWritePermission }
            if (!granted) settings.defaultFolderLost(folder)
        }
    }

    fun prune() {
        scope.launch {
            // Abort on transient DataStore I/O errors so we never revoke the user's picked default folder grant.
            val defaultFolder = settings.readDefaultFolderOrNull() ?: return@launch
            val backupFolder = try {
                autoBackup.folder()
            } catch (e: IOException) {
                return@launch
            }
            val used = buildSet {
                add(defaultFolder)
                backupFolder?.let(::add)
                store.allFolders().forEach { add(it) }
                store.observeAll().first().forEach { add(it.folder) }
            }
            val resolver = context.contentResolver
            resolver.persistedUriPermissions.filter { it.uri.toString() !in used }.forEach { grant ->
                val flags = (if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                    (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                runCatching { resolver.releasePersistableUriPermission(grant.uri, flags) }
            }
        }
    }
}
