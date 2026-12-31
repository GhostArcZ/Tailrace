package com.tailrace.app.engine.stream

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil

/** One quality or track of a DASH manifest, with the files it is made of. */
data class DashRepresentation(
    val id: String,
    val kind: TrackKind,
    val mimeType: String?,
    val codecs: String?,
    val bandwidth: Long,
    val width: Int?,
    val height: Int?,
    /** Frames a second, when the manifest says (`frameRate`, "25" or "30000/1001"). */
    val frameRate: Double? = null,
    val language: String?,
    val init: StreamPart?,
    val parts: List<StreamPart>,
    /** For sound, how likely it is the one meant to be heard: 0 the main track, 1 not said, 2 a dub, a commentary or a description. */
    val soundRank: Int = 1,
) {
    val durationSec: Double get() = parts.sumOf { it.durationSec }
}

/** One WebVTT subtitle track parsed from a DASH manifest (single file, segmented, or multi-period). */
data class DashSubtitleTrack(
    val id: String,
    val label: String,
    val language: String?,
    val parts: List<StreamPart>,
)

/** [refusal] is set when the stream can't be saved; [representations] holds what could be read. */
data class DashManifest(
    val durationSec: Double,
    val representations: List<DashRepresentation>,
    val refusal: StreamRefusal?,
    /** WebVTT subtitle tracks the manifest offers (single-file, segmented, or multi-period). */
    val subtitles: List<SubtitleTrack> = emptyList(),
    /** Full per-segment subtitle definitions keyed by [DashSubtitleTrack.id] for segmented/multi-period tracks. */
    val subtitleTracks: List<DashSubtitleTrack> = emptyList(),
    /** The files of qualities left out for being protected, while others can be saved. */
    val leftOut: Set<String> = emptySet(),
)

/** Reads MPEG-DASH manifests (ISO/IEC 23009-1), the on-demand and live-profile forms, of one period or several. */
object DashParser {
    fun looksLikeManifest(text: String): Boolean = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').let { it.startsWith("<") && ROOT.containsMatchIn(it.take(4000)) }

