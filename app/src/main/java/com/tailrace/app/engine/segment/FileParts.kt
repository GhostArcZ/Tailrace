package com.tailrace.app.engine.segment

import com.tailrace.app.data.db.SegmentEntity
import com.tailrace.app.domain.model.SegmentProgress
import okhttp3.Call

/**
 * One connection's range of the file, [start] to [endInclusive] (-1: to wherever it ends). The end
 * moves back when another connection takes over its last piece ([FileParts.next]). Everything that
 * changes here does so under the lock of the [FileParts] it belongs to.
 */
class FilePart internal constructor(val start: Long, endInclusive: Long, written: Long, internal val leftBehind: Int = 0) {
    @Volatile
    var endInclusive = endInclusive
        internal set

    /** Bytes on their way to disk or there, from [start]: what they are can't be given away any more. */
    internal var claimed = written

    /** Bytes written to the file. */
    @Volatile
    var written = written
        internal set

    /** A connection has it, or had it to its end. */
    internal var taken = false
    internal var finished = false

    /** The request that is being answered: since when, how much it brought, and when it last did. */
    internal var receivingSince: Long? = null
    internal var received = 0L
    internal var lastBytesAt = 0L
    internal var call: Call? = null

    /** Being fetched again after a failure (see DownloadTask.noteReconnecting). */
    internal var reconnecting = false

    internal val length: Long get() = if (endInclusive < 0) -1 else endInclusive - start + 1
    internal val isWhole: Boolean get() = endInclusive >= 0 && written >= length
}

/**
 * The ranges a download is cut into, and which connection fetches what. A connection that is done
 * asks for the [next] range: one nobody has begun, or else a piece of the one that would take the
 * longest. Without that, a file was only as fast as its slowest connection: the others stood idle
 * while it fetched its fixed share.
 */
