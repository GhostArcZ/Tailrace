package com.tailrace.app.engine.http

import com.tailrace.app.engine.stream.StreamCodecs

/**
 * How long a video file is, how big its picture, how many a second and how encoded, from its first bytes: MP4 (and MOV, M4V) and
 * WebM (and MKV). Read from files any page can name, so nothing in them is trusted: every size
 * is held to what is there, and whatever doesn't add up ends the reading.
 */
object VideoHeader {
    /** Each null when the file doesn't say, or not in the part read. [codec] as people know it ("H.265"). */
    data class Facts(val seconds: Double?, val width: Int?, val height: Int?, val frameRate: Double? = null, val codec: String? = null)

    private class Track(val frameRate: Double?, val codec: String?)

    /** What a file's part said. [next]: an MP4 may keep its description at its end, which starts there. */
    data class Read(val facts: Facts?, val next: Long? = null)

    fun read(bytes: ByteArray): Read = try {
        if (unsigned32(bytes, 0) == EBML) Read(webm(bytes)) else mp4(bytes)
    } catch (_: IndexOutOfBoundsException) {
        Read(null)
    }

    // ---- MP4: boxes of a size, a name and what is in them ----

    private class Box(val type: String, val start: Int, val body: Int, val end: Int, val size: Long)

    /** The box at [at], its end held to [limit]; null when there is none. */
    private fun box(b: ByteArray, at: Int, limit: Int): Box? {
        if (at + 8 > limit) return null
        val type = String(b, at + 4, 4, Charsets.ISO_8859_1)
        var size = unsigned32(b, at)
        var body = at + 8
        if (size == 1L) {
            if (at + 16 > limit) return null
            size = (unsigned32(b, at + 8) shl 32) or unsigned32(b, at + 12)
            body = at + 16
        } else if (size == 0L) {
            size = (limit - at).toLong()
        }
        if (size < body - at) return null
        // A size no file has is only a big one: added to where the box starts, it would overflow and lead back.
        size = size.coerceAtMost(Long.MAX_VALUE / 2)
        return Box(type, at, body, minOf(limit.toLong(), at + size).toInt(), size)
    }

    private inline fun boxes(b: ByteArray, from: Int, limit: Int, each: (Box) -> Unit) {
        var at = from
        while (true) {
            val box = box(b, at, limit) ?: return
            each(box)
            if (box.start + box.size >= limit) return
            at = box.end
        }
    }

    private fun mp4(b: ByteArray): Read {
        var next: Long? = null
        boxes(b, 0, b.size) { box ->
            if (box.type == "moov") return Read(moov(b, box))
            // The first box names it; anything else isn't an MP4.
            if (box.start == 0 && box.type !in FIRST) return Read(null)
            next = box.start + box.size
        }
        return Read(null, next?.takeIf { it >= b.size })
    }

    private fun moov(b: ByteArray, moov: Box): Facts? {
        var seconds: Double? = null
        var width: Int? = null
        var height: Int? = null
        var track: Track? = null
        try {
            boxes(b, moov.body, moov.end) { box ->
                when (box.type) {
                    "mvhd" -> seconds = movieSeconds(b, box.body)
                    "trak" -> {
                        var biggest = false
                        boxes(b, box.body, box.end) { inner ->
                            if (inner.type == "tkhd") {
                                val (w, h) = trackSize(b, inner.body)
                                // A sound track has no size; of several pictures (a cover) the biggest is the video.
                                if (h > (height ?: 0)) {
                                    width = w
                                    height = h
                                    track = null
                                    biggest = true
                                }
                            }
                            if (inner.type == "mdia" && biggest) track = media(b, inner)
                        }
                    }
                }
            }
        } catch (_: IndexOutOfBoundsException) {
            // The part read ends here: what it said until then stands.
        }
        return facts(seconds, width, height, track)
    }

