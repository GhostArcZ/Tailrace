package com.tailrace.app.ui.settings

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import dagger.hilt.android.qualifiers.ApplicationContext
import com.tailrace.app.data.backup.AutoBackup
import com.tailrace.app.data.backup.AutoBackupState
import com.tailrace.app.data.backup.BackupKey
import com.tailrace.app.data.backup.BackupLockedException
import com.tailrace.app.data.backup.BackupManager
import com.tailrace.app.data.backup.WrongPasswordException
import android.net.Uri
import android.provider.DocumentsContract
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tailrace.app.data.settings.LastHours
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.di.ApplicationScope
import com.tailrace.app.domain.model.TimeWindow
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.domain.model.SpeedUnit
import com.tailrace.app.domain.model.ThemeMode
import com.tailrace.app.util.launchAction
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface SettingsUiState {
    data object Loading : SettingsUiState
    data class Ready(
        val settings: AppSettings,
        val vpn: com.tailrace.app.domain.model.VpnState = com.tailrace.app.domain.model.VpnState.None,
        /** What turning on "Only at certain hours" starts from. */
        val lastHours: LastHours = LastHours(),
        val autoBackup: AutoBackupState = AutoBackupState(),
    ) : SettingsUiState
}

/** What an export or import did; the screen puts it into words, in the language it is shown in. */
sealed interface SettingsMessage {
    data object Exported : SettingsMessage
    data object ExportFailed : SettingsMessage
    data class Imported(val downloads: Int, val bookmarks: Int) : SettingsMessage
    data object ImportFailed : SettingsMessage
}

/** A locked backup picked to import, waiting for its password. */
data class LockedImport(val file: Uri, val wrong: Boolean = false, val checking: Boolean = false)

sealed interface SettingsEvent {
    data class DefaultFolder(val folder: String) : SettingsEvent
    data class MaxSimultaneous(val value: Int) : SettingsEvent
    data class DefaultConnections(val value: Int) : SettingsEvent
    data class WifiOnly(val value: Boolean) : SettingsEvent
    data class AutoVerify(val value: Boolean) : SettingsEvent
    data class WallpaperColors(val value: Boolean) : SettingsEvent
    data class Theme(val value: ThemeMode) : SettingsEvent
    data class SpeedLimitOn(val value: Boolean) : SettingsEvent
    data class SpeedLimitValue(val value: Double) : SettingsEvent
    data class SpeedLimitUnit(val value: SpeedUnit) : SettingsEvent
    data class DownloadHours(val value: TimeWindow?) : SettingsEvent
    data class SpeedLimitHours(val value: TimeWindow?) : SettingsEvent
    data class SpeedFormat(val value: com.tailrace.app.domain.model.SpeedFormat) : SettingsEvent
    data class ChargingOnly(val value: Boolean) : SettingsEvent
    data class MinBattery(val percent: Int) : SettingsEvent
    data class OpenWhenDone(val value: Boolean) : SettingsEvent
    data class StartSharedLinks(val value: Boolean) : SettingsEvent
    data class ExtractZips(val value: Boolean) : SettingsEvent
    data class Organize(val value: com.tailrace.app.domain.model.Organize) : SettingsEvent
    data class AdBlock(val value: Boolean) : SettingsEvent
    data class StatsEnabled(val value: Boolean) : SettingsEvent
    data class AdBlockServer(val url: String) : SettingsEvent
    data class VideoQualityChanged(val quality: VideoQuality) : SettingsEvent
    data class SearchEngineChanged(val engine: SearchEngine) : SettingsEvent
    data class TorrentVpnOnly(val value: Boolean) : SettingsEvent
    data class SeedGoal(val value: com.tailrace.app.domain.model.SeedGoal) : SettingsEvent
    data class TorrentUploadLimit(val bytesPerSecond: Long) : SettingsEvent
    data class TorrentEncryption(val value: Boolean) : SettingsEvent
    data class Proxy(val value: com.tailrace.app.domain.model.ProxySettings) : SettingsEvent
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsRepository,
    private val backup: BackupManager,
    private val autoBackup: AutoBackup,
    private val adBlocker: com.tailrace.app.data.adblock.AdBlocker,
    private val proxyTester: com.tailrace.app.data.network.ProxyTester,
    vpnMonitor: com.tailrace.app.engine.VpnMonitor,
    @param:ApplicationContext private val context: Context,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    private val messageChannel = Channel<SettingsMessage>(Channel.BUFFERED)

