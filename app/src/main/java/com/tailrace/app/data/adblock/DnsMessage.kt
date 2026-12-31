package com.tailrace.app.data.adblock

import java.io.ByteArrayOutputStream

/**
 * The few parts of a DNS message (RFC 1035) a DNS-over-HTTPS lookup (RFC 8484) needs: a question
 * for a host's addresses, and what the answer says.
 */
object DnsMessage {
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    private const val CLASS_IN = 1
    private const val NXDOMAIN = 3
    private const val MAX_LABEL = 63

    /** A whole name as text; with the lengths before its labels and the zero after them it is 255 bytes. */
    private const val MAX_NAME = 253

    /** What a server answered: its result code, the addresses, and the least time to keep them (seconds). */
    data class Answer(val rcode: Int, val addresses: List<ByteArray>, val ttlSeconds: Long?) {
        /**
         * The server blocks the host: "no such domain", or only the null address (`0.0.0.0`, `::`), as
         * ad-blocking servers (AdGuard, Mullvad, Control D) answer for the hosts on their lists.
         */
        val blocked: Boolean
            get() = rcode == NXDOMAIN || (addresses.isNotEmpty() && addresses.all { address -> address.all { it == 0.toByte() } })
    }

    /** A question for [host]'s addresses of [type], id 0 as RFC 8484 asks (it caches better). */
    fun query(host: String, type: Int = TYPE_A): ByteArray {
        require(host.trimEnd('.').length <= MAX_NAME && host.all { it.code in 0x21..0x7E }) { "Not a host name: $host" }
        val out = ByteArrayOutputStream()
        // id 0, recursion desired, one question.
        out.write(byteArrayOf(0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in host.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.isNotEmpty() && bytes.size <= MAX_LABEL) { "Not a host name: $host" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.write(type shr 8)
        out.write(type and 0xFF)
        out.write(0)
        out.write(CLASS_IN)
        return out.toByteArray()
    }

    /** Reads an answer. Throws [IllegalArgumentException] when it isn't a well-formed one. */
    fun parse(message: ByteArray): Answer {
        require(message.size >= 12) { "Too short for a DNS message" }
        require(message[2].toInt() and 0x80 != 0) { "A question, not an answer" }
        fun u16(at: Int): Int {
            require(at + 1 < message.size) { "Cut short" }
            return ((message[at].toInt() and 0xFF) shl 8) or (message[at + 1].toInt() and 0xFF)
        }
        fun u32(at: Int): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()

        /** Where the name starting at [start] ends (a pointer is two bytes, labels end with a zero). */
        fun skipName(start: Int): Int {
            var i = start
            while (true) {
                require(i < message.size) { "Cut short" }
                val len = message[i].toInt() and 0xFF
                when {
                    len == 0 -> return i + 1
                    len and 0xC0 == 0xC0 -> {
                        require(i + 1 < message.size) { "Cut short" }
                        return i + 2
                    }
                    len > MAX_LABEL -> throw IllegalArgumentException("Not a label")
                    else -> i += 1 + len
                }
            }
        }
        val rcode = message[3].toInt() and 0x0F
        val questions = u16(4)
        val answers = u16(6)
        var i = 12
        repeat(questions) {
            i = skipName(i) + 4
            require(i <= message.size) { "Cut short" }
        }
        val addresses = ArrayList<ByteArray>()
        var ttl: Long? = null
        repeat(answers) {
            i = skipName(i)
            val type = u16(i)
            val recordTtl = u32(i + 4)
            val length = u16(i + 8)
            val data = i + 10
            require(data + length <= message.size) { "Cut short" }
            if ((type == TYPE_A && length == 4) || (type == TYPE_AAAA && length == 16)) {
                addresses += message.copyOfRange(data, data + length)
            }
            ttl = minOf(ttl ?: recordTtl, recordTtl)
            i = data + length
        }
        return Answer(rcode, addresses, ttl)
    }
}
