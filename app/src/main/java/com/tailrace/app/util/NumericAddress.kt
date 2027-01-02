package com.tailrace.app.util

/**
 * An IP address read from its digits. `InetAddress.getByName` does that too, but anything it can't read
 * as digits it takes for a name, and asks the network's DNS server about it: where a proxy or a VPN
 * hides what the user connects to, that would tell on them.
 */
internal object NumericAddress {
    /**
     * The bytes of [text]: 4 for an IPv4 address, 16 for an IPv6 one (without brackets; a `%zone` is
     * left out). An IPv4 address written as IPv6 (`::ffff:1.2.3.4`) is the IPv4 one. Null for anything else.
     */
    fun parse(text: String): ByteArray? {
        if (':' !in text) return v4(text)
        val bytes = v6(text.substringBefore('%')) ?: return null
        val mapped = (0 until 10).all { bytes[it].toInt() == 0 } && bytes[10].toInt() == -1 && bytes[11].toInt() == -1
        return if (mapped) bytes.copyOfRange(12, 16) else bytes
    }

    private fun v4(text: String): ByteArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        parts.forEachIndexed { i, part ->
            // "010" is eight to some and ten to others: neither.
            if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' } || (part.length > 1 && part[0] == '0')) return null
            out[i] = part.toInt().also { if (it > 255) return null }.toByte()
        }
        return out
    }

    private fun v6(text: String): ByteArray? {
        val gap = text.indexOf("::")
        if (gap >= 0 && text.indexOf("::", gap + 1) >= 0) return null
        val head = groups(if (gap >= 0) text.substring(0, gap) else text, last = gap < 0) ?: return null
        val tail = if (gap >= 0) groups(text.substring(gap + 2), last = true) ?: return null else emptyList()
        val known = head.size + tail.size
        // "::" stands for at least one group of zeros.
        if (if (gap >= 0) known > 7 else known != 8) return null
        val out = ByteArray(16)
        head.forEachIndexed { i, g -> put(out, i, g) }
        tail.forEachIndexed { i, g -> put(out, 8 - tail.size + i, g) }
        return out
    }

    private fun put(out: ByteArray, group: Int, value: Int) {
        out[group * 2] = (value shr 8).toByte()
        out[group * 2 + 1] = value.toByte()
    }

    /** The 16-bit groups of [text]; [last]: it ends the address, where an IPv4 one may stand for two. */
    private fun groups(text: String, last: Boolean): List<Int>? {
        if (text.isEmpty()) return emptyList()
        val parts = text.split(':')
        val out = ArrayList<Int>(8)
        parts.forEachIndexed { i, part ->
            if (last && i == parts.lastIndex && '.' in part) {
                val v4 = v4(part) ?: return null
                out += (v4[0].toInt() and 0xff shl 8) or (v4[1].toInt() and 0xff)
                out += (v4[2].toInt() and 0xff shl 8) or (v4[3].toInt() and 0xff)
                return@forEachIndexed
            }
            if (part.isEmpty() || part.length > 4 || part.any { Character.digit(it, 16) < 0 || it > 'f' }) return null
            out += part.toInt(16)
        }
        return out
    }
}