class FileParts(
    segments: List<SegmentEntity>,
    private val clock: () -> Long = System::nanoTime,
) {
    private val parts = segments.sortedBy { it.idx }.mapTo(ArrayList()) { FilePart(it.start, it.endInclusive, it.written) }

    init {
        parts.forEach { if (it.isWhole) it.finished = true }
    }

    /** A range was split since the layout was last saved. */
    private var layoutChanged = false

    /** Whether ranges may be split at all: not once the server sent the whole file for one. */
    private var splittable = true

    val count: Int get() = synchronized(this) { parts.size }

    val written: Long get() = synchronized(this) { parts.sumOf { it.written } }

    val allFinished: Boolean get() = synchronized(this) { parts.all { it.finished } }

    /** One past the last byte that is written, to compare with the file's size. */
    val reaches: Long get() = synchronized(this) { parts.maxOfOrNull { if (it.written > 0) it.start + it.written else 0L } ?: 0L }

    val isOpenEnded: Boolean get() = synchronized(this) { parts.size == 1 && parts[0].endInclusive < 0 }

    fun progress(): List<SegmentProgress> = synchronized(this) {
        // Not those that were given away whole: they are empty.
        parts.filter { it.length != 0L }.map { SegmentProgress(it.start, it.endInclusive, it.written) }.sortedBy { it.start }
    }

    /** Everything is to be fetched again: the file on disk is gone. */
    fun startOver() = synchronized(this) {
        parts.forEach {
            it.written = 0
            it.claimed = 0
            // One that was given away whole before it brought anything has nothing to fetch.
            it.finished = it.isWhole
        }
    }

    /**
     * The range the connection that asks should fetch now, or null when there is none to give.
     * With [split], it may be a piece of one that is being fetched; [speed] is what this
     * connection reached so far in bytes a second (0: unknown).
     */
    fun next(split: Boolean, speed: Long): FilePart? = synchronized(this) {
        parts.firstOrNull { !it.taken && !it.finished }?.let {
            it.taken = true
            return it
        }
        if (!split || !splittable) return null
        val now = clock()
        val slowest = parts.filter { !it.finished && it.receivingSince != null }
            .map { it to timeLeft(it, now) }
            .maxByOrNull { it.second } ?: return null
        val (part, secondsLeft) = slowest
        if (secondsLeft < WORTH_SPLITTING_S) return null
        val from = part.start + part.claimed
        val left = part.endInclusive - from + 1
        if (left <= 0) return null
        val stalled = isStalled(part, now)
        // Nothing came for a while: all of it, and its connection is ended. A range that stalled
        // for one connection after another stays with the last, whose own retries decide.
        if (stalled) {
            if (part.leftBehind >= MAX_LEFT_BEHIND && part.received == 0L) return null
            return cut(part, from, leftBehind = if (part.received > 0) 1 else part.leftBehind + 1).also { part.call?.cancel() }
        }
        if (left < 2 * MIN_PIECE) return null
        // Shared so that both are done at the same time.
        val theirs = speedOf(part, now).toDouble()
        val mine = if (speed > 0) speed.toDouble() else maxOf(theirs, fastest(now))
        val kept = (left * (theirs / (theirs + mine))).toLong().coerceIn(MIN_PIECE / 4, left - MIN_PIECE)
        cut(part, from + kept, leftBehind = 0)
    }

    /** A new range from [at] to the end of [part], which now ends just before it. */
    private fun cut(part: FilePart, at: Long, leftBehind: Int): FilePart {
        val piece = FilePart(at, part.endInclusive, 0, leftBehind).apply { taken = true }
        part.endInclusive = at - 1
        parts += piece
        layoutChanged = true
        return piece
    }

    private fun speedOf(part: FilePart, now: Long): Long {
        val since = part.receivingSince ?: return 0
        return (part.received * NANOS_PER_S / (now - since).coerceAtLeast(1)).toLong()
    }

    private fun fastest(now: Long): Double = parts.maxOf { speedOf(it, now) }.coerceAtLeast(1).toDouble()

    private fun isStalled(part: FilePart, now: Long) = now - part.lastBytesAt >= STALLED_S * NANOS_PER_S

    /** Seconds [part] would still take: endless when nothing comes, 0 while it is too early to tell. */
    private fun timeLeft(part: FilePart, now: Long): Double {
        // The first byte of the file can't be given away: a range that ends before it would say "to the end".
        if (part.endInclusive < 0 || part.start + part.claimed == 0L) return 0.0
        if (isStalled(part, now)) return Double.MAX_VALUE
        if (now - part.receivingSince!! < TOO_EARLY_S * NANOS_PER_S) return 0.0
        val left = part.length - part.claimed
        return left / speedOf(part, now).coerceAtLeast(1).toDouble()
    }

    /** A request for [part] is about to be made, as [call] once there is one: from which byte to which. */
    fun begin(part: FilePart, resumable: Boolean): LongRange = synchronized(this) {
        // Without range support it starts over; the bytes are overwritten in place.
        if (!resumable) part.written = 0
        part.claimed = part.written
        part.start + part.written..part.endInclusive
    }

    fun calling(part: FilePart, call: Call) = synchronized(this) { part.call = call }

    /** The server answers it. [wholeFile]: with all of the file, so it isn't one that sends ranges. */
    fun receiving(part: FilePart, wholeFile: Boolean) = synchronized(this) {
        if (wholeFile) splittable = false
        part.received = 0
        part.lastBytesAt = clock()
        part.receivingSince = part.lastBytesAt
    }

    /** The request is over, whatever became of it. Returns the speed it reached, in bytes a second. */
    fun ended(part: FilePart): Long = synchronized(this) {
        val speed = speedOf(part, clock())
        part.receivingSince = null
        part.call = null
        speed
    }

    /** [bytes] came in for [part]: how many of them are still its own. They count as given away from here on. */
    fun claim(part: FilePart, bytes: Int): Int = synchronized(this) {
        val now = clock()
        part.lastBytesAt = now
        part.received += bytes
        val own = if (part.endInclusive < 0) bytes.toLong() else minOf(bytes.toLong(), part.length - part.claimed)
        part.claimed += own
        own.toInt()
    }

    /** [bytes] of [part] are in the file. Returns [isClaimed]. */
    fun wrote(part: FilePart, bytes: Int): Boolean = synchronized(this) {
        part.written += bytes
        isClaimed(part)
    }

    fun isWhole(part: FilePart): Boolean = synchronized(this) { part.isWhole }

    /** All of [part] was claimed: there is nothing more to read for it. */
    fun isClaimed(part: FilePart): Boolean = synchronized(this) { part.endInclusive >= 0 && part.claimed >= part.length }

    fun finish(part: FilePart) = synchronized(this) { part.finished = true }

    /** What to save: the ranges with what is written of each, and whether their layout changed since [saved]. */
    fun snapshot(id: Long): Pair<List<SegmentEntity>, Boolean> = synchronized(this) {
        val list = parts.mapIndexed { i, p -> SegmentEntity(id, i, p.start, p.endInclusive, p.written) }
        (list to layoutChanged).also { layoutChanged = false }
    }

    /** The last [snapshot] couldn't be saved: the next one brings the layout again. */
    fun notSaved() = synchronized(this) { layoutChanged = true }

    private companion object {
        /** A piece smaller than this isn't worth a request. */
        const val MIN_PIECE = 256L * 1024

        /** One that is done sooner than this isn't split: a new connection takes a moment as well. */
        const val WORTH_SPLITTING_S = 2.0

        /** How long a connection is watched before its speed says something. */
        const val TOO_EARLY_S = 1.0
        const val STALLED_S = 5.0
        const val MAX_LEFT_BEHIND = 2
        const val NANOS_PER_S = 1_000_000_000.0
    }
}
