package com.tailrace.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.tailrace.app.domain.model.DownloadError
import com.tailrace.app.domain.model.DownloadKind
import com.tailrace.app.domain.model.PAGE_MADE_LINK
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.domain.model.LinkReason
import com.tailrace.app.domain.model.VerifyState

/** One download. Times are epoch milliseconds. Enums are stored by name. */
@Entity(tableName = "downloads", indices = [Index("status"), Index("deletedAt")])
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val fileName: String,
    val mimeType: String? = null,
    val category: FileCategory,
    /** Null when the server didn't say. */
    val totalBytes: Long? = null,
    val downloadedBytes: Long = 0,
    val status: DownloadStatus,
    val error: DownloadError? = null,
    val errorDetail: String? = null,
    val resumable: Boolean = false,
    val etag: String? = null,
    val lastModified: String? = null,
    val connections: Int,
    val wifiOnly: Boolean = false,
    val scheduledAt: Long? = null,
    val queueOrder: Long = 0,
    val createdAt: Long,
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    /** Destination: a relative path like "Download/Tailrace" or a SAF tree URI. */
    val folder: String,
    /** Where the finished file is: a path or a content URI. */
    val finalPath: String? = null,
    val hashAlgorithm: HashAlgorithm? = null,
    val expectedHash: String? = null,
    val autoVerify: Boolean = true,
    val verifyState: VerifyState = VerifyState.NONE,
    val computedHash: String? = null,
    /** Set when removed with undo pending; purged after the undo window. */
    val deletedAt: Long? = null,
    /**
     * Started from a page in the Browser tab: requests carry [userAgent] and [referer] and the
     * WebView's cookies for each host. The cookies themselves are not stored.
     */
    @ColumnInfo(defaultValue = "0") val browserSession: Boolean = false,
    val userAgent: String? = null,
    val referer: String? = null,
    @ColumnInfo(defaultValue = "'FILE'") val kind: DownloadKind = DownloadKind.FILE,
    /** A stream: the playlist with the picture (or the whole stream) for the chosen quality. [url] stays the link as entered. */
    val streamVideoUrl: String? = null,
    /** A stream whose sound is a track of its own: that playlist. */
    val streamAudioUrl: String? = null,
    /**
     * Where the unfinished data is written: `<name>.part` in the destination, as a file path or a
     * document URI. Null until the first start.
     */
    val partLocation: String? = null,
    /** This download's own speed cap, bytes per second, under the global one; 0 is none. */
    @ColumnInfo(defaultValue = "0") val speedLimit: Long = 0,
    /** A stream's chosen subtitles: their WebVTT file or playlist, their language, and where they were saved. */
    val subtitleUrl: String? = null,
    val subtitleLanguage: String? = null,
    val subtitlePath: String? = null,
    /** A torrent's info-hash (hex), known from the magnet link or the `.torrent` file. */
    val torrentInfoHash: String? = null,
    /**
     * A torrent's file choices, one character per file in its order: `0` skip, `1` normal, `2`
     * first. Null (or a shorter string) means normal for every file not written.
     */
    val torrentFilePriorities: String? = null,
    /** A torrent fetches its pieces in order. */
    @ColumnInfo(defaultValue = "0") val torrentSequential: Boolean = false,
    /** Each wanted file's first and last pieces come before the rest, so a player can open it sooner. */
    @ColumnInfo(defaultValue = "0") val torrentFirstLast: Boolean = false,
    /** What a torrent has sent to others, over every session (for the sharing ratio). */
    @ColumnInfo(defaultValue = "0") val uploadedBytes: Long = 0,
    /**
     * How long this torrent shares once finished, by [com.tailrace.app.domain.model.SeedGoal]'s
     * name; null: as Settings → Torrents says. "Share" on a finished torrent sets it to ALWAYS.
     */
    val torrentSeedGoal: String? = null,
    /** This torrent's own upload cap in bytes per second (0: none), under the one in Settings. */
    @ColumnInfo(defaultValue = "0") val torrentUploadLimit: Long = 0,
    /** With [browserSession]: started in a private tab, whose cookies are kept apart: which session of private tabs that was. */
    val privateSession: String? = null,
    /**
     * How long it has run in all, in milliseconds, without the time it was paused or waited; null for one
     * from before this was counted.
     */
    val activeMs: Long? = 0,
) {
    /** [torrentFilePriorities] with [changes] (file index to priority) applied. */
    fun withPriorities(changes: Map<Int, FilePriority>): DownloadEntity {
        if (changes.isEmpty()) return this
        val size = maxOf(torrentFilePriorities?.length ?: 0, (changes.keys.maxOrNull() ?: -1) + 1)
        val chars = CharArray(size) { i -> torrentFilePriorities?.getOrNull(i) ?: '1' }
        changes.forEach { (i, p) -> if (i >= 0) chars[i] = p.code }
        return copy(torrentFilePriorities = String(chars))
    }

    /** A file a web page made itself: there is nowhere to fetch it from again. */
    val isPageMade: Boolean get() = kind == DownloadKind.FILE && url.startsWith(PAGE_MADE_LINK)

    /** A torrent that has everything it wanted, whatever it does now: resuming it only shares it. */
    val hasOnlySharingLeft: Boolean
        get() = kind == DownloadKind.TORRENT && completedAt != null && totalBytes != null && downloadedBytes >= totalBytes

    /** The priority of file [index], from [torrentFilePriorities]. */
    fun priorityOf(index: Int): FilePriority = FilePriority.of(torrentFilePriorities?.getOrNull(index))
}

