package com.tailrace.app.domain.model

enum class DownloadStatus {
    SCHEDULED,
    QUEUED,
    CONNECTING,
    DOWNLOADING,
    PAUSED,
    WAITING_FOR_NETWORK,

    /** "Only while charging" is on and the phone isn't charging. */
    WAITING_FOR_CHARGER,

    /** The battery is below the level set in Settings, and the phone isn't charging. */
    WAITING_FOR_BATTERY,

    /** "Only at certain hours" is on and it isn't one of them now. */
    WAITING_FOR_HOURS,

    /** A torrent, with "Only over VPN" on and no VPN connected. */
    WAITING_FOR_VPN,

    /** A torrent with every wanted piece, still uploading to others (Settings → Torrents → Share). */
    SEEDING,

    /** A stream's parts are all here and are being joined into one video file: no more data is moving. */
    PROCESSING,
    VERIFYING,
    PUBLISHING,
    COMPLETED,
    FAILED,
    QUARANTINED;

    /** Moving bytes or about to: counts toward "active" and the hero card. */
    val isTransferring: Boolean
        get() = this == CONNECTING || this == DOWNLOADING || this == PROCESSING || this == VERIFYING || this == PUBLISHING

    val isWaiting: Boolean get() = this == QUEUED || this == SCHEDULED

    /** Ready to go on, held back by something outside the app: the network, the charger, the battery, the time of day. */
    val isWaitingForCondition: Boolean
        get() = this == WAITING_FOR_NETWORK || this == WAITING_FOR_CHARGER || this == WAITING_FOR_BATTERY ||
            this == WAITING_FOR_HOURS || this == WAITING_FOR_VPN

    /**
     * What "Pause" on several downloads stops: running, or about to. Not a scheduled one (it would
     * lose its time) or one that is only being joined, checked or saved.
     */
    val canPause: Boolean get() = this == QUEUED || this == CONNECTING || this == DOWNLOADING || isWaitingForCondition

    val isFinished: Boolean get() = this == COMPLETED

    val isProblem: Boolean get() = this == FAILED || this == QUARANTINED

    /**
     * The transfer is still going or could go on, so Cancel makes sense. Not once the file is
     * being put together, checked or saved, and never for a finished one (a sharing torrent is one):
     * cancelling would delete the file.
     */
    val canCancel: Boolean
        get() = this != COMPLETED && this != QUARANTINED && this != PROCESSING && this != VERIFYING && this != PUBLISHING && this != SEEDING

    /** States where "Change link" is offered (never for a torrent: see [Download.canChangeLink]). */
    val canChangeLink: Boolean
        get() = this == DOWNLOADING || this == PAUSED || isWaitingForCondition || this == FAILED
}

/** Why a download failed. The UI maps each to a short human-readable reason. */
enum class DownloadError {
    CONNECTION_LOST,
    LINK_EXPIRED,
    NOT_FOUND,
    SERVER_ERROR,
    FILE_CHANGED,
    STORAGE_FULL,
    /** The finished file couldn't be saved to the chosen folder. */
    SAVE_FAILED,

    /** A torrent's folder Tailrace wrote in with All files access, taken back since. */
    FOLDER_NOT_ALLOWED,
    HASH_MISMATCH,

    /** A live stream: it has no end to download. */
    STREAM_LIVE,

    /** A stream only a licensed player can open. */
    STREAM_PROTECTED,

    /** A stream that can't be saved as a file (unsupported format or codec). */
    STREAM_UNSUPPORTED,

    /** Not a torrent libtorrent can read: a broken `.torrent` file or magnet link. */
    TORRENT_INVALID,

    /** No peer sent the file list of a magnet link in time. */
    TORRENT_NO_METADATA,
    UNKNOWN,
}
