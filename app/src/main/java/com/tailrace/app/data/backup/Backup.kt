package com.tailrace.app.data.backup

import android.content.Context
import android.os.Environment
import androidx.room.withTransaction
import com.tailrace.app.data.db.AppDatabase
import com.tailrace.app.data.db.BookmarkEntity
import com.tailrace.app.data.db.DownloadEntity
import com.tailrace.app.data.db.SiteSettingsEntity
import com.tailrace.app.data.db.WebSeedEntity
import com.tailrace.app.data.repository.folderName
import com.tailrace.app.data.repository.historyKey
import com.tailrace.app.data.repository.pageTitle
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.AdBlockServers
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.MagnetLinks
import com.tailrace.app.domain.model.Organize
import com.tailrace.app.domain.model.PAGE_MADE_LINK
import com.tailrace.app.domain.model.SpeedFormat
import com.tailrace.app.domain.model.SpeedUnit
import com.tailrace.app.domain.model.TimeWindow
import com.tailrace.app.domain.model.ThemeMode
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.domain.model.WebSeed
import com.tailrace.app.engine.DownloadStore
import com.tailrace.app.engine.Publishing
import com.tailrace.app.engine.TimeSource
import com.tailrace.app.engine.http.HttpHeaders
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** The file "Export" writes and "Import" reads. Browsing history is never in it. */
@Serializable
data class BackupFile(
    val app: String = APP,
    val version: Int = VERSION,
    val exportedAt: Long,
    val settings: BackupSettings,
    val downloads: List<BackupDownload>,
    val bookmarks: List<BackupBookmark> = emptyList(),
    val siteSettings: List<BackupSiteSettings> = emptyList(),
) {
    companion object {
        const val APP = "Tailrace"
        const val VERSION = 1
    }
}

@Serializable
data class BackupSettings(
    val defaultFolder: String,
    val maxSimultaneous: Int,
    val defaultConnections: Int,
    val wifiOnlyByDefault: Boolean,
    val autoVerifyByDefault: Boolean,
    val useWallpaperColors: Boolean,
    val themeMode: String,
    val speedLimitOn: Boolean,
    val speedLimitValue: Double,
    val speedLimitUnit: String,
    val speedFormat: String,
    val chargingOnly: Boolean = false,
    val minBatteryPercent: Int = 0,
    val openWhenDone: Boolean = false,
    val extractZips: Boolean = false,
    val organize: String = Organize.OFF.name,
    val statsSince: Long? = null,
    val adBlock: Boolean = false,
    val adBlockServer: String = AdBlockServers.DEFAULT,
    val statsEnabled: Boolean = false,
    // Null in an older backup: the settings this phone has stay as they are. The proxy isn't kept in
    // backups (its password).
    val torrentVpnOnly: Boolean? = null,
    val seedGoal: String? = null,
    val torrentUploadLimit: Long? = null,
    val torrentRequireEncryption: Boolean? = null,
    val searchEngine: String? = null,
    // Minutes after midnight, both or neither. An older backup has neither, and no hours.
    val downloadHoursStart: Int? = null,
    val downloadHoursEnd: Int? = null,
    val speedLimitHoursStart: Int? = null,
    val speedLimitHoursEnd: Int? = null,
    val startSharedLinks: Boolean = false,
    // Null in an older backup: the one this phone has stays.
    val videoQuality: String? = null,
)

