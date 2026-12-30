package com.tailrace.app.ui.browser

import com.tailrace.app.engine.stream.StreamAddress
import com.tailrace.app.engine.stream.StreamRefusal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * How much an address's source says it is a video, which decides how much checking must prove.
 * In the order they are checked.
 */
enum class Strength {
    /** A `<video>`/`<audio>` element loads it, or names it as its source. */
    STRONG,

    /** A stream's playlist: by its address, its type, its first bytes, a typed `<source>`. */
    PLAYLIST,

    /** The page names it: og:video, JSON-LD, a link, an address in its scripts or its player's settings. */
    MEDIUM,

    /** Only a link on the page to such a file. It may work only once, so it is asked about without fetching any of it. */
    LINKED,

    /** A script fetched it, as a stream player fetches its pieces: a video only if it is big enough. */
    WEAK,
}

/** What the detector asks the [VideoVerifier] to check. */
data class VerifyRequest(val url: String, val referer: String?, val strength: Strength, val maybePlaylist: Boolean)

/** What checking an address found (see [VideoVerifier]). */
sealed interface Verdict {
    /** A stream that can be saved; [hide]: its qualities, tracks and pieces; [qualityOf]: a piece's quality. */
    data class Stream(val hide: Set<String>, val qualityOf: Map<String, String>, val details: VideoDetails) : Verdict

    /** A file: [video] when its type says it is one (or says nothing, and the address does). */
    data class File(val details: VideoDetails, val video: Boolean) : Verdict

    /** Not a video, or a stream that can't be saved: [refusal] says why (its [hide] are still its own). */
    data class NotVideo(val hide: Set<String> = emptySet(), val refusal: StreamRefusal? = null) : Verdict

    /** It couldn't be checked (the network, a refusal): tried again later. */
    data object Failed : Verdict
}

/** Checks an address with the server (the user's session goes along). Never throws but for cancellation. */
fun interface VideoVerifier {
    suspend fun verify(request: VerifyRequest): Verdict
}

/** An offered video and what checking it found. */
data class Found(val video: VideoSource, val details: VideoDetails)

/**
 * Finds the videos a page offers, the way a download tool such as yt-dlp does: every address that
 * may be a video becomes a *candidate*, from wherever it shows up (the page's requests, its
 * `<video>` elements, its metadata, its player's answers), and is *verified* with the server
 * before anything is offered: a playlist is read, a file asked for its type and size.
 *
 * What is offered:
 * - a stream that can be saved (its qualities, tracks and pieces never on their own),
 * - a video file of [MIN_BYTES] or more (one a `<video>` element plays, also of a size the
 *   server won't tell): smaller ones are pieces, previews (a site's hover clips), adverts.
 *
 * What never is: the pieces of a stream. They are its playlist's own addresses, files in the
 * folders its pieces are in, files named like pieces (`init.mp4`, `seg-12.mp4`), files in a numbered
 * series a script fetches (three or more), and anything smaller than a video.
 *
 * Addresses are checked a few at a time and at most [BUDGET] a minute (each check carries the user's
 * cookies); what is over the budget waits its turn rather than being dropped. A file a script
 * fetched is checked after a moment, and not while playlists are being read (it is most likely one
 * of their pieces, and reading them says so). A failed check is tried again a little later, and
 * whenever [retryFailed] is called (the download button). One that takes long makes way for the next,
 * and is given up after a while: the servers of an advert, often slow, never hold up the video under it.
 *
 * Requests are reported from the WebView's network threads: anything here may be called from
 * any thread, and [onChange] is too.
 */
