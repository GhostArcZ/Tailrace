package com.tailrace.app.domain.model

/** How much of a torrent's file to fetch: not at all, as usual, or before the others. */
enum class FilePriority {
    SKIP,
    LOW,
    NORMAL,
    HIGH,
    ;

    companion object
}

/** One file inside a torrent. [path] is inside the torrent's own folder, with `/` between folders. */
data class TorrentFile(
    val index: Int,
    val path: String,
    val sizeBytes: Long,
    val downloadedBytes: Long = 0,
    val priority: FilePriority = FilePriority.NORMAL,
    /** Where the file is once it can be opened: a path or a content URI; null before. */
    val location: String? = null,
) {
    val name: String get() = path.substringAfterLast('/')

    /** The folders above the file inside the torrent ("Season 1/Extras"), or "" at the top. */
    val folder: String get() = path.substringBeforeLast('/', "")

    val wanted: Boolean get() = priority != FilePriority.SKIP

    val progress: Float get() = if (sizeBytes <= 0) 1f else (downloadedBytes.toFloat() / sizeBytes).coerceIn(0f, 1f)

    val isDone: Boolean get() = downloadedBytes >= sizeBytes
}

/**
 * How long a finished torrent keeps uploading to others: not at all, until it has sent as much as
 * it took (1×) or twice that (2×), or until the user stops it.
 */
enum class SeedGoal(val ratio: Float?) {
    OFF(0f),
    RATIO_1(1f),
    RATIO_2(2f),
    ALWAYS(null),
    ;

    /** Whether a torrent that has sent [ratio] times its size has done its part. */
    fun reached(ratio: Float): Boolean = this.ratio?.let { ratio >= it } ?: false
}

/** What a torrent download is doing beyond the bytes it has: its files, the swarm, what it sent. */
data class TorrentState(
    /** The v1 info-hash in hex (40 characters), or the v2 one (64) for a v2-only torrent. */
    val infoHash: String,
    /** The file list is known: always for a `.torrent` file, after the peers sent it for a magnet link. */
    val hasMetadata: Boolean = true,
    val files: List<TorrentFile> = emptyList(),
    /** Connected peers, and how many of them have the whole torrent. */
    val peers: Int = 0,
    val seeds: Int = 0,
    /** The swarm as the trackers count it, when they say. */
    val swarmPeers: Int? = null,
    val swarmSeeds: Int? = null,
    val uploadBytesPerSecond: Long = 0,
    /** Sent to others since the torrent was added, over every session. */
    val uploadedBytes: Long = 0,
    /** Pieces in order, grouped into a few buckets, each 0..1: what the piece bar draws. */
    val pieceBuckets: List<Float> = emptyList(),
    val pieceCount: Int = 0,
    val piecesDone: Int = 0,
    val pieceSize: Long = 0,
    val trackers: Int = 0,
    /** Pieces are fetched in order, so a video can play before it is finished. */
    val sequential: Boolean = false,
    /** Each wanted file's first and last pieces are fetched first. */
    val firstLastFirst: Boolean = false,
    /** A magnet link that adds this torrent anywhere. */
    val magnet: String? = null,
    /** The folder the torrent makes (its name), for a torrent of several files; null for one file. */
    val rootFolder: String? = null,
    /** How long it shares once finished (Settings → Torrents), for the Sharing card. */
    val seedGoal: SeedGoal = SeedGoal.OFF,
    /** Web servers that have some of its files, fetched alongside the peers. */
    val webSeeds: List<WebSeed> = emptyList(),
    /** 0..1 while its files are being checked against the torrent's hashes ("Check files"). */
    val checking: Float? = null,
) {
    val wantedFiles: List<TorrentFile> get() = files.filter { it.wanted }

    /** Of the wanted files, the biggest: what "Open" opens for a torrent of several files. */
    val mainFile: TorrentFile? get() = wantedFiles.maxByOrNull { it.sizeBytes }

    /** What was sent for each byte the torrent holds: 1.0 is as much as it took. */
    fun ratio(sizeBytes: Long): Float = if (sizeBytes <= 0) 0f else uploadedBytes.toFloat() / sizeBytes
}

