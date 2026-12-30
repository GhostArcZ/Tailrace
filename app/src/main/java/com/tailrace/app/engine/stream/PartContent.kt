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
        FileInputStream(part).use { source ->
            val first = source.read()
            if (first < 0 || first.toByte() == SYNC && size % PACKET == 0L) return all
        }
        val head = head(part, SEARCH_BYTES + PACKET * PACKETS_SURE)
        val start = (0..minOf(SEARCH_BYTES, head.size - 1)).firstOrNull { startsPackets(head, it) } ?: return all
        return start until start + (size - start) / PACKET * PACKET
    }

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
