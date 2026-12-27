package com.tailrace.app.data.sample

import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.TorrentState
import com.tailrace.app.engine.torrent.TorrentMeta
import java.time.Duration
import java.time.Instant

/** Torrents for previews, the design captures and UI tests: open, freely shared things. */
object SampleTorrents {
    private const val MB = 1_000_000L
    private const val GB = 1_000_000_000L

    private val films = listOf(
        TorrentFile(0, "Sintel.2010.1080p.mkv", 1_230 * MB),
        TorrentFile(1, "Sintel.2010.720p.mkv", 640 * MB),
        TorrentFile(2, "Subtitles/sintel_en.srt", 42_000),
        TorrentFile(3, "Subtitles/sintel_de.srt", 44_000),
        TorrentFile(4, "Extras/making-of.mp4", 410 * MB),
        TorrentFile(5, "Extras/poster.jpg", 2_400_000),
        TorrentFile(6, "README.txt", 1_800),
    )

    /** A `.torrent`/magnet link's list, as the inspector gives it. */
    val meta = TorrentMeta(
        name = "Sintel (2010) Open Movie",
        infoHash = "08ada5a7a6183aae1e09d831df6748d566095a10",
        files = films,
        pieceSize = 1_048_576,
        pieceCount = 2_177,
        trackers = 4,
        magnet = "magnet:?xt=urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10&dn=Sintel",
        bytes = ByteArray(0),
    )

    const val MAGNET = "magnet:?xt=urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10&dn=Sintel+%282010%29+Open+Movie&tr=udp%3A%2F%2Ftracker.example.org%3A1337"

    /** A map as a sequential download leaves it: mostly in from the start, scattered pieces after. */
    private fun map(cells: Int = 400, front: Float = 0.42f): List<Float> {
        val random = java.util.Random(7)
        return List(cells) { i ->
            val at = i.toFloat() / cells
            when {
                at < front -> 1f
                at < front + 0.04f -> if (random.nextFloat() < 0.6f) random.nextFloat() else 1f
                random.nextFloat() < 0.22f * (1 - at) -> 1f
                random.nextFloat() < 0.05f -> random.nextFloat()
                else -> 0f
            }
        }
    }

    fun downloads(now: Instant = Instant.now()): List<Download> {
        val started = now.minus(Duration.ofMinutes(9))
        val downloading = films.map { f ->
            when (f.index) {
                0 -> f.copy(downloadedBytes = 1_230 * MB * 58 / 100, priority = FilePriority.HIGH)
                1 -> f.copy(priority = FilePriority.SKIP)
                4 -> f.copy(downloadedBytes = 120 * MB, priority = FilePriority.LOW)
                else -> f.copy(downloadedBytes = f.sizeBytes)
            }
        }
        val wanted = downloading.filter { it.wanted }
        return listOf(
            Download(
                id = 101,
                url = MAGNET,
                fileName = "Sintel (2010) Open Movie",
                category = FileCategory.VIDEO,
                status = DownloadStatus.DOWNLOADING,
                totalBytes = wanted.sumOf { it.sizeBytes },
                downloadedBytes = wanted.sumOf { it.downloadedBytes },
                bytesPerSecond = 4_600_000,
                etaSeconds = 160,
                createdAt = started,
                startedAt = started,
                savedTo = "/storage/emulated/0/Download",
                kind = DownloadKind.TORRENT,
                torrent = TorrentState(
                    rootFolder = "Sintel (2010) Open Movie",
                    infoHash = meta.infoHash,
                    files = downloading,
                    peers = 23,
                    seeds = 17,
                    swarmPeers = 140,
                    swarmSeeds = 96,
                    uploadBytesPerSecond = 310_000,
                    uploadedBytes = 84 * MB,
                    pieceBuckets = map(),
                    pieceCount = 2_177,
                    piecesDone = 1_214,
                    pieceSize = 1_048_576,
                    trackers = 4,
                    sequential = false,
                    firstLastFirst = true,
                    magnet = MAGNET,
                    webSeeds = listOf(
                        com.tailrace.app.domain.model.WebSeed(1, "https://cdn.blender-mirror.org/movies/sintel/Sintel.2010.1080p.mkv", 0, com.tailrace.app.domain.model.WebSeedState.Active, 212 * MB, 2_300_000),
                        com.tailrace.app.domain.model.WebSeed(3, "https://mirror.example.org/pub/", com.tailrace.app.domain.model.WebSeed.ALL_FILES, com.tailrace.app.domain.model.WebSeedState.Active, 96 * MB, 1_100_000),
                        com.tailrace.app.domain.model.WebSeed(2, "https://archive.example.net/media/making-of.mp4", 4, com.tailrace.app.domain.model.WebSeedState.Failed(com.tailrace.app.domain.model.WebSeedProblem.SIZE_MISMATCH)),
                        com.tailrace.app.domain.model.WebSeed(4, "https://files.example.com/sintel/Sintel.2010.720p.mkv", 1, com.tailrace.app.domain.model.WebSeedState.Waiting(busy = true), 48 * MB),
                    ),
                ),
            ),
            Download(
                id = 102,
                url = "magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny",
                fileName = "Big Buck Bunny 4K",
                category = FileCategory.VIDEO,
                status = DownloadStatus.SEEDING,
                totalBytes = 3_450 * MB,
                downloadedBytes = 3_450 * MB,
                createdAt = now.minus(Duration.ofHours(2)),
                startedAt = now.minus(Duration.ofHours(2)),
                savedTo = "/storage/emulated/0/Download",
                kind = DownloadKind.TORRENT,
                torrent = TorrentState(
                    infoHash = "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c",
                    files = listOf(TorrentFile(0, "bbb_sunflower_2160p_60fps.mp4", 3_450 * MB, 3_450 * MB, location = "/storage/emulated/0/Download/bbb.mp4")),
                    peers = 6,
                    seeds = 0,
                    uploadBytesPerSecond = 1_250_000,
                    uploadedBytes = 2_070 * MB,
                    pieceBuckets = List(400) { 1f },
                    pieceCount = 3_291,
                    piecesDone = 3_291,
                    pieceSize = 1_048_576,
                    trackers = 3,
                    seedGoal = SeedGoal.RATIO_1,
                ),
            ),
            Download(
                id = 103,
                url = "magnet:?xt=urn:btih:c9e15763f722f23e98a29decdfae341b98d53056&dn=Cosmos+Laundromat",
                fileName = "Cosmos Laundromat (2015)",
                category = FileCategory.VIDEO,
                status = DownloadStatus.WAITING_FOR_VPN,
                totalBytes = 2 * GB,
                downloadedBytes = 380 * MB,
                createdAt = now.minus(Duration.ofMinutes(30)),
                savedTo = "/storage/emulated/0/Download",
                kind = DownloadKind.TORRENT,
                torrent = TorrentState(infoHash = "c9e15763f722f23e98a29decdfae341b98d53056", trackers = 2),
            ),
            Download(
                id = 104,
                url = "magnet:?xt=urn:btih:a88fda5954e89178c372716a6a78b8180ed4dad3&dn=Wikipedia+dump",
                fileName = "a88fda5954e89178c372716a6a78b8180ed4dad3",
                category = FileCategory.OTHER,
                status = DownloadStatus.CONNECTING,
                totalBytes = null,
                downloadedBytes = 0,
                createdAt = now.minus(Duration.ofMinutes(1)),
                savedTo = "/storage/emulated/0/Download",
                kind = DownloadKind.TORRENT,
                torrent = TorrentState(infoHash = "a88fda5954e89178c372716a6a78b8180ed4dad3", hasMetadata = false, peers = 4),
            ),
        )
    }

