package com.tailrace.app.engine.stream

/** WebVTT subtitles as a stream hands them out, made into one file. */
object Subtitles {
    /** A subtitle file larger than this is no subtitle file. */
    const val MAX_BYTES = 8 * 1024 * 1024

    /**
     * The pieces of an HLS subtitle playlist as one WebVTT file: the first piece's header, then
     * the cues of every piece (each piece repeats the header and its `X-TIMESTAMP-MAP`, which go).
     */
    fun join(pieces: List<String>): String {
        if (pieces.isEmpty()) return "WEBVTT\n"
        val out = StringBuilder()
        pieces.forEachIndexed { i, raw ->
            val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
            if (i == 0) {
                // The header without the timestamp map (it refers to the stream's clock, not the file's).
                out.append(text.lines().filterNot { it.startsWith("X-TIMESTAMP-MAP") }.joinToString("\n").trimEnd()).append("\n\n")
            } else {
                // Everything after the header block (up to its first blank line).
                val body = text.substringAfter("\n\n", "").trim()
                if (body.isNotEmpty()) out.append(body).append("\n\n")
            }
        }
        return out.toString().trimEnd() + "\n"
    }

    /** A language tag fit for a file name ("en", "pt-BR"); null when there is nothing usable. */
    fun safeTag(tag: String): String? = tag.trim().filter { it.isLetterOrDigit() || it == '-' }.take(16).ifEmpty { null }
}
