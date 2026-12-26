package com.tailrace.app.ui.browser

import com.tailrace.app.data.repository.KnownSource
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.ui.newdownload.VideoOptions

/** What a page says of one of its videos: what it is called, a picture of it, how long it is. */
data class VideoAbout(val name: String? = null, val picture: String? = null, val durationSec: Double? = null) {
    /** This, with what it doesn't say taken from [other]. */
    fun or(other: VideoAbout?): VideoAbout =
        if (other == null) this else VideoAbout(name ?: other.name, picture ?: other.picture, durationSec ?: other.durationSec)
}

/**
 * One video of a page, as the user sees it. [sources]: the addresses it can be had from, the main
 * one first.
 */
data class PageVideo(
    val sources: List<VideoSource>,
    val name: String? = null,
    val picture: String? = null,
    val durationSec: Double? = null,
) {
    init {
        require(sources.isNotEmpty())
    }

    val main: VideoSource get() = sources.first()

    /** Tells it from the page's other videos. */
    val id: String get() = main.url

    operator fun contains(url: String?): Boolean = sources.any { it.url == url }
}

/** A page's videos as the user sees them, and which one the round button means. */
object PageVideos {
    /**
     * The [found] addresses as videos, the biggest first, each with what the page ([about]) and its
     * check ([details]) say of it.
     *
     * Addresses are one video, in several qualities, only when that is sure: the page's player lists
     * them [together], or they differ in nothing but the quality in them and are equally long. In
     * doubt they stay apart: a video is never hidden by a guess.
     */
    fun of(
        found: List<VideoSource>,
        details: Map<String, VideoDetails>,
        together: List<Set<String>> = emptyList(),
        about: (String) -> VideoAbout?,
    ): List<PageVideo> {
        val group = HashMap<String, Int>()
        found.forEachIndexed { i, source -> group[source.url] = i }
        fun join(urls: Collection<String>) {
            val groups = urls.mapNotNull { group[it] }.distinct()
            if (groups.size > 1) for (entry in group) if (entry.value in groups) entry.setValue(groups.min())
        }
        together.forEach(::join)
        for (alike in found.groupBy { withoutQuality(it.url) }.values) {
            val byLength = alike.mapNotNull { source -> details[source.url]?.durationSec?.let { source.url to it } }.sortedBy { it.second }
            // Neighbours in length: a quality's file can be a few frames longer than another's.
            byLength.zipWithNext { a, b -> if (b.second - a.second <= SAME_LENGTH_SEC && qualityIn(a.first) != qualityIn(b.first)) join(listOf(a.first, b.first)) }
        }
        return found.groupBy { group.getValue(it.url) }.values.map { sources ->
            val ordered = sources.sortedWith(compareByDescending<VideoSource> { height(details[it.url]) ?: 0 }.thenByDescending { frames(details[it.url]) ?: 0 }.thenByDescending { details[it.url]?.sizeBytes ?: -1 })
            val said = ordered.mapNotNull { about(it.url) }.fold(VideoAbout()) { all, one -> all.or(one) }
            PageVideo(ordered, said.name, said.picture, ordered.firstNotNullOfOrNull { details[it.url]?.durationSec } ?: said.durationSec)
        }.sortedByDescending { bytes(it, details) ?: -1L }
    }

    /** "https://cdn.example.com/ridge-1080p.mp4" to what is the same of its 720p file's address (the query, often a token, aside). */
    private fun withoutQuality(url: String): String = url.substringBefore('?').substringBefore('#').replace(quality, "$1*")

    private fun qualityIn(url: String): List<String> = quality.findAll(url.substringBefore('?').substringBefore('#')).map { it.value.lowercase() }.toList()

