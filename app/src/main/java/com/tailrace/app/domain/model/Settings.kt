package com.tailrace.app.domain.model

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** The quality a video picked in the Browser starts on; one it doesn't come in: the next one down. */
enum class VideoQuality(val maxHeight: Int?) {
    /** The one the page's player is on. */
    PLAYING(null),
    BEST(null),
    P1080(1080),
    P720(720),
    P480(480),
}

/** Search engine used when typing a query in the Browser address bar. */
enum class SearchEngine(val baseUrl: String, val queryParam: String = "q") {
    DUCKDUCKGO("https://duckduckgo.com/"),
    GOOGLE("https://www.google.com/search"),
    BRAVE("https://search.brave.com/search"),
    STARTPAGE("https://www.startpage.com/sp/search", "query"),
    QWANT("https://www.qwant.com/"),
}

/** Where in the chosen folder a new download goes: the folder itself, a folder per kind, or per site. */
enum class Organize {
    OFF,
    BY_TYPE,
    BY_SITE,
    ;

    /** The sub-folder for a download of [category] from [url]; null keeps it in the folder itself. */
    fun subFolder(category: FileCategory, url: String): String? = when (this) {
        OFF -> null
        BY_TYPE -> when (category) {
            FileCategory.VIDEO -> "Videos"
            FileCategory.AUDIO -> "Music"
            FileCategory.IMAGE -> "Pictures"
            FileCategory.DOCUMENT -> "Documents"
            FileCategory.ARCHIVE -> "Archives"
            FileCategory.APP -> "Apps"
            FileCategory.OTHER -> null
        }
        // A link without a site (a magnet link) stays in the folder itself.
        BY_SITE -> {
            val host = url.toHttpUrlOrNull()?.host
                ?: if (!url.contains("://")) null else url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
                    .substringAfterLast('@').substringBefore(':')
            host?.removePrefix("www.")?.lowercase()
                ?.map { c -> if (c.isLetterOrDigit() || c == '.' || c == '-') c else '_' }?.joinToString("")
                ?.takeIf { it.isNotBlank() && it.trim('.').isNotEmpty() }
        }
    }
}

data class AppSettings(
    val defaultFolder: String = DEFAULT_FOLDER,
    /** The folder chosen before can't be written to any more, so [defaultFolder] is Download again. */
    val defaultFolderLost: Boolean = false,
    val maxSimultaneous: Int = 3,
    val defaultConnections: Int = 8,
    val wifiOnlyByDefault: Boolean = false,
    val autoVerifyByDefault: Boolean = true,
    val useWallpaperColors: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** The one-time notification explanation was shown (asked at the first download). */
    val notificationPromptShown: Boolean = false,
    /** The speed limit is applied. Off keeps [speedLimitValue] for next time. */
    val speedLimitOn: Boolean = false,
    /** The limit as typed, in [speedLimitUnit]. 0 means none. */
    val speedLimitValue: Double = 0.0,
    val speedLimitUnit: SpeedUnit = SpeedUnit.MBYTES,
    /** The hours the speed limit is for; null: always. Any other time there is no limit. */
    val speedLimitHours: TimeWindow? = null,
    /** How speeds read in the lists, the details, the notifications and the limit itself. */
    val speedFormat: SpeedFormat = SpeedFormat.BYTES,
    /** Downloads run only while the phone is charging. */
    val chargingOnly: Boolean = false,
    /** Downloads wait while the battery is below this percent and not charging; 0 is never. */
    val minBatteryPercent: Int = 0,
    /** The hours downloads may run in; null: always. */
    val downloadHours: TimeWindow? = null,
    /** A download that finishes while the app is on screen opens at once. */
    val openWhenDone: Boolean = false,
    /** A link shared from another app downloads at once; off, New download asks first. */
    val startSharedLinks: Boolean = false,
    /** A finished ZIP archive is unpacked into a folder beside it. */
    val extractZips: Boolean = false,
    /** New downloads go into a folder per kind of file or per site (inside the chosen folder). */
    val organize: Organize = Organize.OFF,
    /**
     * Settings → Statistics: whether the Statistics page can be opened. Off until turned on; the
     * numbers are worked out from the finished downloads when the page is shown, so nothing is kept
     * for them while it is off, and turning it on shows them all.
     */
    val statsEnabled: Boolean = false,

    /** Statistics count downloads finished from this moment (epoch ms; null: all). Moved by "Delete statistics". */
    val statsSince: Long? = null,
    /** The Browser blocks ads and trackers, as the [adBlockServer] (DNS over HTTPS) says which hosts serve them. */
    val adBlock: Boolean = false,
    val adBlockServer: String = AdBlockServers.DEFAULT,
    /** Total ads and trackers blocked by the Browser since stats were last reset. */
    val adsBlockedCount: Long = 0L,
    /** Search engine used for address-bar searches in the Browser tab. */
    val searchEngine: SearchEngine = SearchEngine.DUCKDUCKGO,
    /** The quality New download starts on for a video of a page. */
    val videoQuality: VideoQuality = VideoQuality.PLAYING,
    /** Torrents run only while a VPN is connected, and stop the moment it drops. */
    val torrentVpnOnly: Boolean = false,
    /** How long a finished torrent keeps uploading to others. */
    val seedGoal: SeedGoal = SeedGoal.OFF,
    /** Cap on what torrents send, bytes per second for all of them; 0 is none. */
    val torrentUploadLimit: Long = 0,
    /** Only peers that encrypt the connection (fewer peers, but a network sees less). */
    val torrentRequireEncryption: Boolean = false,
    /** Settings → Network → Proxy. */
    val proxy: ProxySettings = ProxySettings(),
) {
    /** The limit in bytes per second for all downloads together, in its hours ([speedLimitHours]); 0 means no limit. */
    val speedLimit: Long
        get() = if (speedLimitOn) speedLimitUnit.bytesPerSecond(speedLimitValue) else 0L

    companion object {
        const val DEFAULT_FOLDER = "Download"
        val ConnectionChoices = listOf(1, 4, 8, 16)

        /** A video stream fetches at most this many of its pieces at once, whatever number of connections is chosen. */
        const val MAX_STREAM_CONNECTIONS = 8
        val SimultaneousChoices = listOf(1, 2, 3, 4, 5)

        /** "Pause when the battery is below": off, or one of these percents. */
        val BatteryChoices = listOf(0, 15, 30, 50)

        /** Torrent upload caps offered in Settings, bytes per second: none, 100 KB/s, 500 KB/s, 2 MB/s. */
        val UploadLimitChoices = listOf(0L, 100_000L, 500_000L, 2_000_000L)
    }
}

