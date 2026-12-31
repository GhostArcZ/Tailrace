package com.tailrace.app.engine.stream

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A master playlist's choice of quality. [url] is its media playlist, already resolved. */
data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val width: Int?,
    val height: Int?,
    val codecs: String?,
    val frameRate: Double?,
    /** The `AUDIO` group whose renditions carry this variant's sound, when it is a separate track. */
    val audioGroup: String?,
)

/** An `EXT-X-MEDIA` entry. [url] is null when the sound is part of the variant itself. */
data class HlsRendition(
    val type: String,
    val groupId: String,
    val name: String?,
    val language: String?,
    val url: String?,
    val isDefault: Boolean,
)

sealed interface HlsPlaylist {
    data class Master(val variants: List<HlsVariant>, val renditions: List<HlsRendition>) : HlsPlaylist

    data class Media(
        val init: StreamPart?,
        val parts: List<StreamPart>,
        /** False for a live playlist, which has no end. */
        val ended: Boolean,
        val container: StreamContainer,
        val refusal: StreamRefusal?,
    ) : HlsPlaylist {
        val durationSec: Double get() = parts.sumOf { it.durationSec }
    }
}

/** Reads HLS playlists (RFC 8216). Pure text in, a model out: [baseUrl] is where the text came from. */
object HlsParser {
    fun looksLikePlaylist(text: String): Boolean = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")

