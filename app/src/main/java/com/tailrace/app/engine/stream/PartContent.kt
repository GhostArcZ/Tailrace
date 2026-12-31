package com.tailrace.app.engine.stream

import java.io.File
import java.io.FileInputStream

/** What a fetched part holds, where that isn't simply what it should: looked at before it is joined. */
internal object PartContent {
    private const val PACKET = TransportTail.PACKET
    private const val SYNC = 0x47.toByte()

    /** So many packets in a row are no accident. */
    private const val PACKETS_SURE = 5

    /** Something put before the packets (a small picture, some servers' way to hide a video) is shorter than this. */
    private const val SEARCH_BYTES = 64 * 1024
    private const val PAGE_BYTES = 256

    /**
     * Which bytes of a transport stream's [part] to join: its whole packets. Android's reader goes
     * from packet to packet and takes the first that isn't where it should be for the end, so half
     * a packet at the end of one part (or anything before the first of the next) would cost
     * everything after it. All of it when no packets are found: bare sound comes under the same name.
     */
    fun packets(part: File): LongRange {
        val size = part.length()
        val all = 0 until size
        if (size == 0L) return all
        if (size % PACKET == 0L) {
            // One byte says nothing: a GIF begins with the same one.
            val first = head(part, PACKET * PACKETS_SURE)
            if (!isGif(first) && (first.indices step PACKET).all { first[it] == SYNC }) return all
        }
        val head = head(part, SEARCH_BYTES + PACKET * PACKETS_SURE)
        val start = ((if (isGif(head)) 1 else 0)..minOf(SEARCH_BYTES, head.size - 1)).firstOrNull { startsPackets(head, it) } ?: return all
        return start until start + (size - start) / PACKET * PACKET
    }

    /** "GIF8": as a packet's header these four bytes would be nonsense. */
    private fun isGif(head: ByteArray) = head.size > 4 && head[0] == SYNC && String(head, 1, 3, Charsets.ISO_8859_1) == "IF8"

    private fun startsPackets(head: ByteArray, at: Int): Boolean {
        val last = at + PACKET * (PACKETS_SURE - 1)
        return last < head.size && (at..last step PACKET).all { head[it] == SYNC }
    }

    /** A web page came with "OK" in place of the part: a Wi-Fi's sign-in page, a server's error said politely. */
    fun isWebPage(part: File): Boolean {
        val text = String(head(part, PAGE_BYTES), Charsets.ISO_8859_1).removePrefix("\u00EF\u00BB\u00BF").trimStart()
        return text.startsWith("<!doctype html", ignoreCase = true) || text.startsWith("<html", ignoreCase = true)
    }

    private fun head(file: File, bytes: Int): ByteArray = FileInputStream(file).use { source ->
        val head = ByteArray(minOf(bytes.toLong(), file.length()).toInt())
        var n = 0
        while (n < head.size) n += source.read(head, n, head.size - n).also { if (it < 0) return head.copyOf(n) }
        head
    }
}
