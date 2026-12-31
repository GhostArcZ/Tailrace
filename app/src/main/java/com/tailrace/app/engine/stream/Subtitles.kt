package com.tailrace.app.engine.stream

import kotlin.math.roundToLong

/** WebVTT subtitles as a stream hands them out, made into one file. */
object Subtitles {
    /** A subtitle file larger than this is no subtitle file. */
    const val MAX_BYTES = 8 * 1024 * 1024

    /**
     * One piece of a subtitle track: its [text], and when what it covers plays ([startSec], for
     * [durationSec]). [runStartSec] is where the stream's clock last started over (a break, a DASH period).
     */
    data class Piece(val text: String, val startSec: Double = 0.0, val durationSec: Double = 0.0, val runStartSec: Double = 0.0)

    /** [texts] of [parts] with their places in the stream. */
    fun pieces(parts: List<StreamPart>, texts: List<String>): List<Piece> {
        var played = 0.0
        var run = 0.0
        return parts.zip(texts) { part, text ->
            val start = played + part.skippedSec
            if (part.discontinuity) run = start
            played += part.durationSec
            Piece(text, start, part.durationSec, run)
        }
    }

    /**
     * The pieces of a subtitle track as one WebVTT file: one header (with the styles of all), then
     * every line once and at its time. Null when they aren't WebVTT (subtitles inside an MP4, pictures of text).
     *
     * Each piece repeats a line that is still on screen when it starts. And a piece's times may
     * count from the start of the stream, of the last break or of the piece itself, or be related to
     * the stream's clock by `X-TIMESTAMP-MAP`: the one that puts its lines where the piece plays is taken.
     */
    fun join(pieces: List<Piece>): String? {
        val texts = pieces.map { it.text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').trim('\n', ' ') }
        val filled = pieces.zip(texts).filter { it.second.isNotEmpty() }
        if (filled.isEmpty()) return if (pieces.isEmpty()) "WEBVTT\n" else null
        if (!filled.first().second.startsWith("WEBVTT")) return null
        // A whole file: nothing to put together, and it stays as it was made.
        if (pieces.size == 1) {
            return filled.first().second.lines().filterNot { it.startsWith("X-TIMESTAMP-MAP") }.joinToString("\n").trimEnd() + "\n"
        }
        val setup = LinkedHashSet<String>()
        val cues = ArrayList<Cue>()
        var firstMap: Double? = null
        for ((piece, text) in filled) {
            if (!text.startsWith("WEBVTT")) continue
            val blocks = text.split(BLANK_LINES)
            val map = blocks.first().lines().firstOrNull { it.startsWith("X-TIMESTAMP-MAP") }?.let(::mapOffset)
            if (firstMap == null) firstMap = map
            val own = ArrayList<Cue>()
            for (block in blocks.drop(1)) {
                val cue = cueOf(block.trim('\n'))
                when {
                    cue != null -> own += cue
                    block.trimStart().startsWith("STYLE") || block.trimStart().startsWith("REGION") -> setup += block.trim('\n')
                }
            }
            val shift = shiftOf(piece, own, if (map != null && firstMap != null) wrapped(map - firstMap) else 0.0)
            for (cue in own) {
                val moved = cue.movedBy((shift * 1000).roundToLong())
                // Said by the piece before too: still on screen, or cut where the piece ended.
                val again = cues.subList((cues.size - LOOK_BACK).coerceAtLeast(0), cues.size)
                    .indexOfLast { it.body == moved.body && it.settings == moved.settings && moved.startMs <= it.endMs + JOIN_MS && moved.endMs >= it.startMs }
                    .takeIf { it >= 0 }?.plus((cues.size - LOOK_BACK).coerceAtLeast(0))
                if (again != null && cues[again].from != piece) {
                    val before = cues[again]
                    cues[again] = before.copy(startMs = minOf(before.startMs, moved.startMs), endMs = maxOf(before.endMs, moved.endMs), from = piece)
                } else {
                    cues += moved.copy(from = piece)
                }
            }
        }
        val out = StringBuilder(filled.first().second.lineSequence().first()).append("\n\n")
        setup.forEach { out.append(it).append("\n\n") }
        cues.sortedBy { it.startMs }.forEach { out.append(it.text()).append("\n\n") }
        return out.toString().trimEnd() + "\n"
    }

    private data class Cue(val id: String?, val startMs: Long, val endMs: Long, val settings: String, val body: String, val from: Piece? = null) {
        fun movedBy(ms: Long) = copy(startMs = (startMs + ms).coerceAtLeast(0), endMs = (endMs + ms).coerceAtLeast(0))

        fun text(): String = (if (id == null) "" else "$id\n") + "${time(startMs)} --> ${time(endMs)}$settings" + (if (body.isEmpty()) "" else "\n$body")
    }

    /** How far to move a piece's lines so that they are on screen while it plays; [byMap] is what its timestamp map says. */
    private fun shiftOf(piece: Piece, cues: List<Cue>, byMap: Double): Double {
        val until = piece.startSec + piece.durationSec
        return listOf(byMap, 0.0, piece.runStartSec, piece.startSec).distinct().maxByOrNull { shift ->
            // maxBy takes the first of equals: what the stream says itself, then as they are.
            cues.count { it.startMs / 1000.0 + shift < until && it.endMs / 1000.0 + shift > piece.startSec }
        } ?: 0.0
    }

    /** By how many seconds a piece's own times are behind the stream's clock. */
    private fun mapOffset(line: String): Double? {
        val ticks = MAP_TICKS.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        val local = MAP_LOCAL.find(line)?.groupValues?.get(1)?.let(::millis) ?: return null
        return ticks / TICKS_PER_SECOND - local / 1000.0
    }

    /** The stream's clock starts over every 26 hours: the short way round. */
    private fun wrapped(seconds: Double): Double = when {
        seconds > CLOCK_SECONDS / 2 -> seconds - CLOCK_SECONDS
        seconds < -CLOCK_SECONDS / 2 -> seconds + CLOCK_SECONDS
        else -> seconds
    }

    private fun cueOf(block: String): Cue? {
        val lines = block.lines()
        val at = lines.indexOfFirst { "-->" in it }.takeIf { it in 0..1 } ?: return null
        val m = TIMING.find(lines[at]) ?: return null
        val start = millis(m.groupValues[1]) ?: return null
        val end = millis(m.groupValues[2]) ?: return null
        return Cue(lines.first().takeIf { at == 1 }, start, end, m.groupValues[3].trimEnd(), lines.drop(at + 1).joinToString("\n"))
    }

    /** "01:02:03.004" or "02:03.004" in milliseconds. */
    private fun millis(text: String): Long? {
        val parts = text.replace(',', '.').split(':')
        // A time of thousands of digits would take minutes to read.
        if (parts.size !in 2..3 || parts.any { it.length > MAX_TIME_DIGITS }) return null
        val seconds = parts.last().toBigDecimalOrNull() ?: return null
        val minutes = parts.dropLast(1).fold(0L) { sum, p -> sum * 60 + (p.toLongOrNull() ?: return null) }
        return minutes * 60_000 + seconds.movePointRight(3).toLong()
    }

    private fun time(ms: Long): String =
        "%02d:%02d:%02d.%03d".format(java.util.Locale.ROOT, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

    private val MAP_TICKS = Regex("""MPEGTS:(\d+)""")
    private val MAP_LOCAL = Regex("""LOCAL:([\d:.]+)""")
    private val BLANK_LINES = Regex("\n[ \t]*\n")
    private val TIMING = Regex("""^\s*([\d:.,]+)\s*-->\s*([\d:.,]+)(.*)$""")
    private const val TICKS_PER_SECOND = 90_000.0
    private const val CLOCK_SECONDS = (1L shl 33) / TICKS_PER_SECOND

    /** A line that goes on within this of where it ended is the same one, cut in two. */
    private const val JOIN_MS = 50L

    private const val MAX_TIME_DIGITS = 16

    /** How many of the last lines may still be on screen. */
    private const val LOOK_BACK = 20

    /** A language tag fit for a file name ("en", "pt-BR"); null when there is nothing usable. */
    fun safeTag(tag: String): String? = tag.trim().filter { it.isLetterOrDigit() || it == '-' }.take(16).ifEmpty { null }
}