    /** How a track's pictures are encoded, and how many it shows a second. */
    private fun media(b: ByteArray, mdia: Box): Track {
        var scale = 0L
        var frameRate: Double? = null
        var codec: String? = null
        try {
            boxes(b, mdia.body, mdia.end) { box ->
                if (box.type == "mdhd") scale = unsigned32(b, box.body + if (b[box.body].toInt() == 1) 20 else 12)
                if (box.type == "minf") boxes(b, box.body, box.end) { inner ->
                    if (inner.type == "stbl") boxes(b, inner.body, inner.end) { table ->
                        if (table.type == "stsd") codec = StreamCodecs.videoCodec(String(b, table.body + 12, 4, Charsets.ISO_8859_1))
                        if (table.type == "stts") frameRate = usualStep(b, table)?.let { scale.toDouble() / it }
                    }
                }
            }
        } catch (_: IndexOutOfBoundsException) {
            // As above.
        }
        return Track(frameRate, codec)
    }

    /**
     * How long most of the pictures in an `stts` table are shown: the middle one of them all, so a few
     * left out, or a still at the end, don't make a 60 fps video look like less.
     */
    private fun usualStep(b: ByteArray, stts: Box): Long? {
        val entries = unsigned32(b, stts.body + 4)
        val steps = ArrayList<Pair<Long, Long>>()
        var at = stts.body + 8
        while (steps.size < entries && at + 8 <= stts.end) {
            val step = unsigned32(b, at + 4)
            if (step > 0) steps += step to unsigned32(b, at)
            at += 8
        }
        steps.sortBy { it.first }
        var left = steps.sumOf { it.second } / 2
        return steps.firstOrNull { (_, count) -> left -= count; left < 0 }?.first
    }

    private fun movieSeconds(b: ByteArray, at: Int): Double? {
        val long = b[at].toInt() == 1
        val scale = unsigned32(b, at + if (long) 20 else 12)
        val length = if (long) (unsigned32(b, at + 24) shl 32) or unsigned32(b, at + 28) else unsigned32(b, at + 16)
        return if (scale > 0) length.toDouble() / scale else null
    }

    private fun trackSize(b: ByteArray, at: Int): Pair<Int, Int> {
        val matrix = at + (if (b[at].toInt() == 1) 36 else 24) + 16
        val w = (unsigned32(b, matrix + 36) shr 16).toInt()
        val h = (unsigned32(b, matrix + 40) shr 16).toInt()
        // Filmed on its side: turned when it plays.
        val turned = unsigned32(b, matrix) == 0L && unsigned32(b, matrix + 4) != 0L
        return if (turned) h to w else w to h
    }

    // ---- WebM: elements of an id, a size and what is in them ----

    /** An element: its id, where its body starts, where it ends (as far as is there). */
    private class Element(val id: Long, val body: Int, val end: Int, val size: Long)

    private fun element(b: ByteArray, at: Int, limit: Int): Element? {
        if (at >= limit) return null
        val first = b[at].toInt() and 0xFF
        val idLength = Integer.numberOfLeadingZeros(first) - 23
        if (idLength !in 1..4 || at + idLength >= limit) return null
        val id = number(b, at, idLength)
        val sizeAt = at + idLength
        val sizeFirst = b[sizeAt].toInt() and 0xFF
        val sizeLength = Integer.numberOfLeadingZeros(sizeFirst) - 23
        if (sizeLength !in 1..8 || sizeAt + sizeLength > limit) return null
        val mask = (1L shl (7 * sizeLength)) - 1
        val value = number(b, sizeAt, sizeLength) and mask
        val body = sizeAt + sizeLength
        // All ones: not known, it goes on to the end.
        val size = if (value == mask) Long.MAX_VALUE / 2 else value
        return Element(id, body, minOf(limit.toLong(), body + size).toInt(), size)
    }

    private inline fun elements(b: ByteArray, from: Int, limit: Int, each: (Element) -> Unit) {
        var at = from
        while (true) {
            val e = element(b, at, limit) ?: return
            each(e)
            if (e.body + e.size >= limit) return
            at = e.end
        }
    }