    /** What the details tabs show of Sintel while it downloads: trackers, peers, what its file says. */
    fun live(): com.tailrace.app.domain.model.TorrentLive = com.tailrace.app.domain.model.TorrentLive(
        trackers = listOf(
            com.tailrace.app.domain.model.TorrentTracker("udp://tracker.opentrackr.org:1337/announce", 0, com.tailrace.app.domain.model.TrackerState.WORKING, seeds = 214, leechers = 37, downloaded = 9_812, nextAnnounceSeconds = 1_620),
            com.tailrace.app.domain.model.TorrentTracker("udp://open.demonii.com:1337/announce", 1, com.tailrace.app.domain.model.TrackerState.WORKING, seeds = 188, leechers = 21, downloaded = 7_406),
            com.tailrace.app.domain.model.TorrentTracker("https://tracker.example.org:443/announce", 2, com.tailrace.app.domain.model.TrackerState.UPDATING),
            com.tailrace.app.domain.model.TorrentTracker("udp://tracker.dead.example:6969/announce", 3, com.tailrace.app.domain.model.TrackerState.ERROR, message = "Host not found"),
        ),
        peers = listOf(
            com.tailrace.app.domain.model.TorrentPeer("203.0.113.24:51413", "Transmission 4.0.6", 1f, 1_840_000, 0, 412 * MB, 0, seed = true, encrypted = true, country = "DE"),
            com.tailrace.app.domain.model.TorrentPeer("198.51.100.7:6881", "qBittorrent 5.1.2", 1f, 960_000, 12_000, 205 * MB, 3 * MB, seed = true, utp = true, country = "BR"),
            com.tailrace.app.domain.model.TorrentPeer("[2001:db8::42]:55555", "libtorrent 2.0.11", 0.63f, 310_000, 84_000, 62 * MB, 18 * MB, encrypted = true, incoming = true, country = "JP"),
            com.tailrace.app.domain.model.TorrentPeer("192.0.2.88:40000", "Deluge 2.1.1", 0.18f, 45_000, 160_000, 4 * MB, 41 * MB, utp = true),
            com.tailrace.app.domain.model.TorrentPeer("cdn.example.org:443", "", 1f, 2_100_000, 0, 530 * MB, 0, web = true),
        ),
        dht = true,
        pex = true,
        lsd = true,
        comment = "Sintel, a free Blender open movie. CC BY 3.0.",
        createdBy = "mktorrent 1.1",
        createdAt = Instant.parse("2010-09-30T12:00:00Z"),
        savePath = "/storage/emulated/0/Movies/Films",
        availability = 12.4f,
        activeSeconds = 3_240,
        seedingSeconds = 0,
        uploadLimit = 500_000,
        running = true,
    )
}
