package com.tailrace.app.ui.newdownload

import com.tailrace.app.data.repository.KnownSource
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.engine.stream.StreamQuality

/** One quality a video can be saved in: a stream's, or a file of its own. */
data class VideoOption(
    /** The address it is had from, and its place in that stream's qualities (0 for a file). */
    val url: String,
    val index: Int,
    /** "1080p"; empty when nothing says. */
    val label: String,
    val height: Int?,
    val bytes: Long?,
    /** [bytes] is worked out from the stream's bit rate, not the size of a file. */
    val approximate: Boolean,
    val frameRate: Double? = null,
    /** What the picture is encoded with ("AV1", "H.265"); null when nothing says. */
    val codec: String? = null,
)

/** The qualities a video comes in. */
object VideoOptions {
    /**
     * The best first. A stream gives all of its own; a video in several files, one each. Of a file
     * and a stream of the same picture (its height, frame rate and kind) the file stays: its size is
     * known, and it is saved as it is. Of two streams (HLS and DASH, as players often have both) the
     * first one's. [standingFor] finds what stands for one that was left out.
     */
    fun of(sources: List<KnownSource>): List<VideoOption> {
        val all = sources.flatMap { source ->
            when (val outcome = source.outcome) {
                is ProbeOutcome.Stream -> outcome.info.qualities.mapIndexed { i, q ->
                    // The kind has a place of its own.
                    VideoOption(source.url, i, q.label.removeSuffix(" · ${q.codec}"), q.height, outcome.info.shownBytes(q), approximate = true, q.frameRate, q.codec)
                }
                is ProbeOutcome.Success -> listOf(file(source, outcome.result.totalBytes))
                // Not checked, or not to be had now: still one to pick when the video comes in others too.
                else -> listOf(file(source, bytes = null))
            }
        }
        if (sources.size < 2) return all
        val (streams, files) = all.partition { it.approximate }
        val kept = files.toMutableList()
        for ((_, own) in streams.groupBy { it.url }) kept += own.filterNot { stream -> kept.any { samePicture(it, stream, own) } }
        return kept
            .sortedWith(compareByDescending<VideoOption> { it.height ?: 0 }.thenByDescending { StreamCodecs.frames(it.frameRate) ?: 0 }.thenByDescending { it.bytes ?: 0 })
            .let { options -> StreamCodecs.namingRates(options, { it.height }, { it.frameRate }, { it.label }, { o, label -> o.copy(label = label) }) }
            .let(::toldApart)
    }

    private fun file(source: KnownSource, bytes: Long?) = VideoOption(
        source.url, 0, source.label ?: source.height?.let { StreamCodecs.heightLabel(it, source.frameRate) }.orEmpty(), source.height, bytes,
        approximate = false, source.frameRate, source.codec,
    )

    /**
     * Whether [other] is the picture [stream] has, as far as both say. One that doesn't say its frame rate
     * or kind, beside a stream whose qualities ([own]) come in several at this height, could be any of them: not then.
     */
    private fun samePicture(other: VideoOption, stream: VideoOption, own: List<VideoOption>): Boolean {
        if (other.height == null || other.height != stream.height) return false
        fun <T : Any> matches(of: (VideoOption) -> T?): Boolean {
            val a = of(other)
            val b = of(stream)
            return if (a != null && b != null) a == b else own.filter { it.height == stream.height }.mapNotNull(of).distinct().size < 2
        }
        return matches { StreamCodecs.frames(it.frameRate) } && matches { it.codec }
    }

    /** The one of [options] that is the quality at [index] of [qualities], of the stream at [url], or stands for it (see [of]). */
    fun standingFor(options: List<VideoOption>, url: String, qualities: List<StreamQuality>, index: Int): VideoOption? {
        options.firstOrNull { it.url == url && it.index == index }?.let { return it }
        val quality = qualities.getOrNull(index)?.takeIf { it.height != null } ?: return null
        return options.filter { it.height == quality.height }
            .maxByOrNull { (if (StreamCodecs.frames(it.frameRate) == StreamCodecs.frames(quality.frameRate)) 2 else 0) + (if (it.codec == quality.codec) 1 else 0) }
    }

    /**
     * The one of [options] to save when a picture no higher than [maxHeight] is wanted: the highest that
     * fits, else the lowest there is (as [com.tailrace.app.engine.stream.StreamQualities.upTo]). The best without a limit.
     */
    fun upTo(options: List<VideoOption>, maxHeight: Int?): VideoOption? {
        val heights = options.mapNotNull { o -> o.height?.takeIf { it > 0 } }
        if (maxHeight == null || heights.isEmpty()) return options.firstOrNull()
        val height = heights.filter { it <= maxHeight }.maxOrNull() ?: heights.min()
        return options.first { it.height == height }
    }

    /** Files of one quality and codec, or of none that is known, are told apart by the kind of file ("1080p WEBM"). */
    private fun toldApart(options: List<VideoOption>): List<VideoOption> {
        val shared = options.groupingBy { it.label to it.codec }.eachCount().filterValues { it > 1 }.keys
        return options.map { option ->
            val kind = option.url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").uppercase()
            if (option.label to option.codec !in shared && option.label.isNotEmpty() || option.approximate || kind.length !in 2..4) option else option.copy(label = "${option.label} $kind".trim())
        }
    }

    /** The place in [qualities] of [old], read again: by its playlist (its query, a token, may be new), else by what it is called. */
    fun same(old: StreamQuality, qualities: List<StreamQuality>): Int? {
        val path = old.videoUrl.substringBefore('?')
        val byAddress = qualities.withIndex().filter { it.value.videoUrl.substringBefore('?') == path }
        // One address for all of them (told apart by the query alone) says nothing.
        byAddress.singleOrNull()?.let { return it.index }
        return qualities.indexOfFirst { it.label == old.label && it.height == old.height && it.codecs == old.codecs }.takeIf { it >= 0 }
            ?: qualities.indexOfFirst { it.label == old.label && it.height == old.height }.takeIf { it >= 0 }
    }
}