    /** Null when [text] isn't a manifest. */
    fun parse(text: String, baseUrl: String): DashManifest? {
        if (!looksLikeManifest(text)) return null
        // A manifest has no use for a document type, and an entity-expanding one is an attack.
        if ("<!DOCTYPE" in text || "<!ENTITY" in text) return DashManifest(0.0, emptyList(), StreamRefusal.UNSUPPORTED)
        // The document is built in memory, many times its size as text: a huge one is refused, not read.
        if (text.length > MAX_CHARS) return DashManifest(0.0, emptyList(), StreamRefusal.UNSUPPORTED)
        // Android builds the document by calling itself for each level: thousands of them, one inside
        // the other, would end the app. And each element, however short, is an object of a hundred bytes.
        if (isTooDeep(text)) return DashManifest(0.0, emptyList(), StreamRefusal.UNSUPPORTED)
        val root = try {
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false; isExpandEntityReferences = false }
            // As text, the way it was looked at above: from bytes, it could name an encoding of its own to be read in.
            factory.newDocumentBuilder().parse(InputSource(StringReader(text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')))).documentElement
        } catch (e: Exception) {
            return null
        }
        if (!root.isNamed("MPD")) return null
        if (root.getAttribute("type").equals("dynamic", ignoreCase = true)) return DashManifest(0.0, emptyList(), StreamRefusal.LIVE)
        val periods = root.children("Period")
        if (periods.isEmpty()) return DashManifest(0.0, emptyList(), StreamRefusal.UNSUPPORTED)
        // When each period starts (ISO/IEC 23009-1 5.3.2.1): its own start, else 0 for the first,
        // else where the one before it ends (its start plus its duration).
        val total = seconds(root.getAttribute("mediaPresentationDuration"))
        val ownDurations = periods.map { seconds(it.getAttribute("duration")) }
        val starts = ArrayList<Double?>(periods.size)
        periods.forEachIndexed { i, period ->
            starts += seconds(period.getAttribute("start"))
                ?: if (i == 0) 0.0 else starts[i - 1]?.let { start -> ownDurations[i - 1]?.let { start + it } }
        }
        // How long each period is: its own duration, else up to the next one's start, else (the
        // last) up to the end of the whole presentation.
        val durations = periods.indices.map { i ->
            val start = starts[i]
            val toNext = starts.getOrNull(i + 1)?.let { next -> start?.let { next - it } }
            val toEnd = if (i == periods.lastIndex) total?.let { t -> start?.let { t - it } } else null
            val known = ownDurations[i] ?: toNext ?: toEnd ?: listedLength(periods[i])
            known?.takeIf { it > 0 } ?: return DashManifest(0.0, emptyList(), StreamRefusal.UNSUPPORTED)
        }
        val duration = durations.sum()

        val mpdBase = resolve(baseUrl, root.children("BaseURL").firstOrNull()?.text())
        var refusal: StreamRefusal? = null
        val perPeriod = mutableListOf<List<DashRepresentation>>()
        val lockedPerPeriod = mutableListOf<List<DashRepresentation>>()
        val subtitlesPerPeriod = mutableListOf<List<DashSubtitleTrack>>()
        // One budget for the whole manifest: a template on the adaptation set is expanded once per representation.
        val budget = ManifestBudget(MAX_PARTS)
        try {
            periods.forEachIndexed { i, period ->
                val base = resolve(mpdBase, period.children("BaseURL").firstOrNull()?.text())
                val reps = mutableListOf<DashRepresentation>()
                val locked = mutableListOf<DashRepresentation>()
                var anyLocked = false
                val periodSubs = mutableListOf<DashSubtitleTrack>()
                for (set in period.children("AdaptationSet")) {
                    // Fast-forward pictures (DASH-IF trick mode): key frames only, about one a second. Saved,
                    // they play as a slide show; players use them for seeking previews only.
                    if (set.isTrickMode()) continue
                    val setBase = resolve(base, set.children("BaseURL").firstOrNull()?.text())
                    subtitleOf(set, period, setBase, durations[i], budget)?.let { periodSubs += it }
                    for (rep in set.children("Representation")) {
                        val isLocked = set.hasProtection() || rep.hasProtection()
                        anyLocked = anyLocked || isLocked
                        representation(rep, set, period, setBase, durations[i], budget)?.let { if (isLocked) locked += it else reps += it }
                    }
                }
                // A trailer or the low qualities can be free beside protected ones. Without a picture
                // or any sound that can be read, though, what is left isn't the video.
                if (anyLocked && reps.isEmpty() || locked.any { l -> reps.none { it.kind == l.kind } }) refusal = StreamRefusal.PROTECTED
                perPeriod += toldApart(reps)
                lockedPerPeriod += locked
                subtitlesPerPeriod += periodSubs
            }
        } catch (e: ManifestTooLarge) {
            return DashManifest(duration, emptyList(), StreamRefusal.UNSUPPORTED)
        }
        val free = if (perPeriod.size == 1) perPeriod.single() else joinPeriods(perPeriod)
        val locked = lockedPerPeriod.flatten()
        val reps = if (refusal == null) free else free + locked
        val joinedSubs = if (subtitlesPerPeriod.size == 1) subtitlesPerPeriod.single() else joinSubtitlePeriods(subtitlesPerPeriod, durations)
        val manifestLink = baseUrl.substringBefore('#')
        val subtitles = joinedSubs.map { track ->
            if (track.parts.size == 1 && track.parts.single().let { it.offset == null && it.length == null && it.skippedSec == 0.0 }) {
                SubtitleTrack(track.label, track.language, track.parts.single().url, playlist = false)
            } else {
                SubtitleTrack(track.label, track.language, StreamAddress.withSubtitle(manifestLink, track.id), playlist = true)
            }
        }.distinctBy { it.url }
        if (refusal == null && reps.isEmpty()) refusal = StreamRefusal.UNSUPPORTED
        val leftOut = if (refusal == null) locked.flatMapTo(HashSet()) { r -> listOfNotNull(r.init?.url) + r.parts.map { it.url } } else emptySet()
        return DashManifest(duration, reps, refusal, subtitles, joinedSubs, leftOut)
    }

    /**
     * A quality is found again by its id, which is meant to be its own in the whole period. Where two of a
     * kind share one all the same, the later ones get a number: else the first would be saved for all of them.
     */
    private fun toldApart(reps: List<DashRepresentation>): List<DashRepresentation> {
        val seen = HashMap<Pair<TrackKind, String>, Int>()
        return reps.map { rep ->
            val n = seen.merge(rep.kind to rep.id, 1, Int::plus)!!
            if (n == 1) rep else rep.copy(id = "${rep.id}~$n")
        }
    }

    /** How long [period] is by the segments it lists, for a manifest that says it nowhere else. */
    private fun listedLength(period: Element): Double? = period.children("AdaptationSet").mapNotNull { set ->
        val levels = listOfNotNull(set.children("Representation").firstOrNull(), set, period)
        val template = levels.mapNotNull { level -> (level.children("SegmentTemplate") + level.children("SegmentList")).firstOrNull() }
        val segments = template.child("SegmentTimeline")?.children("S") ?: return@mapNotNull null
        var sum = 0.0
        for (s in segments) {
            val d = s.getAttribute("d").toLongOrNull()?.takeIf { it > 0 } ?: continue
            // Repeated up to the end of the period: that is what isn't known.
            val r = (s.getAttribute("r").toIntOrNull() ?: 0).takeIf { it >= 0 } ?: return@mapNotNull null
            sum += d * (r + 1.0)
        }
        (sum / timescale(template)).takeIf { it > 0 && it <= MAX_SECONDS }
    }.maxOrNull()

    /** A text adaptation set of WebVTT subtitles (single file, SegmentTemplate, or SegmentList). */
    private fun subtitleOf(set: Element, period: Element, setBase: String?, periodSec: Double, budget: ManifestBudget): DashSubtitleTrack? {
        val rep = set.children("Representation").firstOrNull()
        fun attr(name: String): String? = rep?.getAttribute(name)?.ifEmpty { null } ?: set.getAttribute(name).ifEmpty { null }
        val mime = attr("mimeType")
        val codecs = attr("codecs")
        val contentType = set.getAttribute("contentType")
        val vtt = mime == "text/vtt" ||
            (codecs == "wvtt" && (mime?.startsWith("text/") == true || contentType == "text"))
        if (!vtt) return null
        val repBase = resolve(setBase, rep?.children("BaseURL")?.firstOrNull()?.text())?.let(budget::address) ?: return null
        val repId = rep?.getAttribute("id")?.ifEmpty { null }
        val lang = set.getAttribute("lang").ifEmpty { null }
        val label = set.children("Label").firstOrNull()?.text()?.ifBlank { null } ?: lang.orEmpty()
        // Part of the subtitles' own address, so never empty.
        val id = repId ?: lang ?: label.ifEmpty { "Subtitles" }
        val bandwidth = rep?.getAttribute("bandwidth")?.toLongOrNull() ?: 0L

        val parts = segments(listOfNotNull(rep, set, period), id, bandwidth, repBase, periodSec, budget).second
        if (parts.isEmpty()) return null
        return DashSubtitleTrack(id, label, lang, parts)
    }

    /**
     * Joins WebVTT subtitle tracks across multiple periods by language or id. Their times start over
     * with each period, which is marked as a break, and a period without the track is counted.
     */
    private fun joinSubtitlePeriods(periods: List<List<DashSubtitleTrack>>, durations: List<Double>): List<DashSubtitleTrack> {
        val byKey = LinkedHashMap<String, MutableList<Pair<Int, DashSubtitleTrack>>>()
        periods.forEachIndexed { i, period ->
            for (track in period) {
                val key = track.language?.lowercase() ?: track.id
                byKey.getOrPut(key) { mutableListOf() }.add(i to track)
            }
        }
        return byKey.values.map { chain ->
            val first = chain.first().second
            // Two alike in one period (captions beside subtitles): one of them, or their lines would double.
            val each = chain.distinctBy { it.first }
            var given = 0.0
            DashSubtitleTrack(
                id = first.id,
                label = first.label,
                language = first.language,
                parts = each.flatMap { (i, track) ->
                    val skipped = (durations.take(i).sum() - given).coerceAtLeast(0.0)
                    given += track.parts.sumOf { it.durationSec }
                    track.parts.mapIndexed { j, part -> part.copy(discontinuity = j == 0 && i > 0, skippedSec = skipped) }
                },
            )
        }
    }

    /**
     * Several periods (an advert put in a show, chapters) played one after another, as one track
     * each: a representation of the longest period (the show) is followed through every period by
     * the one with its id, else the nearest picture height or sound rate in the same family of file.
     * Each period starts a new run of its own timeline, headed by its own initialization part, as
     * an HLS discontinuity does; the remuxer puts the runs end to end. A representation that some
     * period has nothing like is left out.
     */
    private fun joinPeriods(periods: List<List<DashRepresentation>>): List<DashRepresentation> {
        val reference = periods.maxBy { reps -> reps.maxOfOrNull { it.durationSec } ?: 0.0 }
        fun family(r: DashRepresentation) = StreamCodecs.containerOf(r.codecs)
        fun match(rep: DashRepresentation, reps: List<DashRepresentation>): DashRepresentation? {
            val alike = reps.filter { it.kind == rep.kind && family(it) == family(rep) }
            return alike.firstOrNull { it.id == rep.id }
                ?: if (rep.kind == TrackKind.VIDEO) {
                    alike.minByOrNull { Math.abs((it.height ?: 0) - (rep.height ?: 0)) * 1_000_000L + Math.abs(it.bandwidth - rep.bandwidth) / 1_000 }
                } else {
                    alike.minWithOrNull(compareBy({ it.language != rep.language }, { Math.abs(it.soundRank - rep.soundRank) }, { Math.abs(it.bandwidth - rep.bandwidth) }))
                }
        }
        return reference.mapNotNull { rep ->
            val chain = periods.map { reps -> match(rep, reps) ?: return@mapNotNull null }
            val parts = chain.flatMapIndexed { k, r ->
                (listOfNotNull(r.init) + r.parts).mapIndexed { j, part -> if (j == 0 && k > 0) part.copy(discontinuity = true) else part }
            }
            rep.copy(init = null, parts = parts)
        }
    }

    private fun representation(rep: Element, set: Element, period: Element, setBase: String?, periodSec: Double, budget: ManifestBudget): DashRepresentation? {
        fun attr(name: String): String? = rep.getAttribute(name).ifEmpty { set.getAttribute(name) }.ifEmpty { null }
        val mime = attr("mimeType")
        val codecs = attr("codecs")
        val kind = when {
            mime?.startsWith("video/") == true || set.getAttribute("contentType") == "video" -> TrackKind.VIDEO
            mime?.startsWith("audio/") == true || set.getAttribute("contentType") == "audio" -> TrackKind.AUDIO
            else -> return null
        }
        // Only what the platform can repackage: H.264/HEVC with AAC (saved as an MP4), VP8/VP9 with
        // Opus/Vorbis (saved as a WebM), delivered as fragmented MP4 or WebM pieces.
        if (mime != null && !mime.endsWith("/mp4") && !mime.endsWith("/webm")) return null
        if (!StreamCodecs.supported(codecs)) return null
        // Key frames only (codingDependency="false"): another form of the fast-forward pictures.
        if (attr("codingDependency").equals("false", ignoreCase = true)) return null
        val id = rep.getAttribute("id").ifEmpty { return null }
        val bandwidth = rep.getAttribute("bandwidth").toLongOrNull()?.takeIf { it > 0 } ?: 0
        val repBase = resolve(setBase, rep.children("BaseURL").firstOrNull()?.text())?.let(budget::address) ?: return null

        val (init, parts) = segments(listOf(rep, set, period), id, bandwidth, repBase, periodSec, budget)
        if (parts.isEmpty()) return null
        return DashRepresentation(
            id = id,
            kind = kind,
            mimeType = mime,
            codecs = codecs,
            bandwidth = bandwidth,
            width = attr("width")?.toIntOrNull(),
            height = attr("height")?.toIntOrNull(),
            frameRate = attr("frameRate")?.let(::frameRate) ?: StreamCodecs.saidFrameRate(id),
            language = set.getAttribute("lang").ifEmpty { null },
            init = init,
            parts = parts,
            soundRank = set.soundRank(),
        )
    }

    /** See [DashRepresentation.soundRank]: from its roles, and from being a description for who can't see the picture. */
    private fun Element.soundRank(): Int {
        val roles = children("Role").filter { it.getAttribute("schemeIdUri") == ROLE }.map { it.getAttribute("value").lowercase() }
        return when {
            children("Accessibility").isNotEmpty() || roles.any { it in OTHER_SOUND } -> 2
            "main" in roles -> 0
            else -> 1
        }
    }

    /** A `frameRate` attribute: a whole number or a fraction ("30000/1001"). */
    private fun frameRate(value: String): Double? {
        val (num, den) = value.split('/').let { it[0].toDoubleOrNull() to (it.getOrNull(1)?.toDoubleOrNull() ?: 1.0) }
        return if (num != null && den > 0) num / den else null
    }

    private fun Element.isTrickMode(): Boolean =
        (children("EssentialProperty") + children("SupplementalProperty")).any { it.getAttribute("schemeIdUri") == TRICK_MODE }

    /**
     * The files a representation is made of. [levels] are the elements that may say so, the nearest
     * first: the representation, its adaptation set, the period. The nearest one that says anything
     * decides the form; what it leaves out comes from the same form further out (ISO/IEC 23009-1 5.3.9.1).
     */
    private fun segments(levels: List<Element>, id: String, bandwidth: Long, base: String, periodSec: Double, budget: ManifestBudget): Pair<StreamPart?, List<StreamPart>> {
        fun all(name: String) = levels.mapNotNull { it.children(name).firstOrNull() }
        val form = levels.firstNotNullOfOrNull { level -> FORMS.firstOrNull { level.children(it).isNotEmpty() } }
        return when (form) {
            "SegmentTemplate" -> fromTemplate(all(form), id, bandwidth, base, periodSec, budget)
            "SegmentList" -> fromList(all(form), base, periodSec, budget)
            // A BaseURL only, or a SegmentBase: one file with everything in it, an index too.
            else -> {
                budget.take(1)
                null to listOf(StreamPart(base, periodSec, wholeFile = true))
            }
        }
    }

    /** The first of these elements that has the attribute; empty when none does. */
    private fun List<Element>.attr(name: String): String = firstNotNullOfOrNull { it.getAttribute(name).ifEmpty { null } }.orEmpty()

    private fun List<Element>.child(name: String): Element? = firstNotNullOfOrNull { it.children(name).firstOrNull() }

    private fun fromTemplate(
        templates: List<Element>,
        id: String,
        bandwidth: Long,
        base: String,
        periodSec: Double,
        budget: ManifestBudget,
    ): Pair<StreamPart?, List<StreamPart>> {
        val startNumber = templates.attr("startNumber").toLongOrNull() ?: 1
        val media = templates.attr("media").ifEmpty { return null to emptyList() }
        val init = templates.attr("initialization").takeIf { it.isNotEmpty() }
            ?.let { resolve(base, expand(it, id, bandwidth, null, null)) }
            ?.let { StreamPart(it, 0.0) }
            ?: templates.child("Initialization")?.let { part(it, "sourceURL", "range", base, 0.0) }
        var lastMayBeMissing = false
        val entries = timeline(templates, periodSec, budget) ?: run {
            val timescale = timescale(templates)
            val d = templates.attr("duration").toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
            // Neither a timeline nor a duration: one segment is the whole period.
            val length = if (d == null) 1.0 else periodSec * timescale / d
            val count = wholeCount(length)
            lastMayBeMissing = count > 1 && length - (count - 1) <= MAYBE_MISSING
            budget.take(count)
            if (d == null) listOf(0L to periodSec) else List(count.toInt()) { i -> (i * d).toLong() to d / timescale }
        }
        val from = base.toHttpUrlOrNull()
        val parts = entries.mapIndexedNotNull { i, (time, sec) ->
            val url = resolve(from, expand(media, id, bandwidth, startNumber + i, time))?.let(budget::address) ?: return@mapIndexedNotNull null
            StreamPart(url, sec, sequence = startNumber + i, optional = lastMayBeMissing && i == entries.lastIndex)
        }
        return init to parts
    }

    /**
     * How many segments [length] (in segments) takes. A length in decimals rarely comes out even: a
     * hair over a whole number is that number, not one more segment, which doesn't exist.
     */
    private fun wholeCount(length: Double): Long = ceil(length - ROUNDING).toLong().coerceAtLeast(1)

    private fun timescale(levels: List<Element>): Double = levels.attr("timescale").toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() } ?: 1.0

    /** Each segment of a `SegmentTimeline`: when it starts, in media time, and how long it is in seconds. Null without one. */
    private fun timeline(levels: List<Element>, periodSec: Double, budget: ManifestBudget): List<Pair<Long, Double>>? {
        val segments = levels.child("SegmentTimeline")?.children("S") ?: return null
        val timescale = timescale(levels)
        val entries = mutableListOf<Pair<Long, Double>>()
        // The first segment starts at its t, or at 0 without one (ISO/IEC 23009-1, as players
        // read it): that is what $Time$ addresses are made of.
        val firstT = segments.firstOrNull()?.getAttribute("t")?.toLongOrNull()
        // Where the period starts in media time, for how far an endless repeat runs: the offset
        // given, or the first t. A recording of a live stream keeps the large clock it had, so
        // the period ends that far on. Without a first t the timeline itself starts at 0.
        val periodStart = if (firstT == null) 0L else levels.attr("presentationTimeOffset").toLongOrNull() ?: firstT
        val end = periodStart + periodSec * timescale
        var time = firstT ?: 0L
        for ((idx, s) in segments.withIndex()) {
            s.getAttribute("t").toLongOrNull()?.let { time = it }
            val d = s.getAttribute("d").toLongOrNull() ?: continue
            if (d <= 0) continue
            val r = s.getAttribute("r").toIntOrNull() ?: 0
            // ISO/IEC 23009-1 §5.3.9.6: r < 0 repeats until the next <S>'s start time t, or period end if last.
            val until = segments.getOrNull(idx + 1)?.getAttribute("t")?.toDoubleOrNull() ?: end
            val times = if (r >= 0) r.toLong() + 1 else wholeCount((until - time) / d)
            budget.take(times)
            repeat(times.toInt()) {
                entries += time to d / timescale
                time += d
            }
        }
        return entries
    }

    private fun fromList(lists: List<Element>, base: String, periodSec: Double, budget: ManifestBudget): Pair<StreamPart?, List<StreamPart>> {
        val init = lists.child("Initialization")?.let { part(it, "sourceURL", "range", base, 0.0) }
        val urls = lists.firstNotNullOfOrNull { l -> l.children("SegmentURL").ifEmpty { null } }.orEmpty()
        budget.take(urls.size.toLong())
        val lengths = timeline(lists, periodSec, budget)?.map { it.second }
        val each = lists.attr("duration").toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }?.let { it / timescale(lists) }
            // Not said: the period shared out evenly is what the size estimate can go by.
            ?: (periodSec / urls.size.coerceAtLeast(1))
        val from = base.toHttpUrlOrNull()
        val parts = urls.mapIndexedNotNull { i, s -> part(s, "media", "mediaRange", base, lengths?.getOrNull(i) ?: each, from)?.copy(sequence = i.toLong())?.also { budget.address(it.url) } }
        return init to parts
    }

