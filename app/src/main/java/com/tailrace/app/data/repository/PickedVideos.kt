package com.tailrace.app.data.repository

import com.tailrace.app.domain.model.BrowserSession
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One address a video picked in the Browser can be had from. [outcome]: what the Browser's check of
 * it found, null when it didn't work. [label], [height], [frameRate], [codec]: its quality and how
 * it is encoded, for a file, when known.
 */
data class KnownSource(
    val url: String,
    /** How the page asks for it (its referrer, whether it is a stream). */
    val session: BrowserSession,
    val outcome: ProbeOutcome?,
    val label: String? = null,
    val height: Int? = null,
    val frameRate: Double? = null,
    val codec: String? = null,
)

/** The video picked in the Browser, with all that is known of it already. */
data class PickedVideo(
    val sources: List<KnownSource>,
    /** The one of [sources] the page's player is on; null when none is, or it hasn't played. */
    val playing: String? = null,
    /** How many other videos its page has. */
    val others: Int = 0,
    /** Asks the page for one of [sources] again, whose link has run out: with its new link, null when there is none. */
    val relook: suspend (KnownSource) -> KnownSource? = { null },
)

/**
 * Hands the video picked in the Browser to the New download sheet with what the Browser found out,
 * so the sheet can show it at once instead of asking the server again first. Only the last one, and
 * only in memory: once the process is gone the sheet checks the link itself.
 */
@Singleton
class PickedVideos @Inject constructor() {
    private var last: Pair<String, PickedVideo>? = null

    @Synchronized
    fun put(link: String, video: PickedVideo) {
        last = link to video
    }

    @Synchronized
    fun of(link: String): PickedVideo? = last?.takeIf { it.first == link }?.second

    /** The private tabs are closed: one of theirs isn't known any more, nor is its tab held by it. */
    @Synchronized
    fun forgetPrivate() {
        if (last?.second?.sources?.any { it.session.privateSession != null } == true) last = null
    }

    /** The sheet is closed. */
    @Synchronized
    fun forget() {
        last = null
    }
}