@Serializable
data class BackupDownload(
    val url: String,
    val fileName: String,
    val mimeType: String? = null,
    val category: String,
    val totalBytes: Long? = null,
    val status: String,
    val connections: Int,
    val wifiOnly: Boolean = false,
    val createdAt: Long,
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    val folder: String,
    val finalPath: String? = null,
    val hashAlgorithm: String? = null,
    val expectedHash: String? = null,
    val autoVerify: Boolean = true,
    val computedHash: String? = null,
    val verifyState: String = VerifyState.NONE.name,
    val kind: String = DownloadKind.FILE.name,
    val streamVideoUrl: String? = null,
    val streamAudioUrl: String? = null,
    val speedLimit: Long = 0,
    val browserSession: Boolean = false,
    val userAgent: String? = null,
    val referer: String? = null,
    val torrentInfoHash: String? = null,
    val torrentFilePriorities: String? = null,
    val torrentSequential: Boolean = false,
    val torrentFirstLast: Boolean = false,
    val torrentSeedGoal: String? = null,
    val torrentUploadLimit: Long = 0,
    val uploadedBytes: Long = 0,
    val subtitleUrl: String? = null,
    val subtitleLanguage: String? = null,
    val subtitlePath: String? = null,
    val webSeeds: List<BackupWebSeed> = emptyList(),
    val privateSession: String? = null,
    val activeMs: Long? = null,
)

@Serializable
data class BackupWebSeed(val fileIndex: Int, val url: String, val addedAt: Long)

@Serializable
data class BackupSiteSettings(val host: String, val blockPopups: Boolean = false, val allowAds: Boolean = false)

@Serializable
data class BackupBookmark(val url: String, val title: String, val host: String, val addedAt: Long, val folder: String? = null)

/** What an import did. */
data class ImportResult(val downloads: Int, val skipped: Int, val bookmarks: Int)

/**
 * Which of a backup's locations are taken over. The app opens, shares and deletes what is there: a
 * backup someone else wrote could name the app's own files (its database, its settings) instead of
 * a download.
 */
internal object BackupLocations {
    private val sharedStorage = listOf(File("/storage"), File("/sdcard"), File("/mnt/sdcard"))
    private val appsOwn = setOf("data", "obb", "media")

    /** [ownPackage]: the app's; [finished]: where it keeps finished files it couldn't put in shared storage. */
    fun isUsable(location: String, ownPackage: String, finished: File?): Boolean {
        if (location.startsWith("content://")) {
            val authority = location.removePrefix("content://").substringBefore('/').substringAfter('@')
            return !authority.contains(ownPackage, ignoreCase = true) && !authority.contains('%')
        }
        val file = runCatching { File(location).canonicalFile }.getOrNull() ?: return false
        if (!File(location).isAbsolute) return false
        val own = finished?.let { runCatching { it.canonicalFile }.getOrDefault(it) }
        if (own != null && file.startsWith(own) && file != own) return true
        val shared = sharedStorage.any { file.startsWith(it) || file.startsWith(runCatching { it.canonicalFile }.getOrDefault(it)) }
        val parts = file.path.split('/').map { it.lowercase() }
        return shared && parts.zipWithNext().none { (dir, inside) -> dir == "android" && inside in appsOwn }
    }
}

/**
 * Settings → Your data: the settings, the list of downloads and the bookmarks, written to a file
 * the user picks and read back (on this phone after a reset, or on another one). Finished
 * downloads come back pointing at their files; unfinished ones come back paused, to start over.
 */