/** A link that is a torrent: a magnet link with an info-hash. */
object MagnetLinks {
    private val hashParam = Regex("""(?i)(?:^|[?&])xt=urn:(btih|btmh):([^&]+)""")

    fun isMagnet(text: String): Boolean {
        val t = text.trim()
        return t.startsWith("magnet:?", ignoreCase = true) && hashParam.containsMatchIn(t.substringAfter('?'))
    }

    /** The first magnet link in [text], which may hold other words around it. */
    fun find(text: String): String? = inText.findAll(text).map { it.value.trimEnd('\'') }.firstOrNull(::isMagnet)

    // An apostrophe in a name that wasn't encoded is part of the link, one around it is not (as in [Links]).
    private val inText = Regex("""(?i)(?<=')magnet:\?[^\s"'<>]+|(?<!')magnet:\?[^\s"<>]+""")

    /**
     * [magnet] without what makes it too long to keep in the database: a torrent may name thousands of
     * trackers, and a row of megabytes couldn't be read back. The hashes and what comes first stay; the
     * torrent's own data still has every tracker.
     */
    fun shortened(magnet: String, limit: Int = MAX_KEPT_LENGTH): String {
        if (magnet.length <= limit) return magnet
        val parts = magnet.substringAfter('?').split('&')
        val (hashes, others) = parts.partition { it.length <= MAX_HASH_LENGTH && hashParam.containsMatchIn(it) }
        val out = StringBuilder("magnet:?").append(hashes.take(2).joinToString("&"))
        for (part in others) if (out.length + 1 + part.length <= limit) out.append('&').append(part)
        return out.toString()
    }

    private const val MAX_KEPT_LENGTH = 32 * 1024
    private const val MAX_HASH_LENGTH = 100

    /** The name a magnet link suggests (`dn=`), decoded; null when it gives none. */
    fun displayName(magnet: String): String? = magnet.substringAfter('?').split('&')
        .firstOrNull { it.startsWith("dn=", ignoreCase = true) }
        ?.substring(3)
        ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    /**
     * The info-hash a magnet link names, in lower-case hex however it is written there, as
     * libtorrent gives it; null when it names none. Of a v1 and a v2 hash, the v1 one.
     */
    fun infoHash(magnet: String): String? {
        val hashes = hashParam.findAll(magnet.substringAfter('?')).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val (kind, raw) = hashes.firstOrNull { it.first.equals("btih", ignoreCase = true) } ?: hashes.firstOrNull() ?: return null
        return when {
            // A multihash: 0x12 (SHA-256), 0x20 (32 bytes), then the hash.
            kind.equals("btmh", ignoreCase = true) -> raw.lowercase().let { if (it.length == 68) it.removePrefix("1220") else it }
            raw.length == 32 -> hexOfBase32(raw) ?: raw
            else -> raw.lowercase()
        }
    }

    private fun hexOfBase32(text: String): String? {
        val digits = text.uppercase().map { "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(it) }
        if (-1 in digits) return null
        // 5 bits a letter, 4 a hex digit.
        return digits.joinToString("") { it.toString(2).padStart(5, '0') }.chunked(4).joinToString("") { it.toInt(2).toString(16) }
    }
}

/**
 * A link to one of a torrent's files on a web server (or to the whole file of a one-file torrent).
 * Its pieces are fetched from there over HTTP alongside the peers, and checked against the
 * torrent's hashes like any other piece.
 */
data class WebSeed(
    val id: Long,
    val url: String,
    /** Which of the torrent's files the link is. */
    val fileIndex: Int,
    val state: WebSeedState = WebSeedState.Idle,
    /** Sent by this server so far (pieces that passed the check). */
    val downloadedBytes: Long = 0,
    val bytesPerSecond: Long = 0,
) {
    val host: String get() = url.substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@')

    /** A link to a folder that mirrors the whole torrent, not to one file. */
    val allFiles: Boolean get() = fileIndex == ALL_FILES

    companion object {
        /** [fileIndex] of a link to the torrent's folder (BEP 19: the link, the torrent's name, each file's path). */
        const val ALL_FILES = -1
    }
}

/** What a web source is doing. */
sealed interface WebSeedState {
    /** Not running (the torrent is paused or finished). */
    data object Idle : WebSeedState

