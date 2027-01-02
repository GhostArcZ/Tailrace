package com.tailrace.app.engine.http

import okhttp3.Response
import java.net.URLDecoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Parsed `Content-Range: bytes start-end/total` (total null when the server sends `*`, or a number no file has). */
data class ContentRange(val start: Long, val endInclusive: Long, val total: Long?)

object HttpHeaders {
    const val RETRY_AFTER = "Retry-After"
    private const val DATE = "Date"

    private val contentRange = Regex("""^\s*bytes\s+(\d+)-(\d+)/(\d+|\*)\s*$""", RegexOption.IGNORE_CASE)
    private val unsatisfied = Regex("""^\s*bytes\s+\*/(\d+)\s*$""", RegexOption.IGNORE_CASE)

    fun parseContentRange(value: String?): ContentRange? {
        if (value == null) return null
        contentRange.matchEntire(value)?.let { m ->
            val (start, end, total) = m.destructured
            val range = ContentRange(start.toLongOrNull() ?: return null, end.toLongOrNull() ?: return null, total.toLongOrNull())
            // One that ends before it begins, or past the end of the file, is none (RFC 9110 §14.4).
            return range.takeIf { it.endInclusive >= it.start && (it.total == null || it.endInclusive < it.total) }
        }
        return null
    }

    /** The size [response] says its body has; null when it says none, or something that is no size. */
    fun contentLengthOf(response: Response): Long? = response.header(CONTENT_LENGTH)?.toLongOrNull()?.takeIf { it >= 0 }

    /** Total size from a 416 response's `bytes * /total`. */
    fun parseUnsatisfiedTotal(value: String?): Long? = value?.let { unsatisfied.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }

    /** `Range` header value for resuming [start]..[endInclusive] (open-ended when end < 0). */
    fun rangeHeader(start: Long, endInclusive: Long): String =
        if (endInclusive < 0) "bytes=$start-" else "bytes=$start-$endInclusive"

    /**
     * Validator for `If-Range`. Only a strong ETag may be used (RFC 9110 §13.1.5); otherwise
     * fall back to `Last-Modified`. Null means the server gave nothing to validate against, or
     * something no request can say back (OkHttp reads more than it sends).
     */
    fun ifRangeValidator(etag: String?, lastModified: String?): String? =
        listOfNotNull(etag?.takeUnless { it.startsWith("W/") }, lastModified).firstOrNull { value -> value.all { it in ' '..'~' } }

    /**
     * File name from `Content-Disposition`, preferring the RFC 5987 `filename*` form.
     * What can't be in a file name is replaced (see [sanitizeFileName]).
     */
    fun fileNameFromContentDisposition(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val params = splitParams(value)
        val extended = params["filename*"]?.let(::decodeExtended)
        val plain = params["filename"]
        return (extended ?: plain)?.let(::sanitizeFileName)?.takeIf { it.isNotBlank() }
    }

    /**
     * The last part of [name] as a file can be called: without the characters folders refuse, and without
     * the invisible ones that turn the direction of text, which can make "…gpj.apk" read as a picture.
     */
    fun sanitizeFileName(name: String): String =
        cleaned(name.substringAfterLast('/').substringAfterLast('\\'))
            .trim()
            .trim('.')
            .let(::shortened)

    /** [part] of a path with what a name can't have replaced; the marks right-to-left names are written with stay. */
    fun cleaned(part: String): String = buildString(part.length) {
        for (c in part) {
            when {
                c.code < 0x20 || c == '\u007f' || c in "<>:\"|?*" -> append('_')
                c !in DIRECTION_OVERRIDES && c !in DIRECTION_ISOLATES -> append(c)
            }
        }
    }

    /** [name] cut to what a file name may be, its extension kept: without it the file opens in no app. */
    private fun shortened(name: String): String {
        if (name.length <= MAX_NAME_LENGTH) return name
        val ext = name.substringAfterLast('.', "").takeIf { it.length in 1..MAX_EXTENSION_LENGTH }?.let { ".$it" }.orEmpty()
        val base = name.take(MAX_NAME_LENGTH - ext.length)
        // Never half of a character that takes two places (an emoji).
        return (if (base.last().isHighSurrogate()) base.dropLast(1) else base).trimEnd(' ', '.') + ext
    }

    private fun splitParams(value: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var i = 0
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var quoted = false
        while (i < value.length) {
            val c = value[i]
            when {
                c == '"' -> { quoted = !quoted; current.append(c) }
                c == '\\' && quoted && i + 1 < value.length -> { current.append(value[i + 1]); i++ }
                c == ';' && !quoted -> { parts += current.toString(); current.clear() }
                else -> current.append(c)
            }
            i++
        }
        parts += current.toString()
        for (part in parts) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = part.substring(0, eq).trim().lowercase()
            val raw = part.substring(eq + 1).trim()
            result[key] = raw.removeSurrounding("\"")
        }
        return result
    }

    /**
     * How many seconds a `Retry-After` [value] asks to wait: a number of seconds, or a date (RFC 9110
     * §10.2.3). A date is measured from the server's own [date] header, so a phone whose clock is
     * wrong waits as long as was meant. Null when it says neither, or a time that has passed.
     */
    fun retryAfterSeconds(value: String?, date: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        val text = value?.trim() ?: return null
        text.toLongOrNull()?.let { return it.takeIf { seconds -> seconds >= 0 } }
        val until = parseDate(text) ?: return null
        val from = date?.let { parseDate(it.trim()) } ?: Instant.ofEpochMilli(nowMs)
        // Rounded up: a second early is still too early.
        return Duration.between(from, until).toMillis().takeIf { it > 0 }?.let { (it + 999) / 1000 }
    }

    private fun parseDate(text: String): Instant? =
        try {
            ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        } catch (e: DateTimeException) {
            null
        }

    /** RFC 5987: `charset'lang'percent-encoded`. */
    private fun decodeExtended(value: String): String? {
        val parts = value.split('\'', limit = 3)
        if (parts.size != 3) return null
        val charset = runCatching { Charset.forName(parts[0].ifBlank { "UTF-8" }) }.getOrDefault(StandardCharsets.UTF_8)
        return runCatching { URLDecoder.decode(parts[2].replace("+", "%2B"), charset.name()) }.getOrNull()
    }

    /** Embeddings and overrides, and isolates: they rearrange the text after them. */
    private val DIRECTION_OVERRIDES = '\u202a'..'\u202e'
    private val DIRECTION_ISOLATES = '\u2066'..'\u2069'

    private const val CONTENT_LENGTH = "Content-Length"
    private const val MAX_NAME_LENGTH = 200
    private const val MAX_EXTENSION_LENGTH = 16

    /** How long [response] asks to wait before another try, in seconds (see [retryAfterSeconds]). */
    fun retryAfterOf(response: Response): Long? = retryAfterSeconds(response.header(RETRY_AFTER), response.header(DATE))
}
