package com.tailrace.app.ui.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.webkit.WebView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.tailrace.app.data.repository.KnownSource
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.PickedVideo
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.data.network.PageReader
import com.tailrace.app.engine.http.VideoHeader
import com.tailrace.app.engine.http.KeptPageData
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.engine.stream.StreamRefusal
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.stream.StreamLoader
import com.tailrace.app.engine.stream.StreamLook
import com.tailrace.app.engine.stream.StreamProbe
import com.tailrace.app.data.repository.isWebPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** What the tab switcher shows of a tab. */
data class TabInfo(
    val id: Long,
    val url: String?,
    val title: String?,
    val thumbnail: ImageBitmap?,
    /** The colour of the picture's bottom edge, for whatever lies below it when shown the page's size. */
    val fill: Color? = null,
    /** A new tab with nothing loaded yet: it shows the start screen. */
    val blank: Boolean = false,
    /** A private tab. */
    val private: Boolean = false,
)

/**
 * One tab of the Browser: its page, the WebView it is in while it has one, and what was found on
 * the page (its videos, which of them the player is on). Each tab has its own [detector]: the
 * page's requests are reported by its own WebView, on network threads, and a stream's playlist is
 * asked for once, so what one page offered must not be thrown away when another tab is shown.
 *
 * A tab opened in the background is only an address until it is first shown, and a tab whose
 * WebView was let go of (too many open, its renderer gone, its activity destroyed) keeps its
 * address, and the saved page when there is one, to be built again when shown.
 *
 * Main thread, except where a function says otherwise.
 */
