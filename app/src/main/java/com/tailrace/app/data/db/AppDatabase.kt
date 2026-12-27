package com.tailrace.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabase.Callback
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DownloadEntity::class, SegmentEntity::class, LinkHistoryEntity::class, HistoryEntity::class, BookmarkEntity::class, SiteSettingsEntity::class, WebSeedEntity::class],
    version = 13,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    abstract fun historyDao(): HistoryDao

    abstract fun bookmarkDao(): BookmarkDao
}

/** The Browser tab: the session a page's download was started with, and the pages visited. */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN browserSession INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN userAgent TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN referer TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS history (url TEXT NOT NULL, title TEXT NOT NULL, host TEXT NOT NULL, " +
                "lastVisitedAt INTEGER NOT NULL, PRIMARY KEY(url))",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_history_lastVisitedAt ON history (lastVisitedAt)")
    }
}

/** Streaming downloads: what kind of download it is, and which playlists of the stream it fetches. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN kind TEXT NOT NULL DEFAULT 'FILE'")
        db.execSQL("ALTER TABLE downloads ADD COLUMN streamVideoUrl TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN streamAudioUrl TEXT")
    }
}

/** Downloads are written in place: where each one's part file is. */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN partLocation TEXT")
    }
}

/** A speed limit of its own for each download (0: none). */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN speedLimit INTEGER NOT NULL DEFAULT 0")
    }
}

/** The Browser tab's bookmarks, and what the user chose per site (pop-up windows). */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks (url TEXT NOT NULL, title TEXT NOT NULL, host TEXT NOT NULL, addedAt INTEGER NOT NULL, PRIMARY KEY(url))")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_addedAt ON bookmarks (addedAt)")
        db.execSQL("CREATE TABLE IF NOT EXISTS site_settings (host TEXT NOT NULL, blockPopups INTEGER NOT NULL, PRIMARY KEY(host))")
    }
}

/** A stream's subtitles, saved beside the video. */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN subtitleUrl TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN subtitleLanguage TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN subtitlePath TEXT")
    }
}

/** Torrents: the info-hash, file choices, order, and what was sent to others. */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN torrentInfoHash TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN torrentFilePriorities TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN torrentSequential INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN torrentFirstLast INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN uploadedBytes INTEGER NOT NULL DEFAULT 0")
    }
}

/** Web sources for single files of a torrent. */
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `web_seeds` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `downloadId` INTEGER NOT NULL, " +
                "`fileIndex` INTEGER NOT NULL, `url` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`downloadId`) REFERENCES `downloads`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_web_seeds_downloadId` ON `web_seeds` (`downloadId`)")
    }
}

/** A torrent's own sharing goal and upload cap. */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN torrentSeedGoal TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN torrentUploadLimit INTEGER NOT NULL DEFAULT 0")
    }
}

/** Per-site ad-block exception. */
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE site_settings ADD COLUMN allowAds INTEGER NOT NULL DEFAULT 0")
    }
}

/** Folders for bookmarks, and downloads from private tabs. */
val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE bookmarks ADD COLUMN folder TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN privateSession TEXT")
    }
}

/** How long each download ran, for its average speed. */
val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN activeMs INTEGER")
    }
}

/**
 * Earlier versions saved a failed download as RETRYING while an in-memory timer counted down.
 * That state is gone (a failed connection is retried silently, then fails); a row saved that way
 * goes back in the queue, before anything reads it by name.
 */
val RetryingRowsCallback = object : Callback() {
    override fun onOpen(db: SupportSQLiteDatabase) {
        db.execSQL("UPDATE downloads SET status = 'QUEUED' WHERE status = 'RETRYING'")
    }
}
