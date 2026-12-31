package com.tailrace.app.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.tailrace.app.domain.model.AdBlockServers
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.domain.model.SpeedUnit
import com.tailrace.app.domain.model.ThemeMode
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.SortOrder
import com.tailrace.app.domain.model.Organize
import com.tailrace.app.domain.model.TimeWindow
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.tailrace.app.di.ProxyDataStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** How the Downloads list was left (see [SettingsRepository.downloadsList]); [filter] null: never chosen. */
data class DownloadsListPrefs(val sort: SortOrder = SortOrder.NEWEST, val filter: String? = null)

/** The hours last chosen (see [SettingsRepository.lastHours]). */
data class LastHours(val downloads: TimeWindow = TimeWindow.Night, val speedLimit: TimeWindow = TimeWindow.Day)

@Singleton
class SettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    @param:ProxyDataStore private val proxyStore: DataStore<Preferences>,
) {
    /** Convenience constructor for tests sharing a single Preferences DataStore. */
    constructor(dataStore: DataStore<Preferences>) : this(dataStore, dataStore)

    /**
     * A settings file that can't be read gives the defaults rather than stopping the app. Not so the
     * proxy's: its default is none, and everything would connect directly for someone who set one.
     * Until it can be read (it is tried again) nothing connects: see [ProxySettings.Unreadable].
     */
    val settings: Flow<AppSettings> = combine(
        dataStore.data.catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e },
        proxyStore.data.retryWhen { e, attempt ->
            if (e !is IOException) return@retryWhen false
            emit(unreadableProxy())
            delay((PROXY_RETRY_MS shl attempt.coerceAtMost(PROXY_RETRY_DOUBLINGS).toInt()))
            true
        },
    ) { main, proxy ->
        main.toSettings(proxy)
    }.distinctUntilChanged() // The file also keeps what is no setting (how the Downloads list was left).
        .onEach { lastRead = it }

    /**
     * The settings as they were last read, for a first look only (the theme of a screen made again):
     * [settings] itself isn't kept this way, or what was changed a moment ago might be read as before.
     */
    @Volatile
    var lastRead: AppSettings? = null
        private set

    suspend fun setDefaultFolder(value: String) = edit {
        it[Keys.defaultFolder] = value
        it.remove(Keys.defaultFolderLost)
    }

    /** The default folder [lost] can't be written to any more: Download again, and Settings says so until one is chosen. */
    suspend fun defaultFolderLost(lost: String) = edit {
        if (it[Keys.defaultFolder] != lost) return@edit
        it.remove(Keys.defaultFolder)
        it[Keys.defaultFolderLost] = true
    }

    /** Reads the saved default folder directly, returning null on I/O error rather than falling back to defaults. */
    suspend fun readDefaultFolderOrNull(): String? = try {
        val prefs = dataStore.data.first()
        prefs[Keys.defaultFolder] ?: AppSettings.DEFAULT_FOLDER
    } catch (e: IOException) {
        null
    }
    suspend fun setMaxSimultaneous(value: Int) = edit { it[Keys.maxSimultaneous] = value }
    suspend fun setDefaultConnections(value: Int) = edit { it[Keys.defaultConnections] = value }
    suspend fun setWifiOnlyByDefault(value: Boolean) = edit { it[Keys.wifiOnly] = value }
    suspend fun setAutoVerifyByDefault(value: Boolean) = edit { it[Keys.autoVerify] = value }
    suspend fun setUseWallpaperColors(value: Boolean) = edit { it[Keys.wallpaperColors] = value }
    suspend fun setThemeMode(value: ThemeMode) = edit { it[Keys.themeMode] = value.name }
    suspend fun setSpeedLimitOn(value: Boolean) = edit { it[Keys.speedLimitOn] = value }
    suspend fun setSpeedLimitValue(value: Double) = edit { it[Keys.speedLimitValue] = value.coerceIn(0.0, SpeedUnit.MAX_VALUE) }
    suspend fun setSpeedLimitUnit(value: SpeedUnit) = edit { it[Keys.speedLimitUnit] = value.name }

    /** Changes how speeds are written, and the limit's number and unit with it, so the limit stays the same speed. */
    suspend fun setSpeedFormat(value: SpeedFormat) = edit {
        val (number, unit) = it.toSettings().let { now -> limitIn(value, now.speedLimitValue, now.speedLimitUnit) }
        it[Keys.speedFormat] = value.name
        it[Keys.speedLimitValue] = number
        it[Keys.speedLimitUnit] = unit.name
    }
    suspend fun setChargingOnly(value: Boolean) = edit { it[Keys.chargingOnly] = value }
    suspend fun setMinBatteryPercent(value: Int) = edit { it[Keys.minBattery] = value.coerceIn(0, 100) }

    /** The hours downloads may run in, or none (null); the last ones are kept for when they are wanted again. */
    suspend fun setDownloadHours(value: TimeWindow?) = edit { it.setHours(value, Keys.downloadHoursOn, Keys.downloadHoursStart, Keys.downloadHoursEnd) }

    /** The hours the speed limit is for, or all day (null); the last ones are kept too. */
    suspend fun setSpeedLimitHours(value: TimeWindow?) = edit { it.setHours(value, Keys.limitHoursOn, Keys.limitHoursStart, Keys.limitHoursEnd) }

    /** The hours last chosen for each, on or not: what turning one on starts from. */
    val lastHours: Flow<LastHours> = dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            LastHours(
                downloads = TimeWindow.of(p[Keys.downloadHoursStart], p[Keys.downloadHoursEnd], TimeWindow.Night),
                speedLimit = TimeWindow.of(p[Keys.limitHoursStart], p[Keys.limitHoursEnd], TimeWindow.Day),
            )
        }
        .distinctUntilChanged()

    private fun androidx.datastore.preferences.core.MutablePreferences.setHours(
        value: TimeWindow?,
        on: Preferences.Key<Boolean>,
        start: Preferences.Key<Int>,
        end: Preferences.Key<Int>,
    ) {
        this[on] = value != null
        if (value != null) {
            this[start] = value.start
            this[end] = value.end
        }
    }

    suspend fun setOpenWhenDone(value: Boolean) = edit { it[Keys.openWhenDone] = value }
    suspend fun setStartSharedLinks(value: Boolean) = edit { it[Keys.startSharedLinks] = value }
    suspend fun setExtractZips(value: Boolean) = edit { it[Keys.extractZips] = value }
    suspend fun setOrganize(value: Organize) = edit { it[Keys.organize] = value.name }

    suspend fun setStatsEnabled(value: Boolean) = edit { it[Keys.statsEnabled] = value }

    /** Statistics count from [atMs] on (null: all downloads again, as an undo). */
    suspend fun setStatsSince(atMs: Long?) = edit { if (atMs == null) it.remove(Keys.statsSince) else it[Keys.statsSince] = atMs }
    suspend fun setAdBlock(value: Boolean) = edit { it[Keys.adBlock] = value }
    suspend fun setAdBlockServer(value: String) = edit { it[Keys.adBlockServer] = value.trim() }
    suspend fun setVideoQuality(value: VideoQuality) = edit { it[Keys.videoQuality] = value.name }
    suspend fun setSearchEngine(value: SearchEngine) = edit { it[Keys.searchEngine] = value.name }
    suspend fun addAdsBlocked(delta: Long) {
        if (delta <= 0L) return
        edit { it[Keys.adsBlockedCount] = (it[Keys.adsBlockedCount] ?: 0L) + delta }
    }
    suspend fun setAdsBlockedCount(count: Long) = edit { it[Keys.adsBlockedCount] = count.coerceAtLeast(0L) }
    /** How the Downloads list was left: its order, and the name of its filter. Not a setting, so never in a backup. */
    val downloadsList: Flow<DownloadsListPrefs> = dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { p ->
            DownloadsListPrefs(
                sort = p[Keys.downloadsSort]?.let { name -> SortOrder.entries.firstOrNull { it.name == name } } ?: SortOrder.NEWEST,
                filter = p[Keys.downloadsFilter],
            )
        }
        .distinctUntilChanged()

    suspend fun setDownloadsSort(value: SortOrder) = edit { it[Keys.downloadsSort] = value.name }
    suspend fun setDownloadsFilter(name: String) = edit { it[Keys.downloadsFilter] = name }

    /** Every setting at once, from a backup. */
    suspend fun restore(s: AppSettings) = edit {
        it[Keys.defaultFolder] = s.defaultFolder
        it.remove(Keys.defaultFolderLost)
        it[Keys.maxSimultaneous] = s.maxSimultaneous
        it[Keys.defaultConnections] = s.defaultConnections
        it[Keys.wifiOnly] = s.wifiOnlyByDefault
        it[Keys.autoVerify] = s.autoVerifyByDefault
        it[Keys.wallpaperColors] = s.useWallpaperColors
        it[Keys.themeMode] = s.themeMode.name
        it[Keys.speedLimitOn] = s.speedLimitOn
        it[Keys.speedLimitValue] = s.speedLimitValue
        it[Keys.speedLimitUnit] = s.speedLimitUnit.name
        it[Keys.speedFormat] = s.speedFormat.name
        it[Keys.chargingOnly] = s.chargingOnly
        it[Keys.minBattery] = s.minBatteryPercent
        it.setHours(s.downloadHours, Keys.downloadHoursOn, Keys.downloadHoursStart, Keys.downloadHoursEnd)
        it.setHours(s.speedLimitHours, Keys.limitHoursOn, Keys.limitHoursStart, Keys.limitHoursEnd)
        it[Keys.openWhenDone] = s.openWhenDone
        it[Keys.startSharedLinks] = s.startSharedLinks
        it[Keys.extractZips] = s.extractZips
        it[Keys.organize] = s.organize.name
        it[Keys.statsEnabled] = s.statsEnabled
        if (s.statsSince == null) it.remove(Keys.statsSince) else it[Keys.statsSince] = s.statsSince
        it[Keys.adBlock] = s.adBlock
        it[Keys.adBlockServer] = s.adBlockServer
        it[Keys.searchEngine] = s.searchEngine.name
        it[Keys.videoQuality] = s.videoQuality.name
        it[Keys.torrentVpnOnly] = s.torrentVpnOnly
        it[Keys.seedGoal] = s.seedGoal.name
        it[Keys.torrentUploadLimit] = s.torrentUploadLimit
        it[Keys.torrentEncryption] = s.torrentRequireEncryption
    }
    suspend fun setNotificationPromptShown() = edit { it[Keys.notificationPrompt] = true }

    suspend fun setTorrentVpnOnly(value: Boolean) = edit { it[Keys.torrentVpnOnly] = value }
    suspend fun setSeedGoal(value: SeedGoal) = edit { it[Keys.seedGoal] = value.name }
    suspend fun setTorrentUploadLimit(value: Long) = edit { it[Keys.torrentUploadLimit] = value.coerceAtLeast(0) }
    suspend fun setTorrentRequireEncryption(value: Boolean) = edit { it[Keys.torrentEncryption] = value }

    /** The whole proxy at once: the sheet saves it in one go, so a half-typed server is never used. */
    suspend fun setProxy(value: ProxySettings) {
        proxyStore.edit {
            it[Keys.proxyType] = value.type.name
            it[Keys.proxyHost] = value.host.trim()
            it[Keys.proxyPort] = value.port
            it[Keys.proxyAuth] = value.auth
            it[Keys.proxyUser] = value.username
            it[Keys.proxyPassword] = value.password
            it[Keys.proxyDownloads] = value.forDownloads
            it[Keys.proxyBrowser] = value.forBrowser
            it[Keys.proxyTorrents] = value.forTorrents
            it[Keys.proxyTorrentPeers] = value.forTorrentPeers
        }
        if (proxyStore !== dataStore) clearLegacyProxyKeys()
    }

    /**
     * Moves any proxy keys stored by older versions in `settings.preferences_pb` into the
     * backup-excluded `proxy.preferences_pb` file and deletes them from `settings.preferences_pb`.
     * Throws [IOException] when either file can't be read or written now: nothing was lost, and it is
     * done the next time.
     */
    suspend fun migrateProxySettings() {
        if (proxyStore === dataStore) return
        val main = dataStore.data.first()
        if (!hasLegacyProxyKeys(main)) return
        proxyStore.edit { dst ->
            // A setting made since stays. One that only says the file was damaged is none.
            val damaged = unreadableProxy().asMap().all { (key, value) -> dst.asMap()[key] == value }
            if (dst[Keys.proxyType] == null || damaged) {
                main[Keys.proxyType]?.let { dst[Keys.proxyType] = it }
                main[Keys.proxyHost]?.let { dst[Keys.proxyHost] = it }
                main[Keys.proxyPort]?.let { dst[Keys.proxyPort] = it }
                main[Keys.proxyAuth]?.let { dst[Keys.proxyAuth] = it }
                main[Keys.proxyUser]?.let { dst[Keys.proxyUser] = it }
                main[Keys.proxyPassword]?.let { dst[Keys.proxyPassword] = it }
                main[Keys.proxyDownloads]?.let { dst[Keys.proxyDownloads] = it }
                main[Keys.proxyBrowser]?.let { dst[Keys.proxyBrowser] = it }
                main[Keys.proxyTorrents]?.let { dst[Keys.proxyTorrents] = it }
                main[Keys.proxyTorrentPeers]?.let { dst[Keys.proxyTorrentPeers] = it }
            }
        }
        // Only once they are where they belong.
        clearLegacyProxyKeys()
    }

    private fun hasLegacyProxyKeys(prefs: Preferences): Boolean =
        Keys.proxyKeys.any { it in prefs }

    private suspend fun clearLegacyProxyKeys() {
        edit { prefs -> Keys.proxyKeys.forEach { prefs.remove(it) } }
    }

    companion object {
        private const val PROXY_RETRY_MS = 1_000L
        private const val PROXY_RETRY_DOUBLINGS = 6L

        /** What a proxy file that is damaged or can't be read stands for. */
        fun unreadableProxy(): Preferences = with(ProxySettings.Unreadable) {
            preferencesOf(Keys.proxyType to type.name, Keys.proxyHost to host, Keys.proxyPort to port)
        }
    }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        dataStore.edit { block(it) }
    }

    private fun Preferences.toSettings(proxyPrefs: Preferences = this): AppSettings {
        val p = if (proxyPrefs[Keys.proxyType] != null || proxyPrefs === this) proxyPrefs else this
        val defaults = AppSettings()
        // The first version of the limit stored bytes per second and nothing else: carry it over as it is.
        val format = this[Keys.speedFormat]?.let { name -> SpeedFormat.entries.firstOrNull { it.name == name } } ?: defaults.speedFormat
        val legacyBytes = if (this[Keys.speedLimitOn] == null) this[Keys.legacySpeedLimit]?.takeIf { it > 0 } else null
        val legacy = legacyBytes?.let { SpeedUnit.best(it.toDouble(), format) }
        // A limit saved in the other format's unit (an older version, or a format changed behind it) is the same speed in this one.
        val (limitValue, limitUnit) = limitIn(
            format,
            this[Keys.speedLimitValue] ?: legacy?.first ?: defaults.speedLimitValue,
            SpeedUnit.fromName(this[Keys.speedLimitUnit]) ?: legacy?.second ?: SpeedUnit.best(0.0, format).second,
        )
        return AppSettings(
            defaultFolder = this[Keys.defaultFolder] ?: defaults.defaultFolder,
            defaultFolderLost = this[Keys.defaultFolderLost] ?: false,
            maxSimultaneous = this[Keys.maxSimultaneous] ?: defaults.maxSimultaneous,
            defaultConnections = this[Keys.defaultConnections] ?: defaults.defaultConnections,
            wifiOnlyByDefault = this[Keys.wifiOnly] ?: defaults.wifiOnlyByDefault,
            autoVerifyByDefault = this[Keys.autoVerify] ?: defaults.autoVerifyByDefault,
            useWallpaperColors = this[Keys.wallpaperColors] ?: defaults.useWallpaperColors,
            themeMode = this[Keys.themeMode]?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }
                ?: defaults.themeMode,
            notificationPromptShown = this[Keys.notificationPrompt] ?: defaults.notificationPromptShown,
            speedLimitOn = this[Keys.speedLimitOn] ?: (legacy != null),
            speedLimitValue = limitValue,
            speedLimitUnit = limitUnit,
            speedFormat = format,
            chargingOnly = this[Keys.chargingOnly] ?: defaults.chargingOnly,
            minBatteryPercent = this[Keys.minBattery] ?: defaults.minBatteryPercent,
            downloadHours = if (this[Keys.downloadHoursOn] == true) {
                TimeWindow.of(this[Keys.downloadHoursStart], this[Keys.downloadHoursEnd], TimeWindow.Night)
            } else {
                null
            },
            speedLimitHours = if (this[Keys.limitHoursOn] == true) {
                TimeWindow.of(this[Keys.limitHoursStart], this[Keys.limitHoursEnd], TimeWindow.Day)
            } else {
                null
            },
            openWhenDone = this[Keys.openWhenDone] ?: defaults.openWhenDone,
            startSharedLinks = this[Keys.startSharedLinks] ?: defaults.startSharedLinks,
            extractZips = this[Keys.extractZips] ?: defaults.extractZips,
            organize = this[Keys.organize]?.let { name -> Organize.entries.firstOrNull { it.name == name } } ?: defaults.organize,
            statsEnabled = this[Keys.statsEnabled] ?: defaults.statsEnabled,
            statsSince = this[Keys.statsSince],
            adBlock = this[Keys.adBlock] ?: defaults.adBlock,
            adBlockServer = this[Keys.adBlockServer]?.takeIf(AdBlockServers::isValid) ?: defaults.adBlockServer,
            adsBlockedCount = (this[Keys.adsBlockedCount] ?: 0L).coerceAtLeast(0L),
            searchEngine = this[Keys.searchEngine]?.let { name -> SearchEngine.entries.firstOrNull { it.name == name } }
                ?: defaults.searchEngine,
            videoQuality = this[Keys.videoQuality]?.let { name -> VideoQuality.entries.firstOrNull { it.name == name } } ?: defaults.videoQuality,
            torrentVpnOnly = this[Keys.torrentVpnOnly] ?: defaults.torrentVpnOnly,
            seedGoal = this[Keys.seedGoal]?.let { name -> SeedGoal.entries.firstOrNull { it.name == name } } ?: defaults.seedGoal,
            torrentUploadLimit = this[Keys.torrentUploadLimit] ?: defaults.torrentUploadLimit,
            torrentRequireEncryption = this[Keys.torrentEncryption] ?: defaults.torrentRequireEncryption,
            proxy = ProxySettings(
                type = p[Keys.proxyType]?.let { name -> ProxyType.entries.firstOrNull { it.name == name } } ?: ProxyType.OFF,
                host = p[Keys.proxyHost].orEmpty(),
                port = p[Keys.proxyPort] ?: 0,
                auth = p[Keys.proxyAuth] ?: false,
                username = p[Keys.proxyUser].orEmpty(),
                password = p[Keys.proxyPassword].orEmpty(),
                forDownloads = p[Keys.proxyDownloads] ?: true,
                forBrowser = p[Keys.proxyBrowser] ?: true,
                forTorrents = p[Keys.proxyTorrents] ?: true,
                forTorrentPeers = p[Keys.proxyTorrentPeers] ?: true,
            ),
        )
    }

    /** A limit as [value] of [unit], written in [format]'s units: unchanged when it already is. */
    private fun limitIn(format: SpeedFormat, value: Double, unit: SpeedUnit): Pair<Double, SpeedUnit> =
        if (unit.format == format) value to unit else SpeedUnit.best(unit.toBytesPerSecond(value), format)

    private object Keys {
        val downloadsSort = stringPreferencesKey("downloads_sort")
        val downloadsFilter = stringPreferencesKey("downloads_filter")
        val speedFormat = stringPreferencesKey("speed_format")
        val defaultFolder = stringPreferencesKey("default_folder")
        val defaultFolderLost = booleanPreferencesKey("default_folder_lost")
        val maxSimultaneous = intPreferencesKey("max_simultaneous")
        val defaultConnections = intPreferencesKey("default_connections")
        val wifiOnly = booleanPreferencesKey("wifi_only_default")
        val autoVerify = booleanPreferencesKey("auto_verify_default")
        val wallpaperColors = booleanPreferencesKey("use_wallpaper_colors")
        val themeMode = stringPreferencesKey("theme_mode")
        val legacySpeedLimit = longPreferencesKey("speed_limit")
        val speedLimitOn = booleanPreferencesKey("speed_limit_on")
        val speedLimitValue = doublePreferencesKey("speed_limit_value")
        val speedLimitUnit = stringPreferencesKey("speed_limit_unit")
        val notificationPrompt = booleanPreferencesKey("notification_prompt_shown")
        val chargingOnly = booleanPreferencesKey("charging_only")
        val minBattery = intPreferencesKey("min_battery_percent")
        val downloadHoursOn = booleanPreferencesKey("download_hours_on")
        val downloadHoursStart = intPreferencesKey("download_hours_start")
        val downloadHoursEnd = intPreferencesKey("download_hours_end")
        val limitHoursOn = booleanPreferencesKey("speed_limit_hours_on")
        val limitHoursStart = intPreferencesKey("speed_limit_hours_start")
        val limitHoursEnd = intPreferencesKey("speed_limit_hours_end")
        val openWhenDone = booleanPreferencesKey("open_when_done")
        val startSharedLinks = booleanPreferencesKey("start_shared_links")
        val extractZips = booleanPreferencesKey("extract_zips")
        val organize = stringPreferencesKey("organize")
        val statsEnabled = booleanPreferencesKey("stats_enabled")
        val statsSince = longPreferencesKey("stats_since")
        val adBlock = booleanPreferencesKey("ad_block")
        val adBlockServer = stringPreferencesKey("ad_block_server")
        val adsBlockedCount = longPreferencesKey("ads_blocked_count")
        val searchEngine = stringPreferencesKey("search_engine")
        val videoQuality = stringPreferencesKey("video_quality")
        val torrentVpnOnly = booleanPreferencesKey("torrent_vpn_only")
        val seedGoal = stringPreferencesKey("torrent_seed_goal")
        val torrentUploadLimit = longPreferencesKey("torrent_upload_limit")
        val torrentEncryption = booleanPreferencesKey("torrent_require_encryption")
        val proxyType = stringPreferencesKey("proxy_type")
        val proxyHost = stringPreferencesKey("proxy_host")
        val proxyPort = intPreferencesKey("proxy_port")
        val proxyAuth = booleanPreferencesKey("proxy_auth")
        val proxyUser = stringPreferencesKey("proxy_user")
        val proxyPassword = stringPreferencesKey("proxy_password")
        val proxyDownloads = booleanPreferencesKey("proxy_downloads")
        val proxyBrowser = booleanPreferencesKey("proxy_browser")
        val proxyTorrents = booleanPreferencesKey("proxy_torrents")
        val proxyTorrentPeers = booleanPreferencesKey("proxy_torrent_peers")
        val proxyKeys = listOf(proxyType, proxyHost, proxyPort, proxyAuth, proxyUser, proxyPassword, proxyDownloads, proxyBrowser, proxyTorrents, proxyTorrentPeers)
    }
}