/** How a [FilePriority] is written in [DownloadEntity.torrentFilePriorities]. */
val FilePriority.code: Char
    get() = when (this) {
        FilePriority.SKIP -> '0'
        FilePriority.NORMAL -> '1'
        FilePriority.HIGH -> '2'
        FilePriority.LOW -> '3'
    }

fun FilePriority.Companion.of(code: Char?): FilePriority = when (code) {
    '0' -> FilePriority.SKIP
    '2' -> FilePriority.HIGH
    '3' -> FilePriority.LOW
    else -> FilePriority.NORMAL
}

/** One connection's byte range. [written] only counts bytes already flushed to disk. */
@Entity(
    tableName = "segments",
    primaryKeys = ["downloadId", "idx"],
    foreignKeys = [
        ForeignKey(entity = DownloadEntity::class, parentColumns = ["id"], childColumns = ["downloadId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class SegmentEntity(
    val downloadId: Long,
    val idx: Int,
    val start: Long,
    /** -1 when the total size is unknown (single open-ended segment). */
    val endInclusive: Long,
    val written: Long = 0,
) {
    val length: Long get() = if (endInclusive < 0) -1 else endInclusive - start + 1
    val isComplete: Boolean get() = endInclusive >= 0 && written >= length
}

@Entity(
    tableName = "link_history",
    indices = [Index("downloadId")],
    foreignKeys = [
        ForeignKey(entity = DownloadEntity::class, parentColumns = ["id"], childColumns = ["downloadId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class LinkHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val downloadId: Long,
    val url: String,
    val addedAt: Long,
    val reason: LinkReason,
    val etag: String? = null,
    val size: Long? = null,
)

/** A page the user bookmarked in the Browser tab. One row per address (without its #fragment). */
@Entity(tableName = "bookmarks", indices = [Index("addedAt")])
data class BookmarkEntity(
    @PrimaryKey val url: String,
    val title: String,
    val host: String,
    /** Epoch milliseconds. */
    val addedAt: Long,
    /** The name of the folder it is in; null: in none. A folder is only this name: it is there while a bookmark is in it. */
    val folder: String? = null,
)

/** What the user chose for one site in the Browser tab, by host. */
@Entity(tableName = "site_settings")
data class SiteSettingsEntity(
    @PrimaryKey val host: String,
    /** New windows the site opens are refused. */
    val blockPopups: Boolean = false,
    /** Ad blocking is paused while visiting this site. */
    @ColumnInfo(defaultValue = "0") val allowAds: Boolean = false,
)

/** A page the Browser tab visited. One row per address; visiting it again moves it to the top. */
@Entity(tableName = "history", indices = [Index("lastVisitedAt")])
data class HistoryEntity(
    @PrimaryKey val url: String,
    val title: String,
    val host: String,
    /** Epoch milliseconds. */
    val lastVisitedAt: Long,
)

/** A web server's copy of one of a torrent's files (see [com.tailrace.app.domain.model.WebSeed]). */
@Entity(
    tableName = "web_seeds",
    foreignKeys = [
        ForeignKey(entity = DownloadEntity::class, parentColumns = ["id"], childColumns = ["downloadId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("downloadId")],
)
data class WebSeedEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val downloadId: Long,
    /** Which file of the torrent the link is. */
    val fileIndex: Int,
    val url: String,
    val addedAt: Long,
)
