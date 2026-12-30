package com.tailrace.app.engine.stream

/**
 * What a streaming video is made of, whatever the manifest format (HLS today): one or two tracks,
 * each a list of small files to fetch in order. The task downloads the parts, joins each track
 * into one file and remuxes the tracks into an MP4.
 */
data class StreamPlan(val tracks: List<StreamTrack>) {
    val durationSec: Double get() = tracks.maxOfOrNull { it.durationSec } ?: 0.0
    val partCount: Int get() = tracks.sumOf { it.fetches.size }

    /**
     * This plan with each [StreamPart.wholeFile] part cut into pieces, given how big its file is by
     * its track and place in it. They are fetched side by side, and a pause costs the pieces under
     * way instead of all of the file. Joined again they are the same file, so where the cuts fall
     * doesn't matter and the file's own index isn't needed. A part without a size stays whole.
     */
    fun inPieces(sizes: Map<Pair<Int, Int>, Long>): StreamPlan = copy(
        tracks = tracks.mapIndexed { k, t ->
            t.copy(parts = t.parts.flatMapIndexed { j, part -> sizes[k to j]?.takeIf { part.wholeFile }?.let { pieces(part, it) } ?: listOf(part) })
        },
    )

    /** The size of the pieces follows from the file's alone: the same file is cut the same way on every start. */
    private fun pieces(part: StreamPart, length: Long): List<StreamPart> {
        val size = maxOf(PIECE_BYTES, (length + MAX_PIECES - 1) / MAX_PIECES)
        val count = ((length + size - 1) / size).toInt()
        if (count <= 1) return listOf(part)
        return List(count) { i ->
            val offset = i * size
            val bytes = minOf(size, length - offset)
            part.copy(
                durationSec = part.durationSec * bytes / length,
                offset = offset,
                length = bytes,
                fileLength = length,
                sequence = i.toLong(),
                discontinuity = part.discontinuity && i == 0,
            )
        }
    }

    private companion object {
        /** A piece of a big file: small enough to lose to a pause, big enough not to spend the time on requests. */
        const val PIECE_BYTES = 4L shl 20

        /** At most this many pieces, each a file on disk for a while: past 8 GB they are bigger instead. */
        const val MAX_PIECES = 2_000L
    }
}

enum class TrackKind { MUXED, VIDEO, AUDIO }

/** How the pieces of a track are packed: they join by plain concatenation either way. */
enum class StreamContainer(val extension: String, val mimeType: String) {
    TRANSPORT_STREAM("ts", "video/mp2t"),
    FRAGMENTED_MP4("mp4", "video/mp4"),
}

data class StreamTrack(
    val kind: TrackKind,
    val container: StreamContainer,
    /** The initialization data of a fragmented MP4 (HLS `EXT-X-MAP`), joined first. */
    val init: StreamPart?,
    val parts: List<StreamPart>,
) {
    val durationSec: Double get() = parts.sumOf { it.durationSec }

    /** The init part, if any, then the parts: what is fetched and joined, in order. */
    val fetches: List<StreamPart> get() = listOfNotNull(init) + parts

    /**
     * The parts in runs that share one timeline: a new run starts at each discontinuity. Joined
     * separately and put end to end by the remuxer, so no timestamp has to be guessed.
     */
    fun groups(): List<List<StreamPart>> {
        val runs = mutableListOf<MutableList<StreamPart>>()
        parts.forEachIndexed { i, part ->
            if (i == 0 || part.discontinuity) runs += mutableListOf<StreamPart>()
            runs.last() += part
        }
        return runs
    }
}

/** AES-128 (CBC, PKCS7) key of a part. [iv] is null when the playlist leaves it to the sequence number. */
class StreamKey(val url: String, val iv: ByteArray?) {
    override fun equals(other: Any?) = other is StreamKey && url == other.url && (iv?.contentEquals(other.iv) ?: (other.iv == null))
    override fun hashCode() = url.hashCode() * 31 + (iv?.contentHashCode() ?: 0)
}

/**
 * How much more of a manifest may be read, in [parts] and in the length of their addresses. Both come
 * from the manifest itself (a repeat, a duration, a long address said once and used for every part),
 * and one read by the Browser without being asked must not be able to fill the memory: past the
 * budget it is refused, before anything is allocated.
 */
internal class ManifestBudget(private var parts: Long, private var addressChars: Long = MAX_ADDRESS_CHARS) {
    /** [count] parts are about to be listed. */
    fun take(count: Long) {
        if (count > parts) throw ManifestTooLarge()
        parts -= count
    }

    /** [url] is one of the addresses kept. */
    fun address(url: String): String {
        addressChars -= url.length
        if (addressChars < 0) throw ManifestTooLarge()
        return url
    }

    companion object {
        /** All addresses together: seven hours in two-second parts and ten qualities, each link signed and 500 characters long. */
        const val MAX_ADDRESS_CHARS = 64L * 1024 * 1024
    }
}

internal class ManifestTooLarge : Exception()

/** One file of a stream: all of [url], or [length] bytes from [offset] when it is a byte range. */
data class StreamPart(
    val url: String,
    val durationSec: Double,
    val offset: Long? = null,
    val length: Long? = null,
    val key: StreamKey? = null,
    /** Position in the playlist (HLS media sequence number), the default IV of an encrypted part. */
    val sequence: Long = 0,
    /** The timeline starts over here (HLS `EXT-X-DISCONTINUITY`): its timestamps don't follow the part before. */
    val discontinuity: Boolean = false,
    /** A complete file of its own (a DASH quality in one file), not one of many small ones: see [StreamPlan.inPieces]. */
    val wholeFile: Boolean = false,
    /** For a piece of such a file, how big the file was when it was cut: another size now is another file. */
    val fileLength: Long? = null,
    /** The last one a manifest's length allows for, and hardly any of it: it may well not exist. */
    val optional: Boolean = false,
    /** How much of the stream before it was left out (parts said to be missing, periods without this track). */
    val skippedSec: Double = 0.0,
)

/** Why a stream can't be saved as a file. */
enum class StreamRefusal {
    /** No end yet: a live broadcast keeps growing. */
    LIVE,

    /** Encrypted in a way only a licensed player can open (SAMPLE-AES, FairPlay, Widevine). */
    PROTECTED,

    /** Something the app doesn't handle (a playlist of only key frames, an empty playlist). */
    UNSUPPORTED,
}