    /** [parsedBase] is [base], read already. */
    private fun part(e: Element, urlAttr: String, rangeAttr: String, base: String, seconds: Double, parsedBase: HttpUrl? = base.toHttpUrlOrNull()): StreamPart? {
        val reference = e.getAttribute(urlAttr)
        val url = (if (reference.isBlank()) base else resolve(parsedBase, reference)) ?: return null
        val range = e.getAttribute(rangeAttr).split('-')
        val start = range.getOrNull(0)?.toLongOrNull()
        val end = range.getOrNull(1)?.toLongOrNull()
        return if (start != null && end != null && start >= 0 && end >= start && end < Long.MAX_VALUE) StreamPart(url, seconds, offset = start, length = end - start + 1) else StreamPart(url, seconds)
    }

    /** `$Number%05d$`, `$Time$`, `$RepresentationID$`, `$Bandwidth$` and `$$`. A width is filled with zeros, in hexadecimal (`%08x`) as well. */
    fun expand(template: String, id: String, bandwidth: Long, number: Long?, time: Long?): String =
        IDENTIFIER.replace(template) { m ->
            // No number is longer than this; one padded to a billion digits is an attack.
            val width = m.groupValues[2].let { if (it.length > 2) MAX_DIGITS else it.toIntOrNull() ?: 0 }.coerceAtMost(MAX_DIGITS)
            fun pad(v: Long) = when (m.groupValues[3]) {
                "x" -> v.toString(16)
                "X" -> v.toString(16).uppercase()
                "o" -> v.toString(8)
                else -> v.toString()
            }.padStart(width, '0')
            when (m.groupValues[1]) {
                "" -> "$"
                "RepresentationID" -> id
                "Bandwidth" -> pad(bandwidth)
                "Number" -> pad(number ?: 0)
                else -> pad(time ?: 0)
            }
        }