@Singleton
class BackupManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val store: DownloadStore,
    private val settings: SettingsRepository,
    private val time: TimeSource,
) : BackupSource {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun export(out: OutputStream, key: BackupKey?) {
        val s = settings.settings.first()
        val seedsByDownload = store.observeWebSeeds().first().groupBy { it.downloadId }
        val file = BackupFile(
            exportedAt = time.nowMs(),
            settings = BackupSettings(
                s.defaultFolder, s.maxSimultaneous, s.defaultConnections, s.wifiOnlyByDefault, s.autoVerifyByDefault,
                s.useWallpaperColors, s.themeMode.name, s.speedLimitOn, s.speedLimitValue, s.speedLimitUnit.name, s.speedFormat.name,
                s.chargingOnly, s.minBatteryPercent, s.openWhenDone, s.extractZips, s.organize.name,
                s.statsSince, s.adBlock, s.adBlockServer, s.statsEnabled,
                s.torrentVpnOnly, s.seedGoal.name, s.torrentUploadLimit, s.torrentRequireEncryption,
                s.searchEngine.name,
                s.downloadHours?.start, s.downloadHours?.end, s.speedLimitHours?.start, s.speedLimitHours?.end,
                s.startSharedLinks,
                s.videoQuality.name,
            ),
            downloads = store.all().map { it.toBackup(seedsByDownload[it.id].orEmpty()) },
            bookmarks = db.bookmarkDao().observe().first().map { BackupBookmark(it.url, it.title, it.host, it.addedAt, it.folder) },
            siteSettings = db.bookmarkDao().observeSites().first().map { BackupSiteSettings(it.host, it.blockPopups, it.allowAds) },
        )
        val text = json.encodeToString(BackupFile.serializer(), file).toByteArray()
        out.write(if (key == null) text else BackupLock.lock(text, key))
        out.flush()
    }

    /**
     * Throws [IOException] when [input] isn't a Tailrace backup or exceeds [MAX_IMPORT_BYTES];
     * [BackupLockedException] when it needs a [password], [WrongPasswordException] when that isn't it.
     */
    suspend fun import(input: InputStream, password: String? = null): ImportResult {
        val given = readCapped(input, MAX_LOCKED_BYTES)
        val raw = if (BackupLock.isLocked(given)) BackupLock.unlock(given, password ?: throw BackupLockedException()) else given
        if (raw.size > MAX_IMPORT_BYTES) throw IOException("Backup file is too large")
        val file = try {
            json.decodeFromString(BackupFile.serializer(), raw.decodeToString())
        } catch (e: SerializationException) {
            throw IOException("Not a Tailrace backup", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Not a Tailrace backup", e)
        }
        if (file.app != BackupFile.APP) throw IOException("Not a Tailrace backup")
        var added = 0
        var skipped = 0
        var addedMarks = 0
        db.withTransaction {
            // A torrent's name is stored as it calls itself, which may not be what a file may be called.
            val seen = store.all().mapTo(HashSet()) { it.url to safeName(it.fileName) }
            var order = store.nextQueueOrder()
            for (b in file.downloads) {
                if (!b.fitsARow() || !b.hasLink() || !seen.add(b.url to safeName(b.fileName))) {
                    skipped++
                    continue
                }
                val newId = store.insert(b.toEntity(order++, usableFolder(b.folder)))
                store.addWebSeeds(
                    b.webSeeds.filter { it.fileIndex >= WebSeed.ALL_FILES && historyKey(it.url) != null }
                        .map { WebSeedEntity(downloadId = newId, fileIndex = it.fileIndex, url = it.url, addedAt = it.addedAt) },
                )
                added++
            }
            val marks = db.bookmarkDao()
            val known = marks.observe().first().mapTo(HashSet()) { it.url }
            for (mark in file.bookmarks) {
                // A web page, as one bookmarked here is: any other kind of address could do something when it is opened.
                val page = historyKey(mark.url) ?: continue
                val host = page.toHttpUrlOrNull()?.host ?: continue
                if (known.add(page)) {
                    marks.upsert(BookmarkEntity(page, pageTitle(mark.title, host), host, mark.addedAt, folderName(mark.folder)))
                    addedMarks++
                }
            }
            val existingSites = marks.observeSites().first().mapTo(HashSet()) { it.host }
            for (site in file.siteSettings) {
                // As the Browser looks them up.
                val host = site.host.trim().lowercase()
                if (host.length in 1..MAX_HOST && existingSites.add(host)) {
                    marks.upsertSite(SiteSettingsEntity(host, site.blockPopups, site.allowAds))
                }
            }
        }
        // Last: an import that fails on the list leaves the settings as they were too.
        settings.restore(file.settings.toSettings(::usableFolder, settings.settings.first()))
        return ImportResult(added, skipped, addedMarks)
    }

    /** What can be downloaded, a file a page made, or the record of something finished: never a link to a file on this phone to be read. */
    private fun BackupDownload.hasLink(): Boolean =
        url.toHttpUrlOrNull() != null || MagnetLinks.isMagnet(url) || url.startsWith(PAGE_MADE_LINK) || status == DownloadStatus.COMPLETED.name

    /** Android's database can't read back a row of more than 2 MB: one such would keep the whole list from ever loading. */
    private fun BackupDownload.fitsARow(): Boolean =
        listOf(
            url, fileName, mimeType, folder, finalPath, expectedHash, computedHash, streamVideoUrl, streamAudioUrl, userAgent, referer,
            torrentInfoHash, torrentFilePriorities, torrentSeedGoal, subtitleUrl, subtitleLanguage, subtitlePath, privateSession,
        ).sumOf { it?.length ?: 0 } <= MAX_ROW_CHARS

    private fun readCapped(input: InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) throw IOException("Backup file is too large")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** A folder picked on another phone (or before a reinstall) can't be written to here: the default is. */
    private fun usableFolder(folder: String): String {
        if (!Publishing.isTreeUri(folder)) return folder
        val granted = context.contentResolver.persistedUriPermissions.any { it.uri.toString() == folder && it.isWritePermission }
        return if (granted) folder else AppSettings.DEFAULT_FOLDER
    }

    private fun usableLocation(location: String): Boolean =
        BackupLocations.isUsable(location, context.packageName, context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))

    private fun DownloadEntity.toBackup(seeds: List<WebSeedEntity>) = BackupDownload(
        url, fileName, mimeType, category.name, totalBytes, status.name, connections, wifiOnly, createdAt, startedAt, completedAt,
        folder, finalPath, hashAlgorithm?.name, expectedHash, autoVerify, computedHash, verifyState.name, kind.name,
        streamVideoUrl, streamAudioUrl, speedLimit, browserSession, userAgent, referer,
        torrentInfoHash, torrentFilePriorities, torrentSequential, torrentFirstLast,
        torrentSeedGoal, torrentUploadLimit, uploadedBytes,
        subtitleUrl, subtitleLanguage, subtitlePath,
        seeds.map { BackupWebSeed(it.fileIndex, it.url, it.addedAt) },
        privateSession,
        activeMs,
    )

    private fun BackupDownload.toEntity(order: Long, folder: String): DownloadEntity {
        // Only what a request's headers can carry.
        val session = BrowserSession.of(userAgent, referer)
        val finished = (status == DownloadStatus.COMPLETED.name || status == DownloadStatus.SEEDING.name) && finalPath?.let(::usableLocation) == true
        return DownloadEntity(
            url = url,
            fileName = safeName(fileName),
            mimeType = mimeType,
            category = enumOr(category, FileCategory.OTHER),
            totalBytes = totalBytes,
            downloadedBytes = if (finished) totalBytes ?: 0 else 0,
            // Unfinished: paused, to start over when resumed (its part didn't come along).
            status = if (finished) DownloadStatus.COMPLETED else DownloadStatus.PAUSED,
            connections = connections.coerceIn(1, 16),
            wifiOnly = wifiOnly,
            queueOrder = order,
            createdAt = createdAt,
            startedAt = startedAt,
            completedAt = completedAt.takeIf { finished },
            activeMs = if (finished) activeMs?.coerceAtLeast(0) else 0,
            folder = folder,
            finalPath = finalPath.takeIf { finished },
            hashAlgorithm = hashAlgorithm?.let { enumOr<HashAlgorithm>(it, HashAlgorithm.Default) },
            expectedHash = expectedHash,
            autoVerify = autoVerify,
            computedHash = computedHash.takeIf { finished },
            verifyState = if (finished) enumOr(verifyState, VerifyState.NONE) else VerifyState.NONE,
            kind = enumOr(kind, DownloadKind.FILE),
            streamVideoUrl = streamVideoUrl,
            streamAudioUrl = streamAudioUrl,
            speedLimit = speedLimit.coerceAtLeast(0),
            browserSession = browserSession,
            userAgent = session.userAgent,
            referer = session.referer,
            privateSession = privateSession,
            torrentInfoHash = torrentInfoHash,
            torrentFilePriorities = torrentFilePriorities,
            torrentSequential = torrentSequential,
            torrentFirstLast = torrentFirstLast,
            torrentSeedGoal = torrentSeedGoal,
            torrentUploadLimit = torrentUploadLimit.coerceAtLeast(0),
            uploadedBytes = uploadedBytes.coerceAtLeast(0),
            subtitleUrl = subtitleUrl,
            subtitleLanguage = subtitleLanguage,
            subtitlePath = subtitlePath?.takeIf { finished && usableLocation(it) },
        )
    }

    private fun BackupSettings.toSettings(folder: (String) -> String, current: AppSettings) = AppSettings(
        defaultFolder = folder(defaultFolder),
        maxSimultaneous = maxSimultaneous.coerceIn(1, 5),
        defaultConnections = defaultConnections.takeIf { it in AppSettings.ConnectionChoices } ?: AppSettings().defaultConnections,
        wifiOnlyByDefault = wifiOnlyByDefault,
        autoVerifyByDefault = autoVerifyByDefault,
        useWallpaperColors = useWallpaperColors,
        themeMode = enumOr(themeMode, ThemeMode.SYSTEM),
        speedLimitOn = speedLimitOn,
        speedLimitValue = speedLimitValue.coerceIn(0.0, SpeedUnit.MAX_VALUE),
        speedLimitUnit = SpeedUnit.fromName(speedLimitUnit) ?: SpeedUnit.MBYTES,
        speedFormat = enumOr(speedFormat, SpeedFormat.BYTES),
        chargingOnly = chargingOnly,
        minBatteryPercent = minBatteryPercent.coerceIn(0, 100),
        downloadHours = hours(downloadHoursStart, downloadHoursEnd),
        speedLimitHours = hours(speedLimitHoursStart, speedLimitHoursEnd),
        openWhenDone = openWhenDone,
        startSharedLinks = startSharedLinks,
        extractZips = extractZips,
        organize = enumOr(organize, Organize.OFF),
        statsEnabled = statsEnabled,
        statsSince = statsSince,
        adBlock = adBlock,
        adBlockServer = adBlockServer.takeIf(AdBlockServers::isValid) ?: AdBlockServers.DEFAULT,
        // Turned on by an import, never off: torrents would connect outside the VPN without a word.
        torrentVpnOnly = current.torrentVpnOnly || torrentVpnOnly == true,
        seedGoal = seedGoal?.let { enumOr(it, current.seedGoal) } ?: current.seedGoal,
        torrentUploadLimit = torrentUploadLimit?.coerceAtLeast(0) ?: current.torrentUploadLimit,
        torrentRequireEncryption = torrentRequireEncryption ?: current.torrentRequireEncryption,
        searchEngine = searchEngine?.let { enumOr(it, current.searchEngine) } ?: current.searchEngine,
        videoQuality = videoQuality?.let { enumOr(it, current.videoQuality) } ?: current.videoQuality,
        // Never in a backup: the one this phone has stays.
        proxy = current.proxy,
        // Asked once per install: a restored phone asks again.
        notificationPromptShown = false,
    )

    private fun safeName(name: String) = HttpHeaders.sanitizeFileName(name).ifEmpty { "download" }

    /** None when either end is missing or no time of day. */
    private fun hours(start: Int?, end: Int?): TimeWindow? {
        val day = 0 until TimeWindow.MINUTES_PER_DAY
        return if (start != null && end != null && start in day && end in day) TimeWindow(start, end) else null
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E = enumValues<E>().firstOrNull { it.name == name } ?: fallback

    private companion object {
        const val MAX_IMPORT_BYTES = 20 * 1024 * 1024

        /** At three bytes a character at most, well within what a row may hold. */
        const val MAX_ROW_CHARS = 500_000
        const val MAX_HOST = 253

        /** A locked one is written in Base64, a third longer. */
        const val MAX_LOCKED_BYTES = MAX_IMPORT_BYTES / 3 * 4 + 4096
    }
}
