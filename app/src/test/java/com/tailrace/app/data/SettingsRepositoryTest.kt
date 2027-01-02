package com.tailrace.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import com.tailrace.app.data.settings.DownloadsListPrefs
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.SortOrder
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.domain.model.SpeedUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsRepositoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store by lazy { PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "settings.preferences_pb") } }
    private val repository by lazy { SettingsRepository(store) }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun filesGoToTheDownloadFolderItselfByDefault() = runBlocking {
        assertEquals("Download", repository.settings.first().defaultFolder)
    }

    @Test
    fun whatIsNoSettingChangesNoSetting() = runBlocking {
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        val following = scope.launch { repository.settings.collect { seen += it.defaultFolder } }
        withTimeout(5_000) { while (seen.isEmpty()) delay(5) }
        repeat(3) { repository.setDownloadsFilter("filter $it") }
        repository.setDefaultFolder("Download/ISOs")
        withTimeout(5_000) { while (seen.last() != "Download/ISOs") delay(5) }
        following.cancel()
        assertEquals(listOf("Download", "Download/ISOs"), seen)
    }

    @Test
    fun aFolderTheUserChoseIsKept() = runBlocking {
        repository.setDefaultFolder("Download/ISOs")
        assertEquals("Download/ISOs", repository.settings.first().defaultFolder)
    }

    @Test
    fun statisticsAreOffUntilTurnedOn() = runBlocking {
        assertFalse(repository.settings.first().statsEnabled)
        repository.setStatsEnabled(true)
        assertTrue(repository.settings.first().statsEnabled)
    }

    @Test
    fun theLimitStartsOffAtZero() = runBlocking {
        val s = repository.settings.first()
        assertFalse(s.speedLimitOn)
        assertEquals(0.0, s.speedLimitValue, 0.0)
        assertEquals(0L, s.speedLimit)
    }

    @Test
    fun theNumberIsKeptWhileTheSwitchIsOff() = runBlocking {
        repository.setSpeedFormat(SpeedFormat.BITS)
        repository.setSpeedLimitUnit(SpeedUnit.KBPS)
        repository.setSpeedLimitValue(800.0)
        repository.setSpeedLimitOn(true)
        assertEquals(100_000L, repository.settings.first().speedLimit)

        repository.setSpeedLimitOn(false)
        val off = repository.settings.first()
        assertEquals(0L, off.speedLimit)
        assertEquals(800.0, off.speedLimitValue, 0.0)
        assertEquals(SpeedUnit.KBPS, off.speedLimitUnit)
    }

    @Test
    fun aNumberBeyondTheLargestIsHeldAtTheLargest() = runBlocking {
        repository.setSpeedLimitValue(5_000_000.0)
        assertEquals(SpeedUnit.MAX_VALUE, repository.settings.first().speedLimitValue, 0.0)
        repository.setSpeedLimitValue(-3.0)
        assertEquals(0.0, repository.settings.first().speedLimitValue, 0.0)
    }

    @Test
    fun aLimitSavedByTheOldestVersionStaysInForce() = runBlocking {
        store.edit { it[longPreferencesKey("speed_limit")] = 2_000_000L }

        val s = repository.settings.first()

        assertTrue(s.speedLimitOn)
        assertEquals(2.0, s.speedLimitValue, 0.0)
        assertEquals(SpeedUnit.MBYTES, s.speedLimitUnit)
        assertEquals(2_000_000L, s.speedLimit)
    }

    @Test
    fun anOlderLimitDoesNotComeBackAfterTheSwitchIsTurnedOff() = runBlocking {
        store.edit { it[longPreferencesKey("speed_limit")] = 2_000_000L }
        repository.setSpeedLimitOn(false)

        assertEquals(0L, repository.settings.first().speedLimit)
    }

    @Test
    fun aLimitSavedInBitsByThePreviousVersionKeepsItsSpeed() = runBlocking {
        store.edit {
            it[booleanPreferencesKey("speed_limit_on")] = true
            it[doublePreferencesKey("speed_limit_value")] = 8.0
            it[stringPreferencesKey("speed_limit_unit")] = "MBIT"
        }

        val s = repository.settings.first()

        assertEquals("8 Mbps is 1 MB/s", 1_000_000L, s.speedLimit)
        assertEquals(1.0, s.speedLimitValue, 0.0)
        assertEquals(SpeedUnit.MBYTES, s.speedLimitUnit)
    }

    @Test
    fun speedsAreInBytesUntilTheUserChoosesBits() = runBlocking {
        assertEquals(SpeedFormat.BYTES, repository.settings.first().speedFormat)
        repository.setSpeedFormat(SpeedFormat.BITS)
        assertEquals(SpeedFormat.BITS, repository.settings.first().speedFormat)
    }

    @Test
    fun changingTheFormatMovesTheLimitsNumberAndNotItsSpeed() = runBlocking {
        repository.setSpeedFormat(SpeedFormat.BITS)
        repository.setSpeedLimitUnit(SpeedUnit.MBPS)
        repository.setSpeedLimitValue(2.5)
        repository.setSpeedLimitOn(true)
        assertEquals(312_500L, repository.settings.first().speedLimit)

        repository.setSpeedFormat(SpeedFormat.BYTES)
        val inBytes = repository.settings.first()
        assertEquals(312.5, inBytes.speedLimitValue, 0.0)
        assertEquals(SpeedUnit.KBYTES, inBytes.speedLimitUnit)
        assertEquals(312_500L, inBytes.speedLimit)
        assertTrue(inBytes.speedLimitOn)

        repository.setSpeedFormat(SpeedFormat.BITS)
        val back = repository.settings.first()
        assertEquals(2.5, back.speedLimitValue, 0.0)
        assertEquals(SpeedUnit.MBPS, back.speedLimitUnit)
        assertEquals(312_500L, back.speedLimit)
    }

    @Test
    fun aLimitOfNothingStaysNothingWhenTheFormatChanges() = runBlocking {
        repository.setSpeedFormat(SpeedFormat.BITS)
        repository.setSpeedFormat(SpeedFormat.BYTES)

        val s = repository.settings.first()
        assertEquals(0.0, s.speedLimitValue, 0.0)
        assertEquals(0L, s.speedLimit)
    }

    @Test
    fun peerProxyIsOnUntilTurnedOffAndIsKept() = runBlocking {
        assertTrue(repository.settings.first().proxy.forTorrentPeers)
        val proxy = com.tailrace.app.domain.model.ProxySettings(
            type = com.tailrace.app.domain.model.ProxyType.SOCKS5,
            host = "10.0.0.2",
            port = 1080,
            forTorrentPeers = true,
        )
        repository.setProxy(proxy)
        assertTrue(repository.settings.first().proxy.forTorrentPeers)
        repository.setProxy(proxy.copy(forTorrentPeers = false))
        assertFalse(repository.settings.first().proxy.forTorrentPeers)
    }

    @Test
    fun peerProxyMigratesWithTheRestOfTheProxy() = runBlocking {
        val mainStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "main-peers.preferences_pb") }
        val proxyStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "proxy-peers.preferences_pb") }
        mainStore.edit {
            it[stringPreferencesKey("proxy_type")] = "SOCKS5"
            it[stringPreferencesKey("proxy_host")] = "10.0.0.2"
            it[androidx.datastore.preferences.core.intPreferencesKey("proxy_port")] = 1080
            it[booleanPreferencesKey("proxy_torrent_peers")] = false
        }
        val repo = SettingsRepository(mainStore, proxyStore)
        repo.migrateProxySettings()
        assertFalse(repo.settings.first().proxy.forTorrentPeers)
        assertEquals(null, mainStore.data.first()[booleanPreferencesKey("proxy_torrent_peers")])
        assertEquals(false, proxyStore.data.first()[booleanPreferencesKey("proxy_torrent_peers")])
    }

    @Test
    fun proxySettingsMigrateOutOfMainSettingsDataStore() = runBlocking {
        val mainStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "main-mig.preferences_pb") }
        val proxyStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "proxy-mig.preferences_pb") }
        mainStore.edit {
            it[stringPreferencesKey("proxy_type")] = "SOCKS5"
            it[stringPreferencesKey("proxy_host")] = "10.0.0.2"
            it[androidx.datastore.preferences.core.intPreferencesKey("proxy_port")] = 1080
            it[booleanPreferencesKey("proxy_auth")] = true
            it[stringPreferencesKey("proxy_user")] = "alice"
            it[stringPreferencesKey("proxy_password")] = "secret"
        }
        val repo = SettingsRepository(mainStore, proxyStore)
        // Readable immediately even before migration runs.
        assertEquals("secret", repo.settings.first().proxy.password)
        repo.migrateProxySettings()
        // Moved into proxyStore and purged from mainStore.
        assertEquals("secret", repo.settings.first().proxy.password)
        assertEquals(null, mainStore.data.first()[stringPreferencesKey("proxy_password")])
        assertEquals("secret", proxyStore.data.first()[stringPreferencesKey("proxy_password")])
    }

    @Test
    fun aProxyFileThatWasDamagedDoesNotKeepTheOldSettingFromMoving() = runBlocking {
        val mainStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "main-dmg.preferences_pb") }
        val proxyStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "proxy-dmg.preferences_pb") }
        mainStore.edit {
            it[stringPreferencesKey("proxy_type")] = "SOCKS5"
            it[stringPreferencesKey("proxy_host")] = "10.0.0.2"
        }
        proxyStore.updateData { SettingsRepository.unreadableProxy() }
        val repo = SettingsRepository(mainStore, proxyStore)
        repo.migrateProxySettings()
        assertEquals("10.0.0.2", repo.settings.first().proxy.host)
        assertEquals(null, mainStore.data.first()[stringPreferencesKey("proxy_host")])
    }

    @Test
    fun aProxyFileThatCannotBeReadNowKeepsTheOldSettingForNextTime() = runBlocking {
        val mainStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "main-io.preferences_pb") }
        val proxyStore = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = kotlinx.coroutines.flow.flow<androidx.datastore.preferences.core.Preferences> { throw java.io.IOException("busy") }
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) =
                throw java.io.IOException("busy")
        }
        mainStore.edit { it[stringPreferencesKey("proxy_host")] = "10.0.0.2" }
        val failed = runCatching { SettingsRepository(mainStore, proxyStore).migrateProxySettings() }.exceptionOrNull()
        assertTrue(failed is java.io.IOException)
        assertEquals("10.0.0.2", mainStore.data.first()[stringPreferencesKey("proxy_host")])
    }

    @Test
    fun theDownloadsListIsKeptAsItWasLeft() = runBlocking {
        assertEquals(DownloadsListPrefs(SortOrder.NEWEST, null), repository.downloadsList.first())
        repository.setDownloadsSort(SortOrder.SIZE)
        repository.setDownloadsFilter("FAILED")
        assertEquals(DownloadsListPrefs(SortOrder.SIZE, "FAILED"), repository.downloadsList.first())
    }

    @Test
    fun theHoursAreKeptWhileTheyAreOff() = runBlocking {
        val evening = com.tailrace.app.domain.model.TimeWindow(20 * 60, 30)
        assertEquals(null, repository.settings.first().downloadHours)
        repository.setDownloadHours(evening)
        repository.setSpeedLimitHours(com.tailrace.app.domain.model.TimeWindow.Day)
        assertEquals(evening, repository.settings.first().downloadHours)
        repository.setDownloadHours(null)
        assertEquals(null, repository.settings.first().downloadHours)
        assertEquals(evening, repository.lastHours.first().downloads)
        assertEquals(com.tailrace.app.domain.model.TimeWindow.Day, repository.settings.first().speedLimitHours)
    }

    @Test
    fun aFolderThatCanNoLongerBeWrittenToIsReplacedAndSaidSo() = runBlocking {
        repository.setDefaultFolder("content://docs/tree/a")
        // Another one was chosen meanwhile: that one stays.
        repository.defaultFolderLost("content://docs/tree/b")
        assertEquals("content://docs/tree/a", repository.settings.first().defaultFolder)
        repository.defaultFolderLost("content://docs/tree/a")
        assertEquals("Download", repository.settings.first().defaultFolder)
        assertTrue(repository.settings.first().defaultFolderLost)
        repository.setDefaultFolder("Download/ISOs")
        assertFalse(repository.settings.first().defaultFolderLost)
    }

    /** No proxy is the default: taken for a file that can't be read, everything would connect directly. */
    @Test
    fun aProxyThatCannotBeReadIsNotTakenForNone() = runBlocking {
        val file = File(temp.root, "proxy.preferences_pb").apply { mkdir() }
        val proxy = PreferenceDataStoreFactory.create(scope = scope) { file }
        val repository = SettingsRepository(store, proxy)
        val read = repository.settings.first().proxy
        assertTrue(read.unreadable)
        assertTrue(read.appliesToDownloads() && read.appliesToBrowser() && read.appliesToTorrentPeers())
        // Read again after a while, once it can be.
        file.delete()
        repository.setProxy(ProxySettings())
        assertFalse(kotlinx.coroutines.withTimeout(5_000) { repository.settings.first { !it.proxy.unreadable } }.proxy.active)
    }
}