class BrowserTab internal constructor(
    val id: Long,
    url: String?,
    title: String?,
    /** The tab this one was opened from (a link opened in a new tab, a page's new window). */
    val openerId: Long?,
    parentScope: CoroutineScope,
    private val streams: StreamLoader,
    private val prober: LinkProber,
    /** Nothing of it is kept: no history, and its cookies go with the last private tab (see [com.tailrace.app.engine.android.PrivateBrowsing]). */
    val private: Boolean = false,
    private val reader: PageReader = PageReader.None,
    private val kept: KeptPageData = KeptPageData(null),
    /** Where playlists are read through and videos told apart: a long one takes too long for the screen's thread. */
    background: CoroutineContext = EmptyCoroutineContext,
    private val onChanged: () -> Unit,
) {
    /** The tab's own work (playlists read, videos checked), cancelled when it is closed. */
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))

    /** The same, away from the screen's thread. */
    private val behind = CoroutineScope(scope.coroutineContext + background)
    private val screen: CoroutineContext = scope.coroutineContext[ContinuationInterceptor] ?: EmptyCoroutineContext

    @Volatile
    var url: String? = url
        private set
    var title: String? = title
        private set

    /** A small picture of the page as it was last seen, for the tab switcher. */
    var thumbnail: ImageBitmap? = null
        private set

    /** The colour of [thumbnail]'s bottom edge. */
    var thumbnailFill: Color? = null
        private set

    /** The page was pictured as it was left. */
    fun pictured(picture: PageSnapshot) {
        thumbnail = picture.thumbnail()
        thumbnailFill = picture.fill
        onChanged()
    }

    /** Its picture goes, for the memory it takes: the switcher shows the tab without one. */
    fun dropPicture() {
        thumbnail = null
        thumbnailFill = null
    }

    fun info() = TabInfo(id, url, title, thumbnail, thumbnailFill, isBlank, private)

    /**
     * A new tab with nothing in it yet (New tab, as in Chrome): it shows the start screen, and the
     * first address typed or picked there loads in it. Not a page's new window, which has its
     * WebView from the start and an opener, nor a tab whose page was let go of, which keeps its address.
     */
    val isBlank: Boolean get() = url == null && view == null && bundle == null && openerId == null

    /** The page moved on (a link, a redirect, Back) or named itself. */
    fun pageNavigated(url: String?, title: String?) {
        val newUrl = url?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) } ?: this.url
        // A new address has no title until its page names itself (until then the WebView gives the address).
        val newTitle = when {
            !title.isNullOrBlank() && title != url -> title
            newUrl != this.url -> null
            else -> this.title
        }
        if (newUrl == this.url && newTitle == this.title) return
        this.url = newUrl
        this.title = newTitle
        onChanged()
    }

    /** An address is to be loaded in this tab. */
    fun load(url: String) {
        this.url = url
        title = null
        onChanged()
    }

    // ---- The WebView, kept by the ViewModel (see BrowserViewModel) ----

    // Not a leak: dropped as soon as its activity is destroyed.
    @SuppressLint("StaticFieldLeak")
    internal var view: WebView? = null

    /** The activity [view] was built on. */
    @SuppressLint("StaticFieldLeak")
    internal var viewActivity: Activity? = null

    /** The page of a WebView let go of, for the next one to restore (memory only: it can be large). */
    internal var bundle: Bundle? = null

    /** The screen showing [view] now, or null while it is held. */
    internal var owner: Any? = null

    /** When the tab was last shown (a counter), so the WebViews let go of first are the ones least recently used. */
    internal var lastShown: Long = 0

    /** When its renderer last went away, so a page that takes it down as it loads isn't loaded again and again. */
    internal var lastRenderGone: Long = Long.MIN_VALUE / 2

    /** Pages show as on a desktop browser (the menu's "Desktop site"), for this tab only. */
    var desktop: Boolean = false

    /** The page as the Browser was last left on this tab, shown while it slides back in (see [PageSnapshot]). */
    var pageSnapshot: PageSnapshot? = null

    /** The page a source found at [referer] is asked for from, as a download keeps it (see [session]); any thread. */
    fun refererOf(referer: String?): String? = BrowserSession.of(null, referer ?: url).referer

    /** How the page asks for things: its user agent and, as the referrer, [referer] or the page. */
    fun session(referer: String?): BrowserSession {
        val view = view
        return BrowserSession.of(view?.settings?.userAgentString ?: BrowserWebView.browserUserAgent(""), referer ?: view?.url, view?.title).copy(privateSession = privateSession)
    }

    // ---- The page's videos ----

    /** The addresses of the videos the page offers, in the order found. */
    private val foundVideos = MutableStateFlow(emptyList<VideoSource>())
    val videos: StateFlow<List<VideoSource>> = foundVideos

    /** Finds them, from the page's requests (any thread), its scans and its script hook, and checks each with the server. */
    val detector = VideoDetector(
        verifier = VideoVerifier(::verify),
        scope = behind,
        onReading = { showRefreshing(reading = it) },
    ) { found -> onFound(found) }

    /** The page's playlists that have no address: each is given one, and is then found like any other. */
    private val inPage = InPagePlaylists(
        keep = { text, host, dash -> kept.playlist(text, host, dash, private) },
        onFound = { found, page -> detector.fromPage(PageReport(PageReport.Kind.MANIFEST, found, page)) },
    )

    /** A request the page made (any thread); see [VideoDetector.fromRequest]. */
    fun requested(url: HttpUrl, referer: String?, mediaLoad: Boolean) {
        detector.fromRequest(url, referer, mediaLoad)
        inPage.requested(url)
    }

    /** The user asks for the page's videos: everything refused, failed or left out is looked at again. */
    fun lookAgain() {
        inPage.settle()
        detector.retryFailed()
        detector.retryRefused()
        detector.includeSmall()
    }

    /** A form the page sent (POST), and when. */
    private class SentForm(val action: String, val body: String, val at: Long)
    private var sentForm: SentForm? = null

    /** The link to download [url] with when it is what a form of this page was just answered with, else null. Main thread. */
    fun formLink(url: String): String? = sentForm
        ?.takeIf { it.action.substringBefore('#') == url.substringBefore('#') && SystemClock.elapsedRealtime() - it.at < FORM_MS }
        ?.let { kept.form(it.action, it.body, private) }

    /** The address the page opened a window for, and when. */
    private var windowOpened: Pair<String, Long>? = null

    /** The address of the window the page has just opened; null when it gave none (or fills it itself). Main thread. */
    val windowAddress: String?
        get() = windowOpened?.takeIf { SystemClock.elapsedRealtime() - it.second < WINDOW_MS }?.first

    /** How often this page's wishes nobody tapped for (a window, another app) were told to the user. */
    var wishesTold = 0

    /** The user lets the page open its next window by itself. */
    var windowAllowed = false

    /** The server said [url] is a file to save (its headers name it): it needn't be opened to find out. */
    fun isFile(url: String): Boolean {
        val key = VideoDetector.keyOf(url) ?: return false
        return videoInfo.value[key]?.file?.nameFromServer == true
    }

    /**
     * Checks a candidate the way the New download sheet will: a playlist is read (whether it can be
     * saved, and its qualities, tracks and pieces, which are never offered on their own), anything
     * else asked about (its type and size). [early] hears as soon as it is known to be a video.
     */
    private suspend fun verify(request: VerifyRequest, early: (Verdict) -> Unit): Verdict {
        val session = withContext(screen) { session(request.referer) }
        if (request.strength == Strength.LINKED && !request.maybePlaylist) return verifyLinked(request, session, early)
        if (request.maybePlaylist) {
            val look = streams.look(request.url, session) { known -> streamIn(known, request.url)?.let(early) }
            if (look.probe != StreamProbe.NotAStream) {
                streamIn(look, request.url)?.let { return it }
                // Why it can't be saved, for the user who watches it.
                return if (look.parts.failed) Verdict.Failed else Verdict.NotVideo(look.parts.hide, (look.probe as? StreamProbe.Refused)?.reason)
            }
        }
        return when (val outcome = prober.probe(request.url, session)) {
            is ProbeOutcome.Stream -> streams.look(request.url, session).parts.let { Verdict.Stream(it.hide, it.qualityOf, detailsOf(outcome, request.url)) }
            is ProbeOutcome.Success -> {
                val video = isVideo(outcome.result.mimeType, request)
                if (video) early(Verdict.File(detailsOf(outcome, request.url), video = true))
                if (video && (outcome.result.totalBytes ?: Long.MAX_VALUE) >= VideoDetector.MIN_BYTES) readFacts(request.url, session, outcome.result)
                Verdict.File(detailsOf(outcome, request.url), video)
            }
            // Gone for good; anything else (a refusal, a server down, no network) may pass.
            is ProbeOutcome.HttpError -> if (outcome.code == NOT_FOUND || outcome.code == GONE) Verdict.NotVideo() else Verdict.Failed
            ProbeOutcome.Unreachable -> Verdict.Failed
            is ProbeOutcome.StreamRefused -> Verdict.NotVideo(refusal = outcome.reason)
            else -> Verdict.NotVideo()
        }
    }

    /** The stream that [look] found at [url], when it can be saved. */
    private fun streamIn(look: StreamLook, url: String): Verdict.Stream? =
        (look.probe as? StreamProbe.Success)?.let { Verdict.Stream(look.parts.hide, look.parts.qualityOf, detailsOf(ProbeOutcome.Stream(it.info), url)) }

    /**
     * A file the page only links to: offered by its headers, or by its name when the server won't give
     * them. None of it is fetched, unless its headers are those of a file that lies there for good
     * (a one-time link is made up as it is asked for): then its length and quality are read too.
     */
    private suspend fun verifyLinked(request: VerifyRequest, session: BrowserSession, early: (Verdict) -> Unit): Verdict = when (val outcome = prober.peek(request.url, session)) {
        null -> Verdict.File(VideoDetails(failed = true), VideoSources.isVideoFileUrl(request.url))
        is ProbeOutcome.Success -> {
            val file = outcome.result
            val video = isVideo(file.mimeType, request)
            if (video) early(Verdict.File(detailsOf(outcome, request.url), video = true))
            val lasting = file.resumable && (file.etag != null || file.lastModified != null)
            if (video && lasting && (file.totalBytes ?: 0) >= VideoDetector.MIN_BYTES) readFacts(request.url, session, file)
            Verdict.File(detailsOf(outcome, request.url), video)
        }
        is ProbeOutcome.HttpError -> if (outcome.code == NOT_FOUND || outcome.code == GONE) Verdict.NotVideo() else Verdict.Failed
        ProbeOutcome.Unreachable -> Verdict.Failed
        else -> Verdict.NotVideo()
    }

    /** What the video files said of themselves (see [PageReader.facts]), by address. Any thread. */
    private val facts = ConcurrentHashMap<String, VideoHeader.Facts>()

    /** Reads how long and how big the video file at [url] is, once. */
    private suspend fun readFacts(url: String, session: BrowserSession, file: ProbeResult) {
        if (facts.containsKey(url)) return
        if (facts.size >= MAX_SAID) facts.clear()
        reader.facts(url, session, file)?.let { facts[url] = it }
    }

    /** Its type says it is a video (a sound a `<video>`/`<audio>` element plays counts), or says nothing and the address does. */
    private fun isVideo(mime: String?, request: VerifyRequest): Boolean = when {
        mime == null || mime.contains("octet-stream") -> VideoSources.isVideoFileUrl(request.url) || request.strength == Strength.STRONG
        mime.startsWith("video/") -> true
        mime.startsWith("audio/") -> request.strength == Strength.STRONG
        else -> false
    }

    /** The page's videos as the user sees them, the biggest first. */
    private val shownVideos = MutableStateFlow(emptyList<PageVideo>())
    val pageVideos: StateFlow<List<PageVideo>> = shownVideos

    /** What the page's scans said of each address (see [VideoSources.Said]): the first word on each thing stays. */
    private val said = HashMap<String, VideoAbout>()

    /** The addresses a `<video>` has together: one video, in several qualities or formats. */
    private val together = HashSet<Set<String>>()

    /** The same for the video a script feeds to the page's player: the newest word, as a player goes from one to the next. */
    private val saidOfFed = HashMap<String, VideoAbout>()

    /** The picture the page shows of itself. */
    private var pagePicture: String? = null

    private val infoLock = Any()

    /** What the detector's check found, by address. */
    private var detected: Map<String, VideoDetails> = emptyMap()

    /** What a later check (the download button) found, newer than [detected]. */
    private val rechecked = HashMap<String, VideoDetails>()

    /** Being checked again now: shown as being checked. */
    private val rechecking = HashSet<String>()

    /** Any thread. */
    private fun onFound(found: List<Found>) {
        synchronized(infoLock) {
            val now = found.associate { it.video.url to it.details }
            // The detector checked again (a failed check that worked now): that is the newest word.
            for ((url, details) in now) if (detected[url] != details) rechecked.remove(url)
            detected = now
            rechecked.keys.retainAll(now.keys)
            rechecking.retainAll(now.keys)
            foundVideos.value = found.map { it.video }
            publishInfo()
        }
        videoShown(null)
    }

    /** Called holding [infoLock]. */
    private fun publishInfo() {
        videoInfo.value = foundVideos.value.mapNotNull { video ->
            if (video.url in rechecking) return@mapNotNull null
            (rechecked[video.url] ?: detected[video.url])?.let { video.url to it }
        }.toMap()
        shownVideos.value = PageVideos.of(foundVideos.value, detected + rechecked, together.toList()) { url ->
            val fed = saidOfFed[url]
            val own = said[url]
            if (fed == null) own else fed.or(own)
        }
    }

    /** What the page's scan said of its videos. [active]: the offered one in its player. */
    private fun pageSaid(scan: VideoSources.PageScan, active: String?) = synchronized(infoLock) {
        for (entry in scan.said) {
            val keys = entry.urls.mapNotNull(VideoDetector::keyOf)
            if (keys.size > 1 && together.size < MAX_SAID) together += keys.toSet()
            for (key in keys) {
                if (key in said || said.size < MAX_SAID) said[key] = said[key]?.or(entry.about) ?: entry.about
            }
        }
        val shown = scan.shown
        if (active != null && shown != null && !shown.src.startsWith("http")) {
            scan.said.getOrNull(shown.index)?.takeIf { it.scriptFed }?.let { saidOfFed[active] = it.about.or(saidOfFed[active]) }
        }
        pagePicture = scan.picture
        publishInfo()
    }

    /** [video] as the New download sheet shows it. */
    private fun cardOf(video: PageVideo, all: List<PageVideo>): BrowserSession.VideoCard {
        // The page's own picture is of the video it is about.
        val picture = video.picture ?: synchronized(infoLock) { pagePicture }.takeIf { all.size == 1 || playbackState.value.active in video }
        return BrowserSession.VideoCard(
            title = PageVideos.title(video, all.size, videoTitle.value ?: title?.let(VideoSources::cleanTitle)),
            site = url?.toHttpUrlOrNull()?.host?.removePrefix("www."),
            picture = picture,
            seconds = video.durationSec,
        )
    }

    /**
     * [video] with all that is known of it, for the New download sheet: the address it starts from
     * (the one in the page's player, else its main one), how to ask for it, and the rest.
     */
    fun pick(video: PageVideo): Pick {
        val all = shownVideos.value
        val details = videoInfo.value
        val playing = playbackState.value
        val card = cardOf(video, all)
        val sources = video.sources.map { source ->
            val session = session(source.referer).copy(
                knownStream = source.stream,
                videoTitle = card.title,
                // The sheet starts on the quality the page's player is on.
                playingPlaylist = playing.playlists[source.url],
                playingHeight = playing.heights[source.url],
                video = card,
            )
            KnownSource(
                url = source.url,
                session = session,
                outcome = PageVideos.outcome(source.url, details[source.url]),
                label = details[source.url]?.quality.takeUnless { source.stream },
                height = (details[source.url]?.height ?: playing.heights[source.url]).takeUnless { source.stream },
                frameRate = details[source.url]?.frameRate,
                codec = details[source.url]?.codec,
            )
        }.let { all -> all.filter { it.outcome != null }.ifEmpty { all } }
        val start = sources.firstOrNull { playing.played && it.url == playing.active } ?: sources.first()
        val page = url
        val known = PickedVideo(
            sources,
            playing = playing.active?.takeIf { playing.played && it in video },
            others = all.count { it.id != video.id },
            relook = { source -> lookAgain(source, page) },
        )
        return Pick(start.url, start.session, known)
    }

    /**
     * [source]'s link doesn't work any more, as one signed for a while does: the page is asked for the
     * video again, first as it stands (its player may have got a new link), then as the server sends it
     * now. The new link's source, checked; null when there is none that works. Main thread.
     */
    private suspend fun lookAgain(source: KnownSource, page: String?): KnownSource? {
        val place = VideoSources.placeOf(source.url) ?: return null
        val view = view
        if (view != null && page == url) {
            val raw = withTimeoutOrNull(LOOK_AGAIN_MS) { suspendCancellableCoroutine { done -> view.evaluateJavascript(VideoSources.SCAN_SCRIPT) { done.resume(it) { _, _, _ -> } } } }
            if (raw != null) detector.fromScan(VideoSources.readScan(raw), page)
        }
        val live = detector.addresses().filter { it != source.url && VideoSources.placeOf(it) == place }
        val known = live.take(MAX_LOOKS).firstNotNullOfOrNull { works(it, source) }
        if (known != null || page == null) return known
        val text = reader.text(page, source.session.copy(referer = null)) ?: return null
        val fresh = withContext(Dispatchers.Default) { VideoSources.sameIn(text, source.url) } - live.toSet()
        return fresh.take(MAX_LOOKS).firstNotNullOfOrNull { works(it, source) }
    }

    /** [source] with the address [url], when that one can be had. */
    private suspend fun works(url: String, source: KnownSource): KnownSource? = when (val outcome = prober.probe(url, source.session)) {
        is ProbeOutcome.Stream -> source.copy(url = url, outcome = outcome)
        // A page in place of the video is no better than the link that ran out.
        is ProbeOutcome.Success -> source.copy(url = url, outcome = outcome).takeIf { !outcome.result.isWebPage() && (outcome.result.totalBytes ?: Long.MAX_VALUE) >= VideoDetector.MIN_BYTES }
        else -> null
    }

    /** The page's address without what only marks a place in it, when it was last seen to change. */
    private var address: String? = null

    /**
     * The page has the address [url] now. [loaded]: it is being loaded, rather than the same page
     * moving on to another address by itself, which may be another video's (see [VideoDetector.moved]).
     */
    fun addressIs(url: String?, loaded: Boolean) {
        // "#/watch/42" is an address of its own; "#comments" is a place on the page.
        val now = url?.let { full -> full.substringBefore('#') + full.substringAfter('#', "").takeIf { it.startsWith("/") || it.startsWith("!") }.orEmpty() }
        val moved = !loaded && address != null && now != null && now != address
        address = now
        if (moved) {
            detector.moved()
            news.trySend(Unit)
        }
    }

    /** See [pick]. */
    data class Pick(val link: String, val session: BrowserSession, val video: PickedVideo)

    private val playbackState = MutableStateFlow(Playback())

    /** Which of the page's videos its player is on, and at which quality (see [Playback]). */
    val playback: StateFlow<Playback> = playbackState

    /** The video in the page's player can't be saved: why; null when it can, or there is none. */
    private val refusedState = MutableStateFlow<StreamRefusal?>(null)
    val refused: StateFlow<StreamRefusal?> = refusedState

    /** A `<video>` of the page or of a frame in it began to play (see [PageReport.Kind.PLAYING]). */
    @Volatile private var anyPlayed = false
    private var lastPlaying: String? = null

    /** Something happened that may bring a video (see [ScanPace.again]): the page is looked through soon. */
    internal val news = Channel<Unit>(Channel.CONFLATED)

    /** The page has loaded. */
    fun pageLoaded() {
        news.trySend(Unit)
    }

    /** What the page's script hook saw. Main thread. */
    fun reported(report: PageReport) {
        when (report.kind) {
            PageReport.Kind.TEXT -> inPage.heard(
                text = report.text ?: return,
                page = report.page,
                blob = report.url.takeIf { it.startsWith("blob:") },
                base = report.url.takeIf { it.startsWith("http") },
            )
            PageReport.Kind.FORM -> sentForm = SentForm(report.url, report.text ?: return, SystemClock.elapsedRealtime())
            PageReport.Kind.WINDOW -> windowOpened = report.url to SystemClock.elapsedRealtime()
            else -> Unit
        }
        detector.fromPage(report)
        if (report.kind == PageReport.Kind.PLAYING) {
            if (lastPlaying != report.url) news.trySend(Unit)
            lastPlaying = report.url
            anyPlayed = true
            videoShown(null)
        }
    }

    /** The page's last scan: whether it has a video of its own that has played (null: no scan yet, or no video of its own). */
    @Volatile private var ownVideoPlayed: Boolean? = null

    /** Offered video to the height of the picture it was last seen showing, and since when (the detector's clock). */
    private val seenHeights = HashMap<String, Pair<Int, Long>>()

    /**
     * Works out again which offered video is in the page's player, and at which quality, from the
     * page's last [scan] (null: nothing new from the page, only its requests may have moved on).
     * A video shown from its own address is that one; a script-fed one (`blob:`) is the one the
     * page's requests last went to. A video of the page's own that hasn't played yet says nothing
     * of what the user wants (a player loads its first quality before anyone presses play), so
     * then nothing is preferred and the sheet starts on the best, as before. A player in another
     * site's frame can't be asked: its requests alone tell.
     *
     * Of the two signs of a quality, the newer counts: a player asks for a quality's playlist as
     * soon as the user picks it but shows the old picture a while longer, while going back to a
     * quality it has read before asks for nothing, and only the picture's height changes. Any thread.
     */
    fun videoShown(scan: VideoSources.PageScan?) {
        if (scan != null) ownVideoPlayed = if (scan.videoCount == 0) null else scan.shown?.played == true
        val shown = scan?.shown
        val activity = detector.activity()
        val now = detector.now()
        // Something plays that is none of the offered videos (a clip in the background): it doesn't say which one is wanted.
        val other = shown?.takeIf { it.played && it.src.startsWith("http") }?.let { VideoDetector.keyOf(it.src) }?.takeIf { key -> foundVideos.value.none { it.url == key } }
        val played = other == null && (ownVideoPlayed == true || anyPlayed)
        // Of the page's own `<video>`s only one that has played, or the only thing there is, counts: a
        // page can carry a live channel nobody is watching.
        refusedState.value = activity.refusal?.takeIf { played || foundVideos.value.isEmpty() }
        playbackState.update {
            val offered = foundVideos.value.mapTo(HashSet()) { it.url }
            if (ownVideoPlayed == false) return@update Playback(activity.active?.takeIf { it in offered }, played = played && activity.active in offered)
            var active = activity.active?.takeIf { it in offered }
            val heights = HashMap<String, Int>()
            val playlists = HashMap<String, String>()
            synchronized(seenHeights) {
                seenHeights.keys.retainAll(offered)
                if (shown != null && shown.played) {
                    val own = shown.src.startsWith("http")
                    val target = if (own) VideoDetector.keyOf(shown.src)?.takeIf { it in offered } else active
                    if (target != null) {
                        // Since when it shows this height: a change is news now; the first sight of it is
                        // not (it may have shown it all along, from before the quality was picked).
                        val before = seenHeights[target]
                        if (before == null) {
                            seenHeights[target] = shown.height to Long.MIN_VALUE
                        } else if (before.first != shown.height) {
                            seenHeights[target] = shown.height to now
                        }
                        if (own) active = target
                    }
                }
                for (url in offered) {
                    val seen = seenHeights[url]
                    val playlist = activity.variants[url]
                    val askedAt = activity.variantsAt[url] ?: Long.MIN_VALUE
                    if (playlist != null && (seen == null || askedAt > seen.second)) {
                        // A quality picked and not shown yet: its playlist says it.
                        playlists[url] = playlist
                    } else if (seen != null) {
                        heights[url] = seen.first
                        if (playlist != null) playlists[url] = playlist
                    }
                }
            }
            Playback(active, playlists, heights, played = played && active != null)
        }
        if (scan != null) pageSaid(scan, playbackState.value.active)
    }

    private val blockedCount = MutableStateFlow(0)

    /** What the ad blocker stopped on this page (requests to the hosts its server lists). */
    val adsBlocked: StateFlow<Int> = blockedCount

    /** The ad blocker stopped one of this page's requests. Any thread. */
    fun adBlocked() {
        blockedCount.update { it + 1 }
    }

    /** A new page: nothing known yet about its player. */
    fun pageStarted() {
        files.pageStarted()
        inPage.clear()
        windowOpened = null
        wishesTold = 0
        windowAllowed = false
        blockedCount.value = 0
        forgetWatched()
    }

    /**
     * Another page begins to load at [url]: nothing found on the last one counts any more. The same
     * whether the tab is on screen or its page goes on out of sight.
     */
    fun newPage(url: String?) {
        detector.reset()
        videoTitleFound(null)
        pageStarted()
        addressIs(url, loaded = true)
        visitsNoted = 0
        visitNoted = null
        lastPlaying = null
        news.trySend(Unit)
    }

    /** The last visit noted of this page, address and title, and how many were. */
    private var visitNoted: Pair<String, String?>? = null
    private var visitsNoted = 0

    /**
     * Whether a visit to [url], called [title], is still to be written down. Some pages change their
     * title all the time (a count, a moving text), and each would be a write: the same address is
     * noted a few times at most, enough for a page that names itself only once it has loaded.
     */
    fun notesVisit(url: String, title: String?): Boolean {
        val last = visitNoted
        if (last?.first == url) {
            if (last.second == title || visitsNoted >= MAX_VISITS_NOTED) return false
        } else {
            visitsNoted = 0
        }
        visitNoted = url to title
        visitsNoted++
        return true
    }

    /** The address given to this tab was a file, not a page: it is where [pageUrl] is still, or nowhere yet. */
    fun stayedOn(pageUrl: String?, title: String?) {
        if (pageUrl != null) return pageNavigated(pageUrl, title)
        url = null
        this.title = null
        onChanged()
    }

    /** Nothing the page said of its videos and its player counts any more. */
    private fun forgetWatched() {
        ownVideoPlayed = null
        anyPlayed = false
        synchronized(seenHeights) { seenHeights.clear() }
        playbackState.value = Playback()
        refusedState.value = null
        synchronized(infoLock) {
            said.clear()
            saidOfFed.clear()
            together.clear()
            pagePicture = null
            publishInfo()
        }
    }

    /** The name of the page's video, as its scripts last said (see [VideoSources.SCAN_SCRIPT]). */
    private val pageVideoTitle = MutableStateFlow<String?>(null)
    val videoTitle: StateFlow<String?> = pageVideoTitle

    /** The page's scan said what its video is called (null on a new page, until the scan runs). */
    fun videoTitleFound(title: String?) {
        pageVideoTitle.value = title
    }

    /** What checking each of [videos] said, by address. */
    private val videoInfo = MutableStateFlow<Map<String, VideoDetails>>(emptyMap())
    val videoDetails: StateFlow<Map<String, VideoDetails>> = videoInfo

    /** The checks running now, by address, so each video is asked about once at a time. */
    private val checks = ConcurrentHashMap<String, Job>()

    /** Bumped by every [refreshVideos]: a check started before it doesn't report into the new round. */
    private var round = 0L

    private val refreshLock = Any()

    /** The videos are being checked again, the page's playlists are being read: either shows. */
    private var checkingAgain = false
    private var readingNow = false

    /** The page's videos are being looked at again, or its playlists read (the sheet shows it). */
    private val shownRefreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = shownRefreshing

    private fun checking(on: Boolean) {
        showRefreshing(checking = on)
    }

    /** Called whenever a check round or a playlist read starts or ends. Any thread; one lock for both, or the last word could be an old one and be shown for ever. */
    private fun showRefreshing(checking: Boolean? = null, reading: Boolean? = null) {
        val stillReading = synchronized(refreshLock) {
            if (checking != null) checkingAgain = checking
            if (reading != null) readingNow = reading
            shownRefreshing.value = checkingAgain || readingNow
            readingNow
        }
        // Something was read: it may be a video that can't be saved, which changes nothing of what is offered.
        if (!stillReading) videoShown(null)
    }

    /** A refresh is starting (the page is scanned first): the sheet shows it from the press on. */
    fun markRefreshing() {
        checking(true)
    }

    /**
     * Checks every video of [list] again, from scratch: what an earlier press found (a size, a
     * quality, a failure) can be out of date, as a signed link expires or a player moves to another
     * stream. [refreshing] is true until every check of this round has answered.
     */
    fun refreshVideos(list: List<VideoSource>) {
        val current = ++round
        checks.values.forEach { it.cancel() }
        checks.clear()
        synchronized(infoLock) {
            rechecked.clear()
            rechecking.clear()
            list.mapTo(rechecking) { it.url }
            publishInfo()
        }
        if (list.isEmpty()) {
            checking(false)
            return
        }
        checking(true)
        val jobs = list.distinctBy { it.url }.map { check(it, current) }
        scope.launch {
            jobs.joinAll()
            if (round == current) checking(false)
        }
    }

    private fun check(video: VideoSource, inRound: Long): Job {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val outcome = try {
                val session = session(video.referer).copy(knownStream = video.stream)
                withTimeoutOrNull(VideoDetector.CHECK_MS) { if (detector.isOnlyLinked(video.url)) prober.peek(video.url, session) else prober.probe(video.url, session) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            // A "video" too small to be one now (a link that answers with a stub once it expires).
            val size = (outcome as? ProbeOutcome.Success)?.result?.totalBytes
            if (size != null && size < detector.least) {
                synchronized(infoLock) { rechecking.remove(video.url) }
                detector.notAVideo(video.url)
                return@launch
            }
            val details = outcome?.let { detailsOf(it, video.url) } ?: VideoDetails(failed = true)
            if (round == inRound) {
                synchronized(infoLock) {
                    rechecking.remove(video.url)
                    if (foundVideos.value.any { it.url == video.url }) rechecked[video.url] = details
                    publishInfo()
                }
            }
        }
        checks[video.url] = job
        // Said on whatever thread it ends.
        job.invokeOnCompletion { checks.remove(video.url, job) }
        job.start()
        return job
    }

    private fun detailsOf(outcome: ProbeOutcome, url: String): VideoDetails = when (outcome) {
        is ProbeOutcome.Success -> {
            val said = facts[url]
            val frameRate = said?.frameRate ?: StreamCodecs.saidFrameRate(url.substringBefore('?').substringAfterLast('/'))
            VideoDetails(
                quality = said?.height?.let { StreamCodecs.heightLabel(it, frameRate) },
                durationSec = said?.seconds,
                sizeBytes = outcome.result.totalBytes,
                height = said?.height,
                frameRate = frameRate,
                codec = said?.codec,
                file = outcome.result,
            )
        }
        is ProbeOutcome.Stream -> {
            val info = outcome.info
            val best = info.qualities.first()
            VideoDetails(
                quality = best.label.takeIf { it.isNotBlank() },
                durationSec = info.durationSec.takeIf { it > 0 },
                sizeBytes = info.shownBytes(best),
                approximate = true,
                stream = info,
            )
        }
        else -> VideoDetails(failed = true)
    }

    /** For a private tab, the session of private tabs its page belongs to; known once it has a WebView. */
    var privateSession: String? = if (private) "none" else null

    /** The files its pages make themselves. */
    val files = PageFiles()

    /** The page is gone (its WebView let go of, or its renderer): nothing it offered is offered any more. */
    internal fun forgetPage() {
        checks.values.forEach { it.cancel() }
        checks.clear()
        round++
        checking(false)
        detector.clear()
        files.clear()
        facts.clear()
        address = null
        pageVideoTitle.value = null
        forgetWatched()
    }

    /** The tab is closed: its work stops. */
    internal fun close() {
        forgetPage()
        pageSnapshot = null
        scope.cancel()
    }

    private companion object {
        const val NOT_FOUND = 404

        /** The page's script tells a window's address about when the window is asked for. */
        const val WINDOW_MS = 1_500L

        /** A form's answer comes within this. */
        const val FORM_MS = 120_000L

        const val GONE = 410
        const val MAX_SAID = 300
        const val MAX_VISITS_NOTED = 4
        const val MAX_LOOKS = 3
        const val LOOK_AGAIN_MS = 1_500L
    }
}