    private fun webm(b: ByteArray): Facts? {
        var scale = 1_000_000L
        var length: Double? = null
        var width: Int? = null
        var height: Int? = null
        var shown: Track? = null
        elements(b, 0, b.size) { top ->
            if (top.id == SEGMENT) {
                elements(b, top.body, top.end) { part ->
                    if (part.id == CLUSTER) return facts(length?.let { it * scale / 1e9 }, width, height, shown)
                    if (part.id == INFO) {
                        elements(b, part.body, part.end) { e ->
                            if (e.id == TIMECODE_SCALE && e.size in 1..8) scale = number(b, e.body, e.size.toInt())
                            if (e.id == DURATION) {
                                if (e.size == 4L) length = Float.fromBits(number(b, e.body, 4).toInt()).toDouble()
                                if (e.size == 8L) length = Double.fromBits(number(b, e.body, 8))
                            }
                        }
                    }
                    if (part.id == TRACKS) {
                        elements(b, part.body, part.end) { track ->
                            if (track.id == TRACK) {
                                var picture = false
                                var frameRate: Double? = null
                                var codec: String? = null
                                elements(b, track.body, track.end) { about ->
                                    if (about.id == CODEC && about.size in 1..64) codec = StreamCodecs.videoCodec(String(b, about.body, about.end - about.body, Charsets.ISO_8859_1))
                                    // How long each picture is shown, in billionths of a second.
                                    if (about.id == PICTURE_TIME && about.size in 1..8) frameRate = 1e9 / number(b, about.body, about.size.toInt())
                                    if (about.id == VIDEO) {
                                        picture = true
                                        elements(b, about.body, about.end) { e ->
                                            if (e.id == PIXEL_WIDTH && e.size in 1..4) width = number(b, e.body, e.size.toInt()).toInt()
                                            if (e.id == PIXEL_HEIGHT && e.size in 1..4) height = number(b, e.body, e.size.toInt()).toInt()
                                        }
                                    }
                                }
                                if (picture) shown = Track(frameRate, codec)
                            }
                        }
                    }
                }
            }
        }
        return facts(length?.let { it * scale / 1e9 }, width, height, shown)
    }

    // ---- ----

    /** Only what makes sense of a video; null when nothing does. */
    private fun facts(seconds: Double?, width: Int?, height: Int?, track: Track?): Facts? {
        val length = seconds?.takeIf { it.isFinite() && it > 0 && it < MAX_SECONDS }
        val sized = width != null && height != null && width in 1..MAX_SIDE && height in 1..MAX_SIDE
        return if (length == null && !sized) null else Facts(length, width.takeIf { sized }, height.takeIf { sized }, track?.frameRate?.takeIf { sized && StreamCodecs.frames(it) != null }, track?.codec.takeIf { sized })
    }

    private fun number(b: ByteArray, at: Int, length: Int): Long {
        var value = 0L
        for (i in at until at + length) value = (value shl 8) or (b[i].toLong() and 0xFF)
        return value
    }

    private fun unsigned32(b: ByteArray, at: Int): Long = number(b, at, 4)

    private val FIRST = setOf("ftyp", "moov", "mdat", "free", "skip", "wide", "styp")
    private const val EBML = 0x1A45DFA3L
    private const val SEGMENT = 0x18538067L
    private const val CLUSTER = 0x1F43B675L
    private const val INFO = 0x1549A966L
    private const val TIMECODE_SCALE = 0x2AD7B1L
    private const val DURATION = 0x4489L
    private const val TRACKS = 0x1654AE6BL
    private const val TRACK = 0xAEL
    private const val VIDEO = 0xE0L
    private const val CODEC = 0x86L
    private const val PICTURE_TIME = 0x23E383L
    private const val PIXEL_WIDTH = 0xB0L
    private const val PIXEL_HEIGHT = 0xBAL
    private const val MAX_SIDE = 20_000
    private const val MAX_SECONDS = 1_000_000.0
}