    /** What an export or import did, for the snackbar. */
    val messages: Flow<SettingsMessage> = messageChannel.receiveAsFlow()

    /** The password for the export whose file is being picked. Never saved: gone with the app. */
    private var exportPassword: String? = null

    fun setExportPassword(password: String?) {
        exportPassword = password
    }

    /** Exports to [uri]; [locked]: a password was chosen for it. */
    fun export(uri: Uri, locked: Boolean) {
        val password = exportPassword
        exportPassword = null
        // Goes on when Settings is left: a half-written file would look like a backup.
        appScope.launch {
            var opened = false
            val message = try {
                // The app was stopped while the file was picked: never a backup without the lock asked for.
                if (locked && password == null) throw IOException("the password is gone")
                withContext(Dispatchers.IO) {
                    val key = password?.takeIf { locked }?.let(BackupKey::of)
                    // Made whole before the file is opened, which empties it: it may be an older backup.
                    val bytes = ByteArrayOutputStream().also { backup.export(it, key) }.toByteArray()
                    val file = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("can't write")
                    opened = true
                    file.use { it.write(bytes) }
                }
                SettingsMessage.Exported
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { removeFailed(uri, opened) }
                SettingsMessage.ExportFailed
            }
            messageChannel.send(message)
        }
    }

