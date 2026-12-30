package com.tailrace.app.engine.stream

/** One quality a stream offers: which playlists to download for it. */
data class StreamQuality(
    val label: String,
    /** The media playlist with the picture (or the whole stream, for a plain playlist). */
    val videoUrl: String,
    /** The playlist with the sound, when it is a track of its own. */
    val audioUrl: String?,
    val bandwidth: Long,
    val width: Int?,
    val height: Int?,
    /** The `CODECS` of the picture and sound together, when the manifest says: which file it is saved as. */
    val codecs: String? = null,
    /** Pictures a second, when the manifest says. */
    val frameRate: Double? = null,
) {
    /** How the picture is encoded, as people know it ("H.265"); null when the manifest doesn't say. */
    val codec: String? get() = StreamCodecs.videoCodec(codecs)

    /** The file this quality is saved as. */
    val container: StreamCodecs.Container get() = StreamCodecs.containerOf(codecs) ?: StreamCodecs.Container.MP4

    /** About how big the finished file is: the stream's bit rate over its length. */
    fun estimatedBytes(durationSec: Double): Long = (bandwidth / 8.0 * durationSec).toLong()
}

/** A subtitle track a stream offers: WebVTT, as one file or as an HLS playlist of pieces. */
/** [label]: what the playlist calls it; empty when it says nothing. */
data class SubtitleTrack(val label: String, val language: String?, val url: String, val playlist: Boolean)

/** Which of a stream's qualities is the best, and which a page's player is on. */
object StreamQualities {
    /**
     * The best first: the highest picture, then the most pictures a second, then the highest bit rate.
     * Not by the bit rate alone: a 1080p in AV1 can take less than a 720p in H.264. That decides when a
     * picture doesn't say its height, as nothing else can be compared.
     */
    fun bestFirst(qualities: List<StreamQuality>): List<StreamQuality> {
        val byRate = compareByDescending<StreamQuality> { it.bandwidth }
        val unsaid = qualities.any { (it.height ?: 0) <= 0 && (it.codecs == null || StreamCodecs.hasVideoCodec(it.codecs)) }
        if (unsaid) return qualities.sortedWith(byRate)
        return qualities.sortedWith(compareByDescending<StreamQuality> { it.height ?: 0 }.thenByDescending { StreamCodecs.frames(it.frameRate) ?: 0 }.then(byRate))
    }

    /**
     * The index in [qualities] (best first) of the one a page's player is on: the quality whose
     * parts or playlist it asked for last ([playlistUrl], compared without the query, whose tokens
     * can change), else the one nearest the [height] of the picture it shows (of two equally near,
     * the higher bit rate). The caller passes a height only when it is the newer sign. Null when
     * neither says.
     */
    fun playing(qualities: List<StreamQuality>, playlistUrl: String?, height: Int?): Int? {
        val path = playlistUrl?.let(::withoutQuery)
        val byPlaylist = path?.let { p -> qualities.indexOfFirst { withoutQuery(it.videoUrl) == p }.takeIf { it >= 0 } }
        if (height == null || height <= 0) return byPlaylist
        val sized = qualities.withIndex().filter { it.value.height != null }
        if (sized.isEmpty()) return byPlaylist
        val nearest = sized.minOf { Math.abs(it.value.height!! - height) }
        val candidates = sized.filter { Math.abs(it.value.height!! - height) == nearest }
        return candidates.firstOrNull { it.index == byPlaylist }?.index ?: candidates.maxBy { it.value.bandwidth }.index
    }

    /**
     * The one of [qualities] (best first) to save when a picture no higher than [maxHeight] is wanted: the best of the highest
     * that fits, else the lowest there is. The first (the best) without a limit, or when none says its height.
     */
    fun upTo(qualities: List<StreamQuality>, maxHeight: Int?): StreamQuality {
        val sized = qualities.filter { (it.height ?: 0) > 0 }
        if (maxHeight == null || sized.isEmpty()) return qualities.first()
        val height = sized.mapNotNull { it.height }.let { all -> all.filter { it <= maxHeight }.maxOrNull() ?: all.min() }
        return sized.first { it.height == height }
    }

    /** Without the query (signed tokens change), with the `#rep=` a DASH quality is told apart by. */
    private fun withoutQuery(url: String): String {
        val fragment = url.substringAfter('#', "")
        return url.substringBefore('#').substringBefore('?') + if (fragment.isEmpty()) "" else "#$fragment"
    }
}

/** What the New download sheet needs to know about a streaming link. */
data class StreamInfo(
    /** The link as it ended up after redirects. */
    val manifestUrl: String,
    /** Best quality first. */
    val qualities: List<StreamQuality>,
    val durationSec: Double,
    val container: StreamContainer,
    val audioOnly: Boolean,
    /** A file name for the finished video, from the link. */
    val fileName: String,
    /**
     * About how big the video is when no quality says its bit rate (a plain media playlist), from
     * the size of a few of its parts. Only shown: nothing else (progress, the space check) uses it.
     */
    val approxBytes: Long? = null,
    /** The subtitles it offers, which can be saved beside the video. */
    val subtitles: List<SubtitleTrack> = emptyList(),
) {
    /** About how big [quality] comes out, for showing: from its bit rate, or else [approxBytes]. Null when unknown. */
    fun shownBytes(quality: StreamQuality): Long? =
        quality.estimatedBytes(durationSec).takeIf { it > 0 } ?: approxBytes?.takeIf { it > 0 }
}

/**
 * What a playlist the Browser tab saw turned out to be. [usable]: it can be offered for download.
 * [hide]: the other addresses that belong to it (the qualities and tracks of a master playlist,
 * the parts of a media playlist), which a page's player asks for too and must not be offered.
 */
data class StreamClassification(
    val usable: Boolean,
    val hide: Set<String>,
    /**
     * A part's address to the quality it belongs to (the link a [StreamQuality.videoUrl] has):
     * a player always asks for the parts of the quality it is on, so they tell which one that is.
     */
    val qualityOf: Map<String, String> = emptyMap(),
    /** The read failed (the network, an error answer): it may work when the page asks again. */
    val failed: Boolean = false,
    /** What was read is a playlist at all (false: a page, a file, anything else). */
    val playlist: Boolean = true,
) {
    companion object {
        val Unusable = StreamClassification(usable = false, hide = emptySet())
        val Failed = StreamClassification(usable = false, hide = emptySet(), failed = true)
        val NotAPlaylist = StreamClassification(usable = false, hide = emptySet(), playlist = false)
    }
}

/** What reading a page's playlist found (see [StreamLoader.look]): whether it can be saved, and what else belongs to it. */
class StreamLook(val probe: StreamProbe, val parts: StreamClassification)

/** The answer to "is this link a stream I can save?" */
sealed interface StreamProbe {
    data class Success(val info: StreamInfo) : StreamProbe

    /** It is a stream, but not one that can be saved as a file. */
    data class Refused(val reason: StreamRefusal) : StreamProbe

    /** The server answered with an error status. */
    data class HttpError(val code: Int) : StreamProbe

    data object Unreachable : StreamProbe

    /** The link isn't a playlist after all. */
    data object NotAStream : StreamProbe
}