class VideoDetector(
    private val verifier: VideoVerifier? = null,
    private val scope: CoroutineScope? = null,
    /** A steady clock in nanoseconds; tests give their own (their virtual time). */
    private val clock: () -> Long = System::nanoTime,
    /** How long after a failed check it is tried again by itself, each try. */
    private val retryDelaysMs: List<Long> = RETRY_DELAYS_MS,
    /** Addresses are being checked (other than files a script fetched): what is offered may still change. */
    private val onReading: (Boolean) -> Unit = {},
    private val onChange: (List<Found>) -> Unit,
) {
    private enum class State { WAITING, CHECKING, OFFERED, REJECTED, FAILED }

    private class Candidate(
        val key: String,
        var referer: String?,
        var strength: Strength,
        val foundAt: Long,
        var maybePlaylist: Boolean,
        /** The page asked for it (rather than only naming it): its player is on it. */
        var requested: Boolean,
    ) {
        var state = State.WAITING

        /** When the page last asked for it (its player loading it), by the clock; for which video is in the player once it is offered. */
        var requestedAt = if (requested) foundAt else Long.MIN_VALUE
        var notBefore = foundAt
        var tries = 0
        var details: VideoDetails? = null
        var stream = false

        /** Offered, and only being checked again: it stays on offer meanwhile. */
        var again = false

        /** What the user sees. */
        val shown: Boolean get() = state == State.OFFERED || (again && (state == State.WAITING || state == State.CHECKING))

        /** The check said it is a video, whatever its size. */
        var video = false

        /** A video, but one that can't be saved: why. */
        var refusal: StreamRefusal? = null

        /** When the page last asked for it or for one of its own addresses. */
        var usedAt = requestedAt

        /** The size, when known (an answer the page got, a check): what a later, stronger source is held to. */
        var bytes: Long? = null
    }

    private val lock = Any()

    /** By [keyOf], in the order found. */
    private val candidates = LinkedHashMap<String, Candidate>()

    /** Addresses that belong to a stream (its qualities, tracks, pieces), with the stream and when that was learned. */
    private class Owner(val stream: String, val at: Long)
    private val owned = HashMap<String, Owner>()

    /** A stream's piece (or quality playlist) to the quality it belongs to. */
    private val qualityOf = HashMap<String, String>()

    /** Folders a stream's pieces are in (more files a script fetches there are pieces too), with when learned. */
    private val pieceFolders = HashMap<String, Long>()

    /** Numbered series of files a script fetched ("folder/seg-#.mp4" to the files): three or more are pieces. */
    private val series = HashMap<String, MutableSet<String>>()
    private val pieceSeries = HashSet<String>()

    /** When each check running now started; of them, how many are playlists being read. */
    private val running = ArrayList<Long>()
    private var playlistsChecking = 0

    /** When the checks of the last minute started, for [BUDGET]. */
    private val started = ArrayDeque<Long>()

    private var reading = false

    /** Since when there has been something to check, without a break. */
    private var pendingSince: Long? = null
    private var lastOffers: List<Found> = emptyList()
    private var wake: Job? = null
    private var wakeAt = Long.MAX_VALUE

    /** What was found before this belongs to a page that has been left. */
    private var cutoff = Long.MIN_VALUE

    /** When the page about to start was asked for (its main-frame request), if it has not started yet. */
    private var mainFrameAt: Long? = null

    /** The offered video the page asked for last, itself or through one of its own addresses: the one in its player. */
    private var active: String? = null
    private var activeAt = Long.MIN_VALUE

    /** When the page took another address without loading anew (see [moved]). */
    private var movedAt: Long? = null

    /** Streams taken off the list as the page seemed to have moved on: one it goes on playing comes back. */
    private val left = LinkedHashMap<String, Candidate>()

    /** The one in the player then. */
    private var activeAtMove: String? = null

    /** What the page's last scan found in its `<video>`s, and when. */
    private var inPage: Set<String> = emptySet()
    private var scannedAt = Long.MIN_VALUE

    /** Offered stream to the playlist of the quality the page asked for last, and when. */
    private val activeVariant = HashMap<String, String>()
    private val activeVariantAt = HashMap<String, Long>()

    // ---- The page ----

    /**
     * A page is being asked for (its main-frame request, on a network thread). Its own requests follow
     * at once on that thread, while the WebView says the page started a little later: what is found
     * from now on belongs to the new page.
     */
    fun mainFrameRequested() {
        synchronized(lock) { mainFrameAt = clock() }
    }

    /** A new page: nothing found yet, except what its own requests found after its main-frame request. */
    fun reset() = reset(keepNewPage = true)

    /** No page any more (the site closed, its renderer gone): nothing is kept. */
    fun clear() = reset(keepNewPage = false)

    private fun reset(keepNewPage: Boolean) = change {
        val now = clock()
        val requested = mainFrameAt?.takeIf { keepNewPage && now - it in 0..PENDING_NS }
        mainFrameAt = null
        movedAt = null
        pendingSince = null
        left.clear()
        least = MIN_BYTES
        cutoff = requested ?: if (keepNewPage) now else now + 1
        candidates.values.removeAll { it.foundAt < cutoff }
        owned.values.removeAll { it.at < cutoff }
        qualityOf.keys.retainAll(owned.keys)
        pieceFolders.values.removeAll { it < cutoff }
        series.values.forEach { keys -> keys.retainAll(candidates.keys) }
        series.values.removeAll { it.isEmpty() }
        pieceSeries.retainAll(series.keys)
        activeVariant.keys.retainAll(candidates.keys)
        activeVariantAt.keys.retainAll(candidates.keys)
        if (active !in candidates) {
            active = null
            activeAt = Long.MIN_VALUE
        }
    }

    /**
     * The page took another address without loading anew, as sites do that move from video to video
     * in place. The videos found before stay until the new address has one of its own (the page may only
     * have noted how far one has played), then those the page no longer shows or asks for go.
     */
    fun moved() = change {
        movedAt = clock()
        activeAtMove = active
    }

    /** Called inside [change]: see [moved]. */
    private fun leaveOld() {
        val at = movedAt ?: return
        // What the page shows now is known once it has been looked at since.
        if (scannedAt < at) return
        val offered = candidates.values.filter { it.shown }
        val another = active != activeAtMove && activeAt >= at && offered.any { it.key == active }
        if (!another && offered.none { it.foundAt >= at && (it.requested || it.strength == Strength.STRONG) }) return
        val old = candidates.values.filter { it.state != State.REJECTED && it.state != State.CHECKING && it.foundAt < at && it.usedAt < at && it.key != active && it.key !in inPage }
        for (c in old) {
            candidates.remove(c.key)
            // What came instead may only be an advert before it.
            if (c.stream && c.state == State.OFFERED && left.size < MAX_OFFERED) left[c.key] = c
        }
    }

    // ---- Where candidates come from ----

    /**
     * A request the page made; [referer] is the frame that made it (the page when unknown).
     * [mediaLoad]: a `<video>` or `<audio>` element loading it (see [VideoSources.isMediaLoad]).
     */
    fun fromRequest(url: String, referer: String?, mediaLoad: Boolean = false) {
        touch(url)
        when {
            StreamAddress.mightBeStream(url) -> offer(url, referer, Strength.PLAYLIST, requested = true)
            mediaLoad && VideoSources.isSavableMediaUrl(url) -> offer(url, referer, Strength.STRONG, requested = true)
            VideoSources.isVideoFileUrl(url) -> offer(url, referer, Strength.WEAK, requested = true)
        }
    }

    /** What the page's scan found at [pageUrl] (see [VideoSources.SCAN_SCRIPT]). */
    fun fromScan(scan: VideoSources.PageScan, pageUrl: String?) {
        synchronized(lock) {
            scannedAt = clock()
            inPage = (scan.urls + scan.streams).mapNotNullTo(HashSet(), ::keyOf)
            // Gone on in place to somewhere without a video: the one that couldn't be saved is behind.
            val at = movedAt
            if (at != null && scan.videoCount == 0 && activeAt < at && candidates[active]?.refusal != null) active = null
        }
        for (url in scan.urls) {
            when {
                url.toHttpUrlOrNull() == null -> continue
                StreamAddress.mightBeStream(url) -> offer(url, pageUrl, Strength.PLAYLIST, requested = false)
                VideoSources.isSavableMediaUrl(url) -> offer(url, pageUrl, Strength.STRONG, requested = false)
            }
        }
        for (url in scan.streams) offer(url, pageUrl, Strength.PLAYLIST, requested = false, playlist = true)
        for (url in scan.named) {
            when {
                StreamAddress.mightBeStream(url) -> offer(url, pageUrl, Strength.PLAYLIST, requested = false)
                VideoSources.isSavableMediaUrl(url) -> offer(url, pageUrl, Strength.MEDIUM, requested = false)
            }
        }
        for (url in scan.linked) {
            when {
                StreamAddress.mightBeStream(url) -> offer(url, pageUrl, Strength.PLAYLIST, requested = false)
                VideoSources.isSavableMediaUrl(url) -> offer(url, pageUrl, Strength.LINKED, requested = false)
            }
        }
        if (synchronized(lock) { movedAt != null }) change {}
    }

    /** What the page's own script hook saw (see [StreamHook]): an answer the page got, or an address in one. */
    fun fromPage(report: PageReport) {
        val referer = report.page
        when (report.kind) {
            PageReport.Kind.MANIFEST -> {
                touch(report.url)
                offer(report.url, referer, Strength.PLAYLIST, requested = true, playlist = true)
            }
            PageReport.Kind.MEDIA -> {
                touch(report.url)
                // A video answer (a sound track's pieces, a `.ts` piece, are never a video of their own).
                val video = report.type?.startsWith("video/") == true || VideoSources.isVideoFileUrl(report.url)
                if (!video || VideoSources.isPieceType(report.url)) return
                val whole = report.status in 200..299 && report.status != PARTIAL && !report.ranged
                val bytes = report.length?.takeIf { whole && it >= 0 }
                offer(report.url, referer, Strength.WEAK, requested = true, bytes = bytes)
            }
            PageReport.Kind.LINK -> when {
                StreamAddress.mightBeStream(report.url) -> offer(report.url, referer, Strength.PLAYLIST, requested = false)
                VideoSources.isSavableMediaUrl(report.url) -> offer(report.url, referer, Strength.MEDIUM, requested = false)
            }
            // A video file plays from its own address; for one a script feeds, its requests tell which it is.
            PageReport.Kind.PLAYING -> touch(report.url)
            // Not videos: the tab's own (see BrowserTab.reported).
            PageReport.Kind.TEXT, PageReport.Kind.FORM, PageReport.Kind.WINDOW -> Unit
        }
    }

    /**
     * The page's videos are looked at again (the download button): what couldn't be checked is
     * checked again now, whatever earlier tries said.
     */
    fun retryFailed() {
        change {
            val now = clock()
            for (c in candidates.values) {
                if (c.state == State.FAILED || (c.state == State.OFFERED && c.details?.failed == true)) {
                    c.again = c.state == State.OFFERED
                    c.state = State.WAITING
                    c.notBefore = now
                    c.tries = 0
                }
            }
            // The user asked: shown again, however long it went on before.
            pendingSince = null
        }
        pump()
    }

    /**
     * The user asked for the page's videos and there were none: short ones a `<video>` plays count too,
     * on this page (they are left out at first, as most are previews and adverts).
     */
    fun includeSmall() {
        change {
            if (candidates.values.any { it.shown }) return@change
            least = SMALL_BYTES
            for (c in candidates.values) {
                val bytes = c.bytes ?: continue
                if (c.state != State.REJECTED || c.strength != Strength.STRONG || c.key in owned || bytes !in SMALL_BYTES until MIN_BYTES) continue
                if (c.details == null) {
                    c.state = State.WAITING
                    c.notBefore = clock()
                } else if (c.video) {
                    c.state = State.OFFERED
                }
            }
        }
        pump()
    }

    /** Whether the page has no more than a link to [url] (see [Strength.LINKED]). */
    fun isOnlyLinked(url: String): Boolean = synchronized(lock) { candidates[keyOf(url)]?.strength == Strength.LINKED }

    /** What a `<video>`'s file has to weigh to be one to offer. */
    @Volatile
    var least = MIN_BYTES
        private set

    /** Checking [url] again showed it is too small to be a video: it isn't offered, now or later on this page. */
    fun notAVideo(url: String) = change {
        val c = candidates[keyOf(url) ?: return@change] ?: return@change
        if (!c.stream) c.state = State.REJECTED
    }

    /** Whether addresses are being checked now (see [onReading]). */
    fun isReading(): Boolean = synchronized(lock) { reading }

    // ---- Which video is in the page's player ----

    /** Which offered video is in the player, as the page's requests tell, the quality a stream's player last asked for, and when. */
    data class Activity(
        val active: String?,
        val variants: Map<String, String>,
        val variantsAt: Map<String, Long> = emptyMap(),
        /** The one in the player can't be saved: why. Then [active] is null. */
        val refusal: StreamRefusal? = null,
    )

    fun activity(): Activity = synchronized(lock) {
        val one = active?.let { candidates[it] }
        Activity(active?.takeIf { one?.shown == true }, HashMap(activeVariant), HashMap(activeVariantAt), one?.refusal)
    }

    /** What couldn't be saved is checked again, now: a live broadcast may be over. */
    fun retryRefused() {
        change {
            for (c in candidates.values) {
                if (c.refusal == null) continue
                c.refusal = null
                c.state = State.WAITING
                c.notBefore = clock()
                c.tries = 0
            }
        }
        pump()
    }

    /** Every address found on this page, offered or not, the newest first. */
    fun addresses(): List<String> = synchronized(lock) { candidates.keys.reversed() }

    /** The detector's clock, for comparing with [Activity.variantsAt]. */
    fun now(): Long = clock()

    /** The page asked for [url]: when it is an offered video or one of its own addresses, that video is the one in the player. */
    private fun touch(url: String) {
        val key = keyOf(url) ?: return
        val back = synchronized(lock) {
            // A candidate not offered yet keeps it for when it is; a piece of nothing offered says nothing.
            val own = candidates[key]
            if (own != null && !own.shown && own.refusal == null && key !in owned) {
                own.requestedAt = clock()
                own.usedAt = own.requestedAt
                return
            }
            val owner = if (own != null && key !in owned) key else owned[key]?.stream ?: return
            val back = if (owner in candidates) null else left.remove(owner)
            if (back != null) candidates[owner] = back
            active = owner
            activeAt = clock()
            candidates[owner]?.usedAt = activeAt
            val quality = qualityOf[key] ?: key.takeIf { owner != key && StreamAddress.isStream(it) }
            if (quality != null && owner != key) {
                activeVariant[owner] = quality
                activeVariantAt[owner] = activeAt
            }
            back != null
        }
        if (back) change {}
    }

    // ---- Candidates ----

    private fun offer(
        url: String,
        referer: String?,
        strength: Strength,
        requested: Boolean,
        playlist: Boolean = false,
        bytes: Long? = null,
    ) {
        val key = keyOf(url) ?: return
        change {
            val now = clock()
            val existing = candidates[key]
            if (existing != null) {
                if (requested) {
                    existing.requested = true
                    if (existing.state != State.OFFERED) existing.requestedAt = now
                }
                if (playlist && !existing.maybePlaylist && existing.state != State.CHECKING) {
                    // Its answer turned out to be a playlist: read again as one.
                    existing.maybePlaylist = true
                    existing.strength = Strength.PLAYLIST
                    existing.again = existing.state == State.OFFERED
                    existing.state = State.WAITING
                    existing.notBefore = now
                } else if (strength < existing.strength) {
                    upgrade(existing, strength, now)
                }
                if (bytes != null && existing.bytes == null) {
                    existing.bytes = bytes
                    if (existing.strength == Strength.WEAK && existing.state == State.WAITING && bytes < MIN_BYTES) existing.state = State.REJECTED
                }
                return@change
            }
            if (candidates.size >= MAX_CANDIDATES) evict()
            val c = Candidate(key, referer, strength, now, playlist || strength == Strength.PLAYLIST, requested)
            c.bytes = bytes
            left.remove(key)
            candidates[key] = c
            judgeBeforeChecking(c, now)
        }
        pump()
    }

    /** Called inside [change]: [c], which a `<video>` element plays, couldn't be checked. */
    private fun offerUnchecked(c: Candidate) {
        if (c.details == null) c.details = VideoDetails(failed = true)
        c.state = State.OFFERED
    }

    /** A stronger source for a candidate already known: held to that source's rule now. */
    private fun upgrade(c: Candidate, strength: Strength, now: Long) {
        c.strength = strength
        when (c.state) {
            State.WAITING -> c.notBefore = minOf(c.notBefore, now)
            State.FAILED -> if (strength == Strength.STRONG) offerUnchecked(c)
            State.REJECTED -> {
                // Rejected as a piece or as too small for what a script fetched: a `<video>` playing
                // it, or the page naming it, says otherwise, unless a stream owns it.
                if (c.key !in owned) {
                    val bytes = c.bytes
                    if (bytes == null) {
                        c.state = State.WAITING
                        c.notBefore = now
                    } else if (bytes >= (if (strength == Strength.STRONG) least else MIN_BYTES) && c.details != null) {
                        c.state = State.OFFERED
                    }
                }
            }
            else -> Unit
        }
    }

    /** Called inside [change]: what can be said of a new candidate without asking the server. */
    private fun judgeBeforeChecking(c: Candidate, now: Long) {
        if (c.key in owned) {
            c.state = State.REJECTED
            return
        }
        if (c.strength == Strength.WEAK) {
            val known = c.bytes
            when {
                known != null && known < MIN_BYTES -> c.state = State.REJECTED
                folderOf(c.key) in pieceFolders -> c.state = State.REJECTED
                VideoSources.looksLikePiece(c.key) -> c.state = State.REJECTED
                else -> c.notBefore = now + WEAK_DELAY_NS
            }
            seriesOf(c.key)?.let { s ->
                val members = series.getOrPut(s) { HashSet() }
                if (members.size < MAX_SERIES) members += c.key
                if (members.size >= SERIES_PIECES) markSeries(s)
            }
        }
    }

    /** Called inside [change]: a numbered series a script fetched is a stream's pieces; none of it is offered. */
    private fun markSeries(s: String) {
        pieceSeries += s
        for (key in series[s].orEmpty()) {
            val c = candidates[key] ?: continue
            if (c.strength == Strength.WEAK && c.state != State.CHECKING) c.state = State.REJECTED
        }
    }

    /** Called inside [change]: room for one more, the least useful one going (never one offered or being checked). */
    private fun evict() {
        val victim = candidates.values.firstOrNull { it.state == State.REJECTED }
            ?: candidates.values.firstOrNull { it.state == State.WAITING && it.strength == Strength.WEAK }
            ?: candidates.values.firstOrNull { !it.shown && (it.state == State.FAILED || it.state == State.WAITING) }
            ?: return
        candidates.remove(victim.key)
    }

    // ---- Checking ----

    /** Starts the checks that may start now, and wakes itself for the next one that will be able to. */
    private fun pump() {
        val verifier = verifier ?: return
        val scope = scope ?: return
        val toStart = ArrayList<Started>()
        var nextAt = Long.MAX_VALUE
        synchronized(lock) {
            val now = clock()
            while (started.isNotEmpty() && now - started.first() > MINUTE_NS) started.removeFirst()
            val waiting = candidates.values.filter { it.state == State.WAITING }
                .sortedWith(compareBy<Candidate> { it.strength }.thenBy { it.tries }.thenBy { it.foundAt })
            for (c in waiting) {
                val readyAt = readyAt(c)
                if (readyAt > now) {
                    nextAt = minOf(nextAt, readyAt)
                    continue
                }
                // Those that take long don't count: an advert's slow server would keep the video waiting.
                val quick = running.filter { now - it < SLOW_NS }
                if (running.size >= MAX_RUNNING) break
                if (quick.size >= MAX_CHECKING) {
                    nextAt = minOf(nextAt, quick.min() + SLOW_NS)
                    break
                }
                if (started.size >= BUDGET) {
                    nextAt = minOf(nextAt, started.first() + MINUTE_NS + 1)
                    break
                }
                c.state = State.CHECKING
                running += now
                if (c.maybePlaylist) playlistsChecking++
                started.addLast(now)
                toStart += Started(c, now)
            }
            updateReading()
            // Woken to say that it has been long enough.
            if (reading) pendingSince?.let { nextAt = minOf(nextAt, it + READING_NS) }
            if (nextAt != Long.MAX_VALUE && (wake?.isActive != true || nextAt < wakeAt)) {
                wake?.cancel()
                wakeAt = nextAt
                val delayMs = ((nextAt - now) / 1_000_000L).coerceAtLeast(1)
                wake = scope.launch {
                    delay(delayMs)
                    synchronized(lock) { wakeAt = Long.MAX_VALUE }
                    pump()
                }
            }
        }
        for ((c, at) in toStart) {
            val request = VerifyRequest(c.key, c.referer, c.strength, c.maybePlaylist)
            scope.launch {
                val verdict = try {
                    withTimeoutOrNull(CHECK_MS) { verifier.verify(request) } ?: Verdict.Failed
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A page decides what is checked here: anything going wrong means "not now".
                    Verdict.Failed
                }
                change { settle(c, at, request, verdict) }
                pump()
            }
        }
    }

    /** [candidate] is checked since [at]. */
    private data class Started(val candidate: Candidate, val at: Long)

    /** When [c] may be checked: a file a script fetched waits a moment, and for the playlists being read. */
    private fun readyAt(c: Candidate): Long {
        if (c.strength != Strength.WEAK) return c.notBefore
        if (playlistsChecking > 0) return maxOf(c.notBefore, c.foundAt + HOLD_NS)
        return c.notBefore
    }

    /** Called inside [change]: what checking [c], since [startedAt], found. */
    private fun settle(c: Candidate, startedAt: Long, request: VerifyRequest, verdict: Verdict) {
        running.remove(startedAt)
        if (request.maybePlaylist) playlistsChecking--
        // Gone meanwhile (a new page), or found again as something else.
        if (candidates[c.key] !== c || c.state != State.CHECKING) return
        val now = clock()
        when (verdict) {
            Verdict.Failed -> {
                if (c.tries < retryDelaysMs.size) {
                    c.state = State.WAITING
                    c.notBefore = now + retryDelaysMs[c.tries] * 1_000_000L
                    c.tries++
                } else {
                    c.state = State.FAILED
                }
                // What a `<video>` element plays is offered even unchecked, once no try is left (it may be checked when chosen).
                if (c.state == State.FAILED && c.strength == Strength.STRONG) offerUnchecked(c)
            }
            is Verdict.NotVideo -> {
                own(verdict.hide, emptyMap(), c.key, now, pieces = false)
                c.state = State.REJECTED
                // One of another stream's playlists says nothing of its own.
                c.refusal = verdict.refusal.takeIf { c.key !in owned }
            }
            is Verdict.Stream -> {
                own(verdict.hide, verdict.qualityOf, c.key, now, pieces = true)
                c.stream = true
                c.details = verdict.details
                c.bytes = verdict.details.sizeBytes
                c.state = if (c.key in owned) State.REJECTED else State.OFFERED
            }
            is Verdict.File -> {
                val bytes = verdict.details.sizeBytes
                c.bytes = bytes
                c.details = verdict.details
                c.video = verdict.video
                val big = if (bytes == null) c.strength != Strength.WEAK else bytes >= if (c.strength == Strength.STRONG) least else MIN_BYTES
                val piece = c.strength == Strength.WEAK && seriesOf(c.key) in pieceSeries
                c.state = if (verdict.video && big && !piece && c.key !in owned) State.OFFERED else State.REJECTED
            }
        }
        if (c.state != State.WAITING) c.again = false
        // Asked for by the page since what it asked for last: the one in its player.
        if ((c.state == State.OFFERED || c.refusal != null) && c.requestedAt != Long.MIN_VALUE && c.requestedAt >= activeAt) {
            active = c.key
            activeAt = c.requestedAt
        }
    }

    /** Called inside [change]: [hide] belong to [stream]; any of them found on their own goes. */
    private fun own(hide: Set<String>, qualities: Map<String, String>, stream: String, now: Long, pieces: Boolean) {
        for (url in hide) {
            if (owned.size >= MAX_OWNED) break
            val key = keyOf(url) ?: continue
            if (key == stream) continue
            owned[key] = Owner(stream, now)
            qualities[url]?.let { qualityOf[key] = keyOf(it) ?: it }
            if (pieces && !StreamAddress.mightBeStream(key) && pieceFolders.size < MAX_PIECE_FOLDERS) {
                folderOf(key)?.let { pieceFolders.putIfAbsent(it, now) }
            }
            candidates[key]?.let { other ->
                if (other.state != State.CHECKING) other.state = State.REJECTED
            }
        }
        // Files a script fetched from the folders its pieces are in.
        if (pieces) {
            for (other in candidates.values) {
                if (other.strength == Strength.WEAK && other.state != State.CHECKING && folderOf(other.key) in pieceFolders) {
                    other.state = State.REJECTED
                }
            }
        }
    }

    /**
     * Called inside the lock. An advert can go on naming new addresses for as long as it plays: after
     * [READING_NS] without a break nothing is said to be read any more, though it goes on.
     */
    private fun updateReading() {
        val pending = candidates.values.any { it.strength != Strength.WEAK && (it.state == State.WAITING || it.state == State.CHECKING) }
        val since = if (pending) pendingSince ?: clock() else null
        pendingSince = since
        val now = since != null && clock() - since < READING_NS
        if (now != reading) {
            reading = now
            onReading(now)
        }
    }

    /** Runs [block] under the lock, then reports the offered videos if they changed. */
    private fun change(block: () -> Unit) {
        synchronized(lock) {
            block()
            leaveOld()
            updateReading()
            val offered = candidates.values.filter { it.shown }
            // Never too many: the biggest.
            val kept = if (offered.size <= MAX_OFFERED) offered else offered.sortedByDescending { it.bytes ?: -1 }.take(MAX_OFFERED).toSet().let { keep -> offered.filter { it in keep } }
            val now = kept.map { Found(VideoSource(it.key, it.referer, it.stream), it.details ?: VideoDetails()) }
            if (now == lastOffers) return
            lastOffers = now
            // Handed over under the lock: changes come from WebView threads and the checks at
            // once, and a list delivered after it released the lock could arrive after a newer
            // one, leaving the tab on an old list that nothing corrects ([lastOffers] is the
            // newest). So [onChange] must not wait on anything that is held while calling in here.
            onChange(now)
        }
    }

    companion object {
        /** A video is at least this big; anything smaller is a piece, a preview, an advert, an icon. */
        const val MIN_BYTES = 1024L * 1024

        /** ...and at least this big when the user looks again for one (see [includeSmall]). */
        const val SMALL_BYTES = 48L * 1024

        val RETRY_DELAYS_MS = listOf(2_000L, 6_000L)
        const val MAX_CHECKING = 4

        /** ...and with those that take longer than [SLOW_NS]. */
        const val MAX_RUNNING = 16
        const val SLOW_NS = 5_000_000_000L

        /** A check that has said nothing by now failed. */
        const val CHECK_MS = 60_000L

        /** How long, without a break, addresses are said to be read (see [onReading]). */
        const val READING_NS = 10_000_000_000L
        const val BUDGET = 60
        const val MAX_CANDIDATES = 300
        const val MAX_OFFERED = 30
        const val MAX_OWNED = 50_000
        const val MAX_PIECE_FOLDERS = 64
        const val MAX_SERIES = 8
        const val SERIES_PIECES = 3
        private const val PARTIAL = 206
        private const val MINUTE_NS = 60_000_000_000L

        /** A file a script fetched waits this long, for its stream's playlist to own it. */
        const val WEAK_DELAY_NS = 1_500_000_000L

        /** ...and at most this long for playlists being read. */
        const val HOLD_NS = 15_000_000_000L

        /** A main-frame request older than this did not lead to the page now starting (it was a download, say). */
        const val PENDING_NS = 10_000_000_000L

        private val rangeParameters = setOf("bytestart", "byteend")
        private val RANGE_VALUE_REGEX = Regex("\\d+-\\d*")
        private val DIGITS_REGEX = Regex("\\d+")

        /**
         * One address per file: no fragment, and no byte-range parameters (`range=0-1023`,
         * `bytestart=`/`byteend=`): a player asking for a file in parts asks for the same file.
         */
        fun keyOf(url: String): String? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            val b = parsed.newBuilder().fragment(null)
            for (name in parsed.queryParameterNames) {
                val lower = name.lowercase()
                if (lower in rangeParameters || (lower == "range" && parsed.queryParameter(name)?.matches(RANGE_VALUE_REGEX) == true)) {
                    b.removeAllQueryParameters(name)
                }
            }
            return b.build().toString()
        }

        /** The folder an address is in: scheme, host, port and path up to its name; null when it has none. */
        fun folderOf(url: String): String? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            val path = parsed.encodedPath
            if (path.endsWith('/')) return null
            return "${parsed.scheme}://${parsed.host}:${parsed.port}${path.substringBeforeLast('/')}/"
        }

        /** "folder/seg-#.mp4" for a numbered name; null for a name without a number. */
        fun seriesOf(url: String): String? {
            val folder = folderOf(url) ?: return null
            val name = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull().orEmpty()
            val base = name.substringBeforeLast('.')
            if (!base.any(Char::isDigit)) return null
            return folder + base.replace(DIGITS_REGEX, "#") + name.removePrefix(base)
        }
    }
}