    /** Null when [text] isn't a playlist at all. */
    fun parse(text: String, baseUrl: String): HlsPlaylist? {
        if (!looksLikePlaylist(text)) return null
        // Every line becomes an object, and every line without a tag a part: a playlist of millions
        // of two-byte lines (read by the Browser tab without being asked) must not fill the memory.
        // Counted as the lines are split (at \n, \r\n or a lone \r), so nothing past the limit is kept.
        val lines = ArrayList<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            if (lines.size == MAX_LINES) {
                return tooLarge()
            }
            lines += line
        }
        val budget = ManifestBudget(MAX_LINES.toLong())
        return try {
            if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) parseMaster(lines, baseUrl, budget) else parseMedia(lines, baseUrl, budget)
        } catch (e: ManifestTooLarge) {
            tooLarge()
        }
    }

    private fun tooLarge() = HlsPlaylist.Media(null, emptyList(), ended = true, StreamContainer.TRANSPORT_STREAM, StreamRefusal.UNSUPPORTED)

    private fun parseMaster(lines: List<String>, baseUrl: String, budget: ManifestBudget): HlsPlaylist.Master {
        val base = baseUrl.toHttpUrlOrNull()
        val variants = mutableListOf<HlsVariant>()
        val renditions = mutableListOf<HlsRendition>()
        var pending: Map<String, String>? = null
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-STREAM-INF:") -> pending = attributes(line.substringAfter(':'))
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val a = attributes(line.substringAfter(':'))
                    renditions += HlsRendition(
                        type = a["TYPE"].orEmpty(),
                        groupId = a["GROUP-ID"].orEmpty(),
                        name = a["NAME"],
                        language = a["LANGUAGE"],
                        url = a["URI"]?.let { resolve(base, it) }?.let(budget::address),
                        isDefault = a["DEFAULT"].equals("YES", ignoreCase = true),
                    )
                }
                !line.startsWith("#") && pending != null -> {
                    val a = pending
                    pending = null
                    val resolution = a["RESOLUTION"]?.split('x', 'X')
                    variants += HlsVariant(
                        url = resolve(base, line)?.let(budget::address) ?: continue,
                        bandwidth = a["BANDWIDTH"]?.toLongOrNull() ?: a["AVERAGE-BANDWIDTH"]?.toLongOrNull() ?: 0,
                        width = resolution?.getOrNull(0)?.toIntOrNull(),
                        height = resolution?.getOrNull(1)?.toIntOrNull(),
                        codecs = a["CODECS"],
                        // Many leave it out, and say it in the quality's name or address ("1080p60").
                        frameRate = a["FRAME-RATE"]?.toDoubleOrNull()
                            ?: listOf(a["NAME"], a["VIDEO"], line.substringBefore('?')).firstNotNullOfOrNull(StreamCodecs::saidFrameRate),
                        audioGroup = a["AUDIO"],
                    )
                }
            }
        }
        return HlsPlaylist.Master(variants, renditions)
    }

    private fun parseMedia(lines: List<String>, baseUrl: String, budget: ManifestBudget): HlsPlaylist.Media {
        var sequence = 0L
        var ended = false
        var iFramesOnly = false
        // A VOD playlist never changes: complete even when a server leaves out its end marker.
        var vod = false
        var refusal: StreamRefusal? = null
        // The initialization part the pieces that follow go with, and all there are: see [withTheirInits].
        var init: StreamPart? = null
        var hasInits = false
        val inits = ArrayList<StreamPart?>()
        var key: StreamKey? = null
        // Keys given one after another are for the same pieces, each for another kind of player: one
        // the app can use is enough, whatever stands beside it.
        var onlyLicensed = false
        var inKeys = false
        var duration = 0.0
        var discontinuity = false
        var range: Pair<Long?, Long>? = null // offset (null = continue), length
        // Where the previous byte range of a file ended: `EXT-X-BYTERANGE` without an offset carries on from it.
        val rangeEnds = HashMap<String, Long>()
        val parts = mutableListOf<StreamPart>()
        // Parts the stream itself says are missing (EXT-X-GAP): players jump over them, and so does the download.
        var gap = false
        var gaps = 0
        var gapSec = 0.0
        val base = baseUrl.toHttpUrlOrNull()

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0
                line.startsWith("#EXT-X-ENDLIST") -> ended = true
                line.startsWith("#EXT-X-PLAYLIST-TYPE:") -> vod = line.substringAfter(':').trim().equals("VOD", ignoreCase = true)
                line.startsWith("#EXT-X-I-FRAMES-ONLY") -> iFramesOnly = true
                line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE") -> Unit
                line.startsWith("#EXT-X-DISCONTINUITY") -> discontinuity = true
                line.startsWith("#EXT-X-GAP") -> gap = true
                line.startsWith("#EXTINF:") -> duration = seconds(line.substringAfter(':').substringBefore(',').trim())
                // Left out, each part would be all of the file its piece is in.
                line.startsWith("#EXT-X-BYTERANGE:") -> range = byteRange(line.substringAfter(':').trim()).also { if (it == null) refusal = StreamRefusal.UNSUPPORTED }
                line.startsWith("#EXT-X-KEY:") -> {
                    val a = attributes(line.substringAfter(':'))
                    val method = a["METHOD"].orEmpty().uppercase()
                    val format = a["KEYFORMAT"] ?: "identity"
                    if (!inKeys) {
                        inKeys = true
                        key = null
                        onlyLicensed = false
                    }
                    when {
                        method == "NONE" -> {
                            key = null
                            onlyLicensed = false
                        }
                        method == "AES-128" && format.equals("identity", ignoreCase = true) -> {
                            val uri = a["URI"]?.let { resolve(base, it) }?.let(budget::address)
                            val iv = a["IV"]?.let(::hex)
                            // With another IV than the one meant, the start of every piece would come out damaged.
                            if (uri == null || iv == null && a["IV"] != null) refusal = StreamRefusal.UNSUPPORTED else key = StreamKey(uri, iv)
                        }
                        // SAMPLE-AES, or a key format (FairPlay, Widevine) that needs a licence server.
                        else -> onlyLicensed = true
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val a = attributes(line.substringAfter(':'))
                    val uri = a["URI"]?.let { resolve(base, it) }?.let(budget::address) ?: continue
                    val r = a["BYTERANGE"]?.let(::byteRange)
                    // Left out, all of the file would be taken for it.
                    if (a["BYTERANGE"] != null && (r == null || r.second == 0L)) refusal = StreamRefusal.UNSUPPORTED
                    if (key == null && onlyLicensed) refusal = StreamRefusal.PROTECTED
                    // A map's range without an offset starts at the first byte (RFC 8216, 4.3.2.5); it never carries on.
                    val map = StreamPart(uri, 0.0, offset = r?.let { it.first ?: 0L }, length = r?.second, key = key, sequence = sequence)
                    // Said again (after a break, or with a new key), it is still the same one.
                    init = inits.firstOrNull { it != null && it.url == map.url && it.offset == map.offset } ?: map
                    hasInits = true
                }
                !line.startsWith("#") -> {
                    inKeys = false
                    if (key == null && onlyLicensed) refusal = StreamRefusal.PROTECTED
                    // One without an address that can be asked is missing, like one said to be.
                    val uri = resolve(base, line)?.let(budget::address)
                    if (uri == null) gap = true
                    var offset: Long? = null
                    var length: Long? = null
                    val r = range
                    if (r != null && uri != null) {
                        val start = r.first ?: rangeEnds[uri] ?: 0L
                        offset = start
                        length = r.second
                        // Where no file goes on to.
                        if (start > Long.MAX_VALUE - r.second) refusal = StreamRefusal.UNSUPPORTED
                        rangeEnds[uri] = start + r.second
                    }
                    range = null
                    // Nothing can be asked for with a range of no bytes: servers send all of the file, or refuse.
                    if (gap || uri == null || length == 0L) {
                        // A break marked on it holds for the part after it.
                        gap = false
                        gaps++
                        gapSec += duration
                        duration = 0.0
                        continue
                    }
                    parts += StreamPart(uri, duration, offset, length, key, sequence + parts.size + gaps, discontinuity, skippedSec = gapSec)
                    inits += init
                    duration = 0.0
                    discontinuity = false
                }
            }
        }
        if (iFramesOnly && refusal == null) refusal = StreamRefusal.UNSUPPORTED
        if (parts.isEmpty() && refusal == null) refusal = StreamRefusal.UNSUPPORTED
        if (vod) ended = true
        if (!ended && refusal == null) refusal = StreamRefusal.LIVE
        val container = if (hasInits) StreamContainer.FRAGMENTED_MP4 else containerOf(parts)
        val first = inits.firstOrNull() ?: init.takeIf { parts.isEmpty() }
        return if (inits.all { it == first }) {
            HlsPlaylist.Media(first, parts, ended, container, refusal)
        } else {
            HlsPlaylist.Media(null, withTheirInits(parts, inits), ended, container, refusal)
        }
    }

    /**
     * A stream whose format changes on the way (an advert put in a show) has an initialization part for
     * each of its forms ([inits], by piece). Each run then starts with its own, and is a run of its own
     * where the form changes: the remuxer puts them end to end, as it does the periods of a DASH stream.
     */
    private fun withTheirInits(parts: List<StreamPart>, inits: List<StreamPart?>): List<StreamPart> = buildList {
        parts.forEachIndexed { i, part ->
            val init = inits[i]
            if (i > 0 && !part.discontinuity && init == inits[i - 1]) {
                add(part)
            } else {
                if (init != null) add(init.copy(discontinuity = i > 0, skippedSec = part.skippedSec))
                add(part.copy(discontinuity = i > 0 && init == null))
            }
        }
    }

    /** A fragmented MP4 has an initialization part or `.m4s`/`.mp4` pieces; anything else is a transport stream. */
    private fun containerOf(parts: List<StreamPart>): StreamContainer {
        val ext = parts.firstOrNull()?.url?.toHttpUrlOrNull()?.pathSegments?.lastOrNull()?.substringAfterLast('.', "")?.lowercase()
        return if (ext in setOf("m4s", "mp4", "m4v", "m4a", "cmfv", "cmfa")) StreamContainer.FRAGMENTED_MP4 else StreamContainer.TRANSPORT_STREAM
    }

    /** `length` or `length@offset`; null when that makes no range. */
    private fun byteRange(text: String): Pair<Long?, Long>? {
        val length = text.substringBefore('@').trim().toLongOrNull()?.takeIf { it >= 0 } ?: return null
        if ('@' !in text) return null to length
        return (text.substringAfter('@').trim().toLongOrNull()?.takeIf { it >= 0 && it <= Long.MAX_VALUE - length } ?: return null) to length
    }

    /** How long a part says it is; 0 when that is no length ("NaN", years). */
    private fun seconds(text: String): Double = text.toDoubleOrNull()?.takeIf { it > 0 && it <= MAX_PART_SECONDS } ?: 0.0

    /** `0x…` hex of an `IV`, left-padded to 16 bytes. */
    private fun hex(text: String): ByteArray? {
        val digits = text.removePrefix("0x").removePrefix("0X")
        if (digits.isEmpty() || digits.length > 32 || !digits.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        val padded = digits.padStart(32, '0')
        return ByteArray(16) { padded.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** `KEY=value,KEY="quoted, with commas"` into a map of upper-case keys. */
    fun attributes(text: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        while (i < text.length) {
            val eq = text.indexOf('=', i)
            if (eq < 0) break
            val name = text.substring(i, eq).trim().uppercase()
            i = eq + 1
            while (i < text.length && text[i] == ' ') i++
            val value: String
            if (i < text.length && text[i] == '"') {
                val close = text.indexOf('"', i + 1).let { if (it < 0) text.length else it }
                value = text.substring(i + 1, close)
                // Up to the comma, whatever stands before it.
                i = text.indexOf(',', close + 1).let { if (it < 0) text.length else it + 1 }
            } else {
                val comma = text.indexOf(',', i).let { if (it < 0) text.length else it }
                value = text.substring(i, comma).trim()
                i = comma + 1
            }
            if (name.isNotEmpty()) result[name] = value
        }
        return result
    }

    /** The most lines (not counting empty ones) a playlist may have: a ten-hour video in two-second parts, three lines a part, is a fifth of it. */
    const val MAX_LINES = 300_000

    /** The longest a part can be: a whole day in one file. */
    private const val MAX_PART_SECONDS = 86_400.0

    /** [reference] against the address of the playlist it was read from; null if it isn't an http(s) address. */
    private fun resolve(base: HttpUrl?, reference: String): String? = base?.resolve(reference.trim())?.toString()
}