    /** Its size and range support are being checked. */
    data object Checking : WebSeedState

    /** Fetching pieces. */
    data object Active : WebSeedState

    /** Its file is complete: nothing left for it to fetch. */
    data object Done : WebSeedState

    /**
     * Turned away for now ([busy]: the server said so, HTTP 429/503; else no answer, a dropped
     * connection or a server error): it tries again by itself, a little later each time.
     */
    data class Waiting(val busy: Boolean) : WebSeedState

    /** It can't be used: the reason in words for the user. */
    data class Failed(val reason: WebSeedProblem, val detail: String? = null) : WebSeedState
}

enum class WebSeedProblem {
    /** The server's file is another size than the torrent's. */
    SIZE_MISMATCH,

    /** The server sends whole files only: pieces can't be asked for. */
    NO_RANGES,

    /** The link answers with an error (gone, forbidden) or not at all. */
    UNREACHABLE,

    /** Pieces from it failed the torrent's check: another file under the same name. */
    BAD_DATA,

    /** Torrents go through a proxy, which can't reach the phone's own web seed that carries single-file links. */
    PROXY,
}

/** A tracker of a torrent, as libtorrent last heard from it. */
data class TorrentTracker(
    val url: String,
    /** Trackers of one tier stand in for each other; a lower tier is asked first. */
    val tier: Int = 0,
    val state: TrackerState = TrackerState.NOT_CONTACTED,
    /** What it said when it failed (or a warning it sent), as given. */
    val message: String? = null,
    /** From its last scrape: peers with the whole torrent, peers still downloading, finished downloads. */
    val seeds: Int? = null,
    val leechers: Int? = null,
    val downloaded: Int? = null,
    /** Seconds until it is asked again, while the torrent runs. */
    val nextAnnounceSeconds: Long? = null,
)

enum class TrackerState { WORKING, UPDATING, ERROR, NOT_CONTACTED }

/** A peer the torrent is connected to. */
data class TorrentPeer(
    /** "address:port". */
    val address: String,
    /** Its BitTorrent client, as it names itself ("qBittorrent 5.1.2"); may be blank. */
    val client: String,
    val progress: Float,
    val downBytesPerSecond: Long,
    val upBytesPerSecond: Long,
    /** Over this connection. */
    val downloadedBytes: Long,
    val uploadedBytes: Long,
    val seed: Boolean = false,
    val encrypted: Boolean = false,
    val utp: Boolean = false,
    /** It connected to us. */
    val incoming: Boolean = false,
    /** A web server (a web seed), not a BitTorrent peer. */
    val web: Boolean = false,
    /** The country its address is registered in, in two letters ("DE"); null when not known. */
    val country: String? = null,
)

/**
 * What the torrent details show beyond [TorrentState], read only while they are on screen: its
 * trackers, its peers, and what the torrent file says of itself.
 */
data class TorrentLive(
    val trackers: List<TorrentTracker> = emptyList(),
    val peers: List<TorrentPeer> = emptyList(),
    /** Whether peers are also found through the DHT, peer exchange and on the local network. */
    val dht: Boolean = false,
    val pex: Boolean = false,
    val lsd: Boolean = false,
    /** From the torrent file: its comment, who made it with what, and when. */
    val comment: String? = null,
    val createdBy: String? = null,
    val createdAt: java.time.Instant? = null,
    /** A private torrent uses only its trackers (no DHT, peer exchange or local peers). */
    val isPrivate: Boolean = false,
    /** Where libtorrent writes it (a path), or the picked folder it is copied to. */
    val savePath: String? = null,
    /** How many whole copies the connected peers have between them (1.0: one, together). */
    val availability: Float? = null,
    /** Time it has run, and of that, shared after finishing (over every session). */
    val activeSeconds: Long = 0,
    val seedingSeconds: Long = 0,
    /** This torrent's own limits in bytes per second (0: none). */
    val downloadLimit: Long = 0,
    val uploadLimit: Long = 0,
    /** Its own sharing goal; null: as Settings says. */
    val seedGoal: SeedGoal? = null,
    val running: Boolean = false,
)