    /** A picture's height ("1080p", "720", "1080p60"), its frame rate ("60fps"), its size ("1280x720"), its rate ("1500k"), or a word for one, as a part of its own in a path. */
    private val quality = Regex(
        "(?i)([/._-])(?:\\d{3,4}x\\d{3,4}|(?:144|240|270|288|360|396|432|480|540|576|720|1080|1440|2160|4320)(?:p\\d{2,3}|p|\\d\\d)?(?:[._-]?\\d{2,3}fps)?|\\d{2,3}fps|\\d{3,5}k(?:bps)?|4k|8k|u?hd|fhd|fullhd|sd|hq|lq|low|mid|medium|high|mobile)(?=[/._-]|$)",
    )
    private const val SAME_LENGTH_SEC = 1.0

    /** What is known of the best [video] comes in: the highest quality, else the biggest. */
    fun best(video: PageVideo, details: Map<String, VideoDetails>): VideoDetails? =
        video.sources.mapNotNull { details[it.url] }.filterNot { it.failed }.maxWithOrNull(compareBy<VideoDetails> { height(it) ?: 0 }.thenBy { frames(it) ?: 0 }.thenBy { it.sizeBytes ?: 0 })

    private fun height(details: VideoDetails?): Int? = details?.stream?.qualities?.firstOrNull()?.height ?: details?.height

    private fun frames(details: VideoDetails?): Int? = StreamCodecs.frames(details?.stream?.qualities?.firstOrNull()?.frameRate ?: details?.frameRate)

    /** How big [video] is at its best, when known. */
    fun bytes(video: PageVideo, details: Map<String, VideoDetails>): Long? = video.sources.mapNotNull { details[it.url]?.sizeBytes }.maxOrNull()

    /**
     * How big [videos] are together, each in its best picture up to [maxHeight], and whether that is
     * worked out rather than known. Null with none of them, or when one doesn't say.
     */
    fun bytes(videos: List<PageVideo>, details: Map<String, VideoDetails>, maxHeight: Int?): Pair<Long, Boolean>? {
        if (videos.isEmpty()) return null
        val sizes = videos.map { video ->
            val known = video.sources.mapNotNull { source ->
                val about = details[source.url] ?: return@mapNotNull null
                outcome(source.url, about)?.let { KnownSource(source.url, NoSession, it, about.quality, about.height, about.frameRate, about.codec) }
            }
            val option = VideoOptions.upTo(VideoOptions.of(known), maxHeight)
            (option?.bytes ?: return null) to option.approximate
        }
        return sizes.sumOf { it.first } to sizes.any { it.second }
    }

    private val NoSession = BrowserSession(userAgent = null, referer = null)

    /**
     * The video to download without asking which: the only one, or the one in the page's player once
     * it has played. Not a short advert before the video: when just one of the others is many times
     * as long, that one is meant. Null when it can't be told, and the user chooses from the list.
     */
    fun meant(videos: List<PageVideo>, playback: Playback): PageVideo? {
        videos.singleOrNull()?.let { return it }
        val playing = videos.firstOrNull { playback.played && playback.active in it } ?: return null
        val length = playing.durationSec ?: return playing
        if (length >= ADVERT_SEC) return playing
        return videos.singleOrNull { (it.durationSec ?: 0.0) >= length * MANY_TIMES } ?: playing
    }

    private const val ADVERT_SEC = 60.0
    private const val MANY_TIMES = 5

    /**
     * What [video] is called, one of [count] on a page called [pageTitle]: the page is named after its
     * only video; of several, each has the name the page gives it, if any.
     */
    fun title(video: PageVideo, count: Int, pageTitle: String?): String? =
        if (count == 1) pageTitle ?: video.name else video.name ?: pageTitle

    /** What checking [url] found, in the words of the New download sheet; null when it hasn't been checked, or failed. */
    fun outcome(url: String, details: VideoDetails?): ProbeOutcome? = when {
        details == null || details.failed -> null
        details.stream != null -> ProbeOutcome.Stream(details.stream)
        details.file != null -> ProbeOutcome.Success(details.file.copy(finalUrl = details.file.finalUrl.ifEmpty { url }))
        else -> null
    }
}