    /** ISO 8601 duration as seconds: `PT1H2M3.5S`, `P0Y0M0DT10S`. */
    fun seconds(text: String): Double? {
        val trimmed = text.trim()
        val m = DURATION.find(trimmed) ?: return null
        val (y, mo, d, h, min, s) = m.destructured
        val total = (y.toDoubleOrNull() ?: 0.0) * 365 * 86400 +
            (mo.toDoubleOrNull() ?: 0.0) * 30 * 86400 +
            (d.toDoubleOrNull() ?: 0.0) * 86400 +
            (h.toDoubleOrNull() ?: 0.0) * 3600 +
            (min.toDoubleOrNull() ?: 0.0) * 60 +
            (s.toDoubleOrNull() ?: 0.0)
        return total.takeIf { trimmed.length > 2 && it <= MAX_SECONDS }
    }

    /** Whether [text] puts more than [MAX_DEPTH] elements inside one another (a manifest needs about eight), or has more than [MAX_ELEMENTS]. */
    internal fun isTooDeep(text: String): Boolean {
        var depth = 0
        var elements = 0
        var at = text.indexOf('<')
        while (at >= 0) {
            val end = when {
                text.startsWith("<!--", at) -> text.indexOf("-->", at + 4)
                text.startsWith("<![CDATA[", at) -> text.indexOf("]]>", at + 9)
                text.startsWith("<?", at) -> text.indexOf("?>", at + 2)
                else -> tagEnd(text, at).also { end ->
                    if (text.startsWith("</", at)) {
                        depth--
                    } else {
                        elements++
                        if (end > 0 && text[end - 1] != '/') depth++
                    }
                }
            }
            if (depth > MAX_DEPTH || elements > MAX_ELEMENTS) return true
            if (end < 0) return false
            at = text.indexOf('<', end)
        }
        return false
    }