/** How speeds are written everywhere: in bytes (8.1 MB/s, what a file manager shows) or in bits (65 Mbps, what an internet plan quotes). */
enum class SpeedFormat { BYTES, BITS }

/** The units a speed limit is typed in: two for each [SpeedFormat]. 1 Mbps is 125,000 bytes per second, 1 MB/s is 1,000,000. */
enum class SpeedUnit(val format: SpeedFormat, private val bytesPerUnit: Double) {
    KBYTES(SpeedFormat.BYTES, 1_000.0),
    MBYTES(SpeedFormat.BYTES, 1_000_000.0),
    KBPS(SpeedFormat.BITS, 125.0),
    MBPS(SpeedFormat.BITS, 125_000.0);

    /** What [value] of this unit is, in bytes per second; 0 for nothing, and never 0 for something. */
    fun bytesPerSecond(value: Double): Long = if (value > 0) toBytesPerSecond(value).toLong().coerceAtLeast(1L) else 0L

    fun toBytesPerSecond(value: Double): Double = value * bytesPerUnit

    /** The limit it starts from when it is switched on with none typed: 1 MB/s, as this unit has it. */
    val firstLimit: Double get() = MBYTES.bytesPerUnit / bytesPerUnit

    companion object {
        /** The most that can be typed, in any unit: 100,000 Mbps is 100 Gbps, no link has more. */
        const val MAX_VALUE = 100_000.0

        /** The unit for a name stored by an older version, which called the bit units KBIT and MBIT. */
        fun fromName(name: String?): SpeedUnit? = when (name) {
            "KBIT" -> KBPS
            "MBIT" -> MBPS
            else -> entries.firstOrNull { it.name == name }
        }

        /**
         * A speed written in [format]: in the larger unit when that gives a whole or two-decimal
         * number of at least 1 ("1 MB/s", "2.5 Mbps"), otherwise in the smaller one ("312.5 KB/s"),
         * so changing the format moves the number and not the speed.
         */
        fun best(bytesPerSecond: Double, format: SpeedFormat): Pair<Double, SpeedUnit> {
            val large = if (format == SpeedFormat.BITS) MBPS else MBYTES
            val small = if (format == SpeedFormat.BITS) KBPS else KBYTES
            if (bytesPerSecond <= 0) return 0.0 to large
            val inLarge = bytesPerSecond / large.bytesPerUnit
            if (inLarge >= 1.0 && isTwoDecimals(inLarge)) return inLarge.coerceAtMost(MAX_VALUE) to large
            return round2(bytesPerSecond / small.bytesPerUnit).coerceAtMost(MAX_VALUE) to small
        }

        private fun round2(v: Double) = Math.round(v * 100) / 100.0

        private fun isTwoDecimals(v: Double) = Math.abs(round2(v) - v) < 1e-9
    }
}

/**
 * DNS-over-HTTPS servers that block ads and trackers, by answering `0.0.0.0` or "no such domain"
 * for the hosts on their lists. The user may give another (any https:// DoH address).
 */
object AdBlockServers {
    const val ADGUARD = "https://dns.adguard-dns.com/dns-query"
    const val ADGUARD_FAMILY = "https://family.adguard-dns.com/dns-query"
    const val MULLVAD = "https://adblock.dns.mullvad.net/dns-query"
    const val CONTROL_D = "https://freedns.controld.com/p2"
    const val DEFAULT = ADGUARD

    /** The ones offered by name, in this order. */
    val presets = listOf(ADGUARD, ADGUARD_FAMILY, MULLVAD, CONTROL_D)

    /** An address a server could have: https, a host, no spaces. */
    fun isValid(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.any { it.isWhitespace() }) return false
        val parsed = trimmed.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return false
        // A sign-in in the address would be left out of the questions.
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        val labels = parsed.host.removeSuffix(".").split('.')
        return labels.size > 1 && labels.none { it.isEmpty() }
    }
}