    /**
     * The file picked for an export that failed is empty or half a backup: it goes. Not when it was
     * never [opened] and has something in it: that is an older backup, picked to be replaced.
     */
    private fun removeFailed(uri: Uri, opened: Boolean) {
        runCatching {
            val resolver = context.contentResolver
            if (opened || resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } == 0L) DocumentsContract.deleteDocument(resolver, uri)
        }
    }

    private val _lockedImport = MutableStateFlow<LockedImport?>(null)

    /** Set while a backup's password is asked for. */
    val lockedImport: StateFlow<LockedImport?> = _lockedImport.asStateFlow()

    fun import(uri: Uri) = import(uri, password = null)

    /** Imports the locked backup with [password], or asks again. */
    fun unlock(password: String) {
        val waiting = _lockedImport.value?.takeIf { !it.checking } ?: return
        _lockedImport.value = waiting.copy(checking = true)
        import(waiting.file, password)
    }

    /** Not wanted after all, also while its password is being checked: nothing is imported. */
    fun cancelImport() {
        importing?.cancel()
        _lockedImport.value = null
    }

    private var importing: Job? = null

    private fun import(uri: Uri, password: String?) {
        importing?.cancel()
        // Goes on when Settings is left: stopped half way, it would leave the list without the settings.
        importing = appScope.launch {
            val message = try {
                val result = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { backup.import(it, password) } ?: throw IOException("can't read")
                }
                SettingsMessage.Imported(result.downloads, result.bookmarks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupLockedException) {
                _lockedImport.value = LockedImport(uri)
                return@launch
            } catch (e: WrongPasswordException) {
                _lockedImport.value = LockedImport(uri, wrong = true)
                return@launch
            } catch (e: Exception) {
                SettingsMessage.ImportFailed
            }
            _lockedImport.value = null
            messageChannel.send(message)
        }
    }

    // These outlive the screen: a password's key takes a second to make, and a backup being written is
    // waited for. Leaving Settings meanwhile must not lose what was chosen.

    fun backUpTo(folder: String) = appScope.launchAction("Turn on automatic backups") { autoBackup.turnOn(folder) }

    fun stopBackups() = appScope.launchAction("Turn off automatic backups") { autoBackup.turnOff() }

    fun setBackupPassword(password: String?) = appScope.launchAction("Set the backups' password") { autoBackup.setPassword(password) }

    val state: StateFlow<SettingsUiState> = combine(repository.settings, vpnMonitor.state, repository.lastHours, autoBackup.state) { s, vpn, hours, backups ->
        SettingsUiState.Ready(s, vpn, hours, backups) as SettingsUiState
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SettingsUiState.Loading)

    fun onEvent(event: SettingsEvent) {
        viewModelScope.launchAction("Change ${event.javaClass.simpleName}") {
            when (event) {
                is SettingsEvent.DefaultFolder -> repository.setDefaultFolder(event.folder)
                is SettingsEvent.MaxSimultaneous -> repository.setMaxSimultaneous(event.value)
                is SettingsEvent.DefaultConnections -> repository.setDefaultConnections(event.value)
                is SettingsEvent.WifiOnly -> repository.setWifiOnlyByDefault(event.value)
                is SettingsEvent.AutoVerify -> repository.setAutoVerifyByDefault(event.value)
                is SettingsEvent.WallpaperColors -> repository.setUseWallpaperColors(event.value)
                is SettingsEvent.Theme -> repository.setThemeMode(event.value)
                is SettingsEvent.SpeedLimitOn -> repository.setSpeedLimitOn(event.value)
                is SettingsEvent.SpeedLimitValue -> repository.setSpeedLimitValue(event.value)
                is SettingsEvent.SpeedLimitUnit -> repository.setSpeedLimitUnit(event.value)
                is SettingsEvent.DownloadHours -> repository.setDownloadHours(event.value)
                is SettingsEvent.SpeedLimitHours -> repository.setSpeedLimitHours(event.value)
                is SettingsEvent.SpeedFormat -> repository.setSpeedFormat(event.value)
                is SettingsEvent.ChargingOnly -> repository.setChargingOnly(event.value)
                is SettingsEvent.MinBattery -> repository.setMinBatteryPercent(event.percent)
                is SettingsEvent.OpenWhenDone -> repository.setOpenWhenDone(event.value)
                is SettingsEvent.StartSharedLinks -> repository.setStartSharedLinks(event.value)
                is SettingsEvent.ExtractZips -> repository.setExtractZips(event.value)
                is SettingsEvent.Organize -> repository.setOrganize(event.value)
                is SettingsEvent.AdBlock -> repository.setAdBlock(event.value)
                is SettingsEvent.StatsEnabled -> repository.setStatsEnabled(event.value)
                is SettingsEvent.AdBlockServer -> repository.setAdBlockServer(event.url)
                is SettingsEvent.VideoQualityChanged -> repository.setVideoQuality(event.quality)
                is SettingsEvent.SearchEngineChanged -> repository.setSearchEngine(event.engine)
                is SettingsEvent.TorrentVpnOnly -> repository.setTorrentVpnOnly(event.value)
                is SettingsEvent.SeedGoal -> repository.setSeedGoal(event.value)
                is SettingsEvent.TorrentUploadLimit -> repository.setTorrentUploadLimit(event.bytesPerSecond)
                is SettingsEvent.TorrentEncryption -> repository.setTorrentRequireEncryption(event.value)
                is SettingsEvent.Proxy -> repository.setProxy(event.value)
            }
        }
    }

    /** Tries the proxy as typed in the sheet. */
    suspend fun checkProxy(settings: com.tailrace.app.domain.model.ProxySettings): com.tailrace.app.domain.model.ProxyCheck = proxyTester.check(settings)

    /** Whether [url] answers as a DNS-over-HTTPS server (before a typed one is saved). */
    suspend fun serverWorks(url: String): Boolean = adBlocker.works(url)

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