    /** Where the tag that starts at [from] ends: a ">" in the quotes of an attribute doesn't end it. */
    private fun tagEnd(text: String, from: Int): Int {
        var quote: Char? = null
        for (i in from until text.length) {
            val c = text[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '>' -> return i
            }
        }
        return -1
    }

    private fun resolve(base: String?, reference: String?): String? {
        val b = base ?: return null
        if (reference.isNullOrBlank()) return b
        return resolve(b.toHttpUrlOrNull(), reference)
    }

    /** For the many addresses resolved against one: it is read once. */
    private fun resolve(base: HttpUrl?, reference: String): String? = base?.resolve(reference.trim())?.toString()

    private fun Element.children(name: String): List<Element> {
        val out = mutableListOf<Element>()
        var n: Node? = firstChild
        while (n != null) {
            if (n is Element && n.isNamed(name)) out += n
            n = n.nextSibling
        }
        return out
    }

    /** Its name, with or without a prefix: some manifests say `<mpd:Period>`. */
    private fun Element.isNamed(name: String): Boolean = tagName.endsWith(name) && (tagName.length == name.length || tagName[tagName.length - name.length - 1] == ':')

    private fun Element.text(): String = textContent.trim()

    private fun Element.hasProtection(): Boolean = children("ContentProtection").isNotEmpty()

