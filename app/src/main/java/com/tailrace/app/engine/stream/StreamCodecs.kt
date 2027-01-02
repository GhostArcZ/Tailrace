package com.tailrace.app.engine.stream

import android.os.Build

/**
 * Which codecs the platform's muxer can save, and in which file: H.264, HEVC, or AV1 (Android 14+)
 * video with AAC sound in an MP4; VP8 or VP9 video with Opus or Vorbis sound in a WebM. The two don't mix.
 */
object StreamCodecs {
    private val mp4Video = listOf("avc1", "avc3", "hvc1", "hev1")
    private val mp4VideoAv1 = mp4Video + "av01"
    private val webmVideo = listOf("vp8", "vp08", "vp09", "vp9")
    private val mp4Audio = listOf("mp4a.40")
    private val webmAudio = listOf("opus", "vorbis")
    private val videoFamily = listOf("avc", "hvc", "hev", "dvh", "av01", "vp0", "vp9", "vp8")
    private val audioFamily = listOf("mp4a", "ac-3", "ec-3", "ac-4", "opus", "flac", "alac", "vorbis", "mp3")

    /** Android 14 (API 34) added AV1 support to MediaMuxer's MP4 writer. */
    val defaultAllowAv1: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** Whether [codecs] lists any video codec (used to tell video streams from audio-only ones). */
    fun hasVideoCodec(codecs: String): Boolean = list(codecs).any { c -> videoFamily.any { c.startsWith(it) } }

    /** The file a stream is saved as. */
    enum class Container(val extension: String) { MP4("mp4"), WEBM("webm") }

    private fun list(codecs: String) = codecs.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    /**
     * The file a `CODECS` list can be saved in: every video and audio codec of it in one family.
     * Null when it can't be saved. Codecs of other kinds (subtitles) are ignored, and a missing list
     * is taken for an MP4: what it really holds is found out at the remux, as before.
     */
    fun containerOf(codecs: String?, allowAv1: Boolean = defaultAllowAv1): Container? {
        if (codecs.isNullOrBlank()) return Container.MP4
        // "mp4a" alone doesn't say which sound it is. It is AAC nearly always, and the remux finds out.
        val media = list(codecs).filter { c -> c != "mp4a" && (videoFamily.any { c.startsWith(it) } || audioFamily.any { c.startsWith(it) }) }
        if (media.isEmpty()) return Container.MP4
        fun all(video: List<String>, audio: List<String>) = media.all { c -> video.any { c.startsWith(it) } || audio.any { c.startsWith(it) } }
        val mp4 = if (allowAv1) mp4VideoAv1 else mp4Video
        return when {
            all(mp4, mp4Audio) -> Container.MP4
            all(webmVideo, webmAudio) -> Container.WEBM
            else -> null
        }
    }

    fun supported(codecs: String?, allowAv1: Boolean = defaultAllowAv1): Boolean = containerOf(codecs, allowAv1) != null

    /** What the picture in a `CODECS` list is encoded with, as people know it: "AV1", "H.265", "H.264", "VP9"; null when it doesn't say. */
    fun videoCodec(codecs: String?): String? = codecs?.let(::list)?.firstNotNullOfOrNull { c -> codecNames.firstOrNull { (start, _) -> c.startsWith(start) }?.second }

    /** By how they begin in a manifest or an MP4 (Dolby Vision is H.265, H.264 or AV1 underneath), and in a WebM (`V_…`). */
    private val codecNames = listOf(
        "av01" to "AV1", "dav1" to "AV1", "v_av1" to "AV1",
        "hvc1" to "H.265", "hev1" to "H.265", "dvh1" to "H.265", "dvhe" to "H.265", "v_mpegh/iso/hevc" to "H.265",
        "avc1" to "H.264", "avc3" to "H.264", "dva1" to "H.264", "dvav" to "H.264", "v_mpeg4/iso/avc" to "H.264",
        "vp09" to "VP9", "vp9" to "VP9", "v_vp9" to "VP9",
        "vp08" to "VP8", "vp8" to "VP8", "v_vp8" to "VP8",
    )

    /**
     * The label of a picture quality: its height, and its frame rate when that is high ("720p60"),
     * so a 60 fps version is told from a 30 fps one of the same size, as video sites show it.
     */
    fun heightLabel(height: Int, frameRate: Double?): String {
        val fps = frames(frameRate)?.takeIf { it >= HIGH_FRAME_RATE }
        return if (fps != null) "${height}p$fps" else "${height}p"
    }

    /** From 48 fps up a frame rate is named (48, 50, 59.94, 60); below it, 24 to 30 is the norm. */
    private const val HIGH_FRAME_RATE = 48

    /** [frameRate] as it is called: 59.94 is 60, and so is a file's 59.2 with a few pictures left out. Null when it makes no sense. */
    fun frames(frameRate: Double?): Int? {
        if (frameRate == null || !frameRate.isFinite() || frameRate < 1 || frameRate > MAX_FRAME_RATE) return null
        return USUAL_RATES.firstOrNull { Math.abs(frameRate - it) <= it * 0.015 } ?: Math.round(frameRate).toInt()
    }

    private val USUAL_RATES = listOf(24, 25, 30, 48, 50, 60, 90, 100, 120, 144, 240)
    private const val MAX_FRAME_RATE = 1000

    /** The frame rate a name or an address tells ("1080p60", "720p-50fps"), for a video that doesn't say it itself. */
    fun saidFrameRate(text: String?): Double? = text?.let { saidRate.find(it) }
        ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.toDoubleOrNull()?.takeIf { it in 24.0..240.0 }

    private val saidRate = Regex("(?i)(?<!\\d)\\d{3,4}p(\\d{2,3})(?![\\da-z])|(?<![\\da-z])(?:\\d{3,4}p[ ._-]?)?(\\d{2,3})[ ._-]?fps(?![a-z])")

    /**
     * [items] whose height comes in more than one frame rate, each with its rate in the label
     * ("1080p60" and "1080p30", not a bare "1080p" beside it).
     */
    fun <T> namingRates(items: List<T>, height: (T) -> Int?, frameRate: (T) -> Double?, label: (T) -> String, relabel: (T, String) -> T): List<T> {
        val mixed = items.filter { height(it) != null }.groupBy(height).filterValues { all -> all.mapNotNullTo(HashSet()) { frames(frameRate(it)) }.size > 1 }.keys
        return items.map { item ->
            val plain = height(item)?.takeIf { it in mixed }?.let { "${it}p" }
            val fps = frames(frameRate(item))
            val said = label(item)
            if (plain == null || fps == null || !said.startsWith(plain) || said.getOrNull(plain.length)?.isDigit() == true) item else relabel(item, plain + fps + said.removePrefix(plain))
        }
    }

    /**
     * Qualities that would share a label told apart: by their frame rate, else by how they are
     * encoded ("1080p · AV1"), else by their bit rate ("1080p · 6.0 Mbps").
     */
    fun distinctLabels(qualities: List<StreamQuality>): List<StreamQuality> {
        val named = namingRates(qualities, { it.height }, { it.frameRate }, { it.label }, { q, label -> q.copy(label = label) })
        val alike = named.groupBy { it.label }
        return named.map { q ->
            val same = alike.getValue(q.label)
            when {
                same.size < 2 -> q
                q.codec != null && same.all { it.codec != null } && same.count { it.codec == q.codec } == 1 -> q.copy(label = "${q.label} · ${q.codec}")
                q.bandwidth > 0 -> q.copy(label = "${q.label} · %.1f Mbps".format(java.util.Locale.US, q.bandwidth / 1_000_000.0))
                else -> q
            }
        }
    }
}
