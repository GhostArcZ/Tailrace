package com.tailrace.app.data.network

/**
 * The head of an HTTP/1.1 message: its first line and headers, without line ends, and what came after it.
 * Every line is one line however it was sent, so what is checked here is what the next reader sees.
 */
internal class HttpHead(val lines: List<String>, val leftover: ByteArray) {
    val headers: List<String> get() = lines.drop(1)

    fun header(name: String): String? = headers.firstOrNull { nameOf(it).equals(name, ignoreCase = true) }?.substringAfter(':')?.trim()

    /**
     * What `Content-Length` says (RFC 9112 §6.3): 0 when there is none, null when a value isn't a
     * number or several disagree.
     */
    val contentLength: Long?
        get() {
            val values = headers.filter { nameOf(it).equals("content-length", ignoreCase = true) }.map { line ->
                val raw = line.substringAfter(':', "").trim()
                if (raw.isEmpty() || !raw.all { it in '0'..'9' }) return null
                raw.toLongOrNull() ?: return null
            }
            return if (values.isEmpty()) 0L else values.first().takeIf { first -> values.all { it == first } }
        }

    val hasContentLength: Boolean get() = header("content-length") != null

    val hasTransferEncoding: Boolean get() = header("transfer-encoding") != null

    /**
     * The headers without those meant for one hop only (RFC 9110 §7.6.1) and those `Connection`
     * names. `Upgrade` stays only when [keepUpgrade] is true (WebSocket handshakes, 101 answers).
     */
    fun passedOn(keepUpgrade: Boolean): List<String> {
        val strip = HashSet(HOP_BY_HOP)
        headers.filter { nameOf(it).equals("connection", ignoreCase = true) }
            .flatMap { it.substringAfter(':', "").split(',') }
            .mapTo(strip) { it.trim().lowercase() }
        if (keepUpgrade) strip -= "upgrade" else strip += "upgrade"
        return headers.filterNot { nameOf(it).lowercase() in strip }
    }

    private fun nameOf(line: String): String = line.substringBefore(':').trim()

    private companion object {
        val HOP_BY_HOP = setOf("connection", "keep-alive", "proxy-connection", "proxy-authenticate", "proxy-authorization", "te", "trailer")
    }
}

/**
 * Puts a head together from what arrives, looking at each byte once. A line may end with a line feed
 * alone and be continued on the next (RFC 9112 §2.2, §5.2), as old servers do; empty lines before the
 * first are skipped.
 */
internal class HttpHeadReader {
    private var bytes = ByteArray(INITIAL)
    private var size = 0
    private var lineStart = 0
    private var next = 0
    private val lines = ArrayList<String>()

    /** Whether the head has grown past what any is allowed to be. */
    val tooLong: Boolean get() = size >= MAX_SIZE

    /** Takes [count] bytes of [data]; the head once it is complete, null while more has to come. */
    fun add(data: ByteArray, count: Int = data.size): HttpHead? {
        if (size + count > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + count))
        data.copyInto(bytes, size, 0, count)
        size += count
        while (next < size) {
            if (bytes[next++] != LF) continue
            val end = if (next - 2 >= lineStart && bytes[next - 2] == CR) next - 2 else next - 1
            // A carriage return on its own ends a line for some readers: a space, as RFC 9112 §2.2 has it.
            val line = String(bytes, lineStart, end - lineStart, Charsets.ISO_8859_1).replace('\r', ' ')
            lineStart = next
            when {
                line.isEmpty() && lines.isEmpty() -> Unit
                line.isEmpty() -> return HttpHead(lines, bytes.copyOfRange(next, size))
                line[0].let { it == ' ' || it == '\t' } && lines.size > 1 -> lines[lines.lastIndex] += " " + line.trim()
                else -> lines += line
            }
        }
        return null
    }

    companion object {
        const val MAX_SIZE = 64 * 1024
        private const val INITIAL = 8 * 1024
        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()
    }
}

/**
 * The host and port of a `CONNECT` request (RFC 9110 §9.3.6: `host:port` or `[ipv6]:port`); null for
 * anything else, such as a path, a user name, or a port outside 1..65535.
 */
internal fun parseConnectTarget(target: String): Pair<String, Int>? {
    if (target.isEmpty() || target.any { it.isWhitespace() || it in "/?#@" }) return null
    val host: String
    val portText: String
    if (target.startsWith('[')) {
        val close = target.indexOf(']')
        if (close <= 1 || target.getOrNull(close + 1) != ':') return null
        host = target.substring(1, close)
        portText = target.substring(close + 2)
    } else {
        val colon = target.indexOf(':')
        if (colon <= 0 || colon != target.lastIndexOf(':')) return null
        host = target.substring(0, colon)
        portText = target.substring(colon + 1)
    }
    if (portText.isEmpty() || !portText.all { it in '0'..'9' }) return null
    val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return host to port
}