    private val ROOT = Regex("""<(?:[\w.-]+:)?MPD\b""")

    /** `$Number%05d$` and the like, in a template of addresses. */
    private val IDENTIFIER = Regex("""\$\$|\$(RepresentationID|Number|Bandwidth|Time)(?:%0*(\d*)([diuxXo]))?\$""")

    private val DURATION = Regex("""^P(?:(\d+)Y)?(?:(\d+)M)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$""")

    /** A century: recordings of a live stream may count from 1970. */
    private const val MAX_SECONDS = 100 * 366.0 * 86_400

    /** The digits of the biggest number there is. */
    private const val MAX_DIGITS = 20

    /** The ways a manifest lists its files. */
    private val FORMS = listOf("SegmentTemplate", "SegmentList", "SegmentBase")

    /** Part of a segment that is only the rounding of the length given. */
    private const val ROUNDING = 0.001

    /** A last segment that would hold no more than this part of one is often not there. */
    private const val MAYBE_MISSING = 0.5

    private const val ROLE = "urn:mpeg:dash:role:2011"
    private val OTHER_SOUND = setOf("alternate", "supplementary", "commentary", "dub", "description", "enhanced-audio-intelligibility", "emergency")
    private const val TRICK_MODE = "http://dashif.org/guidelines/trickmode"

    /**
     * The most parts a manifest may name over all its qualities and tracks (each costs a few
     * hundred bytes once listed): sixteen hours in two-second parts and ten qualities are under it.
     */
    const val MAX_PARTS = 300_000L

    /** The longest manifest that is read. Real ones are well under a megabyte. */
    const val MAX_CHARS = 4 * 1024 * 1024
    private const val MAX_DEPTH = 64

    /** As many as there may be parts, which is the most a manifest has a use for. */
    private const val MAX_ELEMENTS = 300_000
}
