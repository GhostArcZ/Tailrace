package com.tailrace.app.domain.model

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object Links {
    /**
     * The longest link the app takes. Servers refuse far shorter ones, and a database row that holds
     * one of megabytes couldn't be read back.
     */
    private const val MAX_LENGTH = 64 * 1024

    /** Returns the trimmed link if it is an http(s) URL with a host, otherwise null. */
    fun normalize(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH || trimmed.any { it.isWhitespace() }) return null
        // The same parser the downloads use. java.net.URI is stricter than real links are: it
        // rejects brackets, pipes and other characters that servers and browsers accept.
        trimmed.toHttpUrlOrNull() ?: return null
        return trimmed
    }

    /**
     * An apostrophe is part of a link ("…/it's.zip"), unless one opened the link as a quotation
     * mark ('https://…'). One at the end is the sentence's ([TRAILING_PUNCTUATION]).
     */
    private val urlInText = Regex("""(?<=')https?://[^\s<>"'`]+|(?<!')https?://[^\s<>"`]+""", RegexOption.IGNORE_CASE)

    /**
     * The first web link in shared text ("Look at this: https://…"), without trailing
     * punctuation. Null when there's none.
     */
    fun firstUrlIn(text: String): String? =
        urlInText.find(text)?.value?.let(::withoutTrailingPunctuation)?.let(::normalize)

    /**
     * [url] without the sentence's punctuation after it. A closing bracket belongs to the link when
     * it was opened there ("…/Foo_(bar)"), and to the sentence when not ("(see https://…)").
     */
    private fun withoutTrailingPunctuation(url: String): String {
        var end = url.length
        // How many more of each bracket close than open in what is left: counted once, as shared text can be very long.
        val unopened = IntArray(BRACKETS.size)
        for (c in url) BRACKETS.forEachIndexed { i, (open, close) -> if (c == close) unopened[i]++ else if (c == open) unopened[i]-- }
        while (end > 0) {
            val last = url[end - 1]
            val bracket = BRACKETS.indexOfFirst { it.second == last }
            if (bracket < 0 && last !in TRAILING_PUNCTUATION || bracket >= 0 && unopened[bracket] <= 0) break
            if (bracket >= 0) unopened[bracket]--
            end--
        }
        return url.substring(0, end)
    }

    private val BRACKETS = listOf('(' to ')', '[' to ']', '{' to '}')
    private const val TRAILING_PUNCTUATION = ".,;:!?»”'’"

    /** Every web link in [text], in order, each once (a list pasted or shared at once). */
    fun allUrlsIn(text: String): List<String> =
        urlInText.findAll(text)
            .mapNotNull { withoutTrailingPunctuation(it.value).let(::normalize) }
            .distinct()
            .toList()

    /**
     * A web address after "tr=" or "ws=" belongs to a magnet link whose name wasn't encoded (a space
     * in it ends what is taken for the link). Apostrophes are as in [urlInText].
     */
    private val linkInText = Regex(
        """(?<=')(?:magnet:\?|https?://)[^\s<>"'`]+|(?<!')magnet:\?[^\s<>"`]+|(?<!'|\b(?:tr|ws|xs|as)(?:\.\d{1,3})?=)https?://[^\s<>"`]+""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Every link in [text] that can be downloaded, in order, each once: web links and magnet links
     * (one per torrent, whatever else two of them say). A tracker's address inside a magnet link is
     * part of it, not a link of its own.
     */
    fun allLinksIn(text: String): List<String> =
        linkInText.findAll(text)
            .mapNotNull { found ->
                val link = withoutTrailingPunctuation(found.value)
                if (link.startsWith("magnet:", ignoreCase = true)) link.takeIf(MagnetLinks::isMagnet) else normalize(link)
            }
            .distinctBy { MagnetLinks.infoHash(it.takeIf(MagnetLinks::isMagnet).orEmpty()) ?: it }
            .toList()

    /** A piece of a link's path as it reads: "%20" is a space, and a "+" is a plus (only a query's is a space). */
    fun decodeSegment(segment: String): String? =
        runCatching { java.net.URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8") }.getOrNull()

    /** Last path segment, decoded; falls back to the host when the path is empty. */
    fun fileNameFrom(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return "download"
        // Path segments come back percent-decoded; a trailing slash leaves an empty last one.
        return parsed.pathSegments.lastOrNull { it.isNotBlank() } ?: parsed.host
    }
}
