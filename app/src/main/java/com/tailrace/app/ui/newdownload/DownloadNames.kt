package com.tailrace.app.ui.newdownload

import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.http.HttpHeaders

/** The name the New download sheet suggests for what a link turned out to be. */
object DownloadNames {
    private const val MAX_TITLE_NAME = 80

    /**
     * A file is named as the server says, or after its link. A video picked from a page's videos
     * ([videoTitle]: the name the list gave it) is named after it instead, unless the server named
     * the file itself: a name a server gives is meant, one made from a link often isn't.
     */
    fun forFile(result: ProbeResult, videoTitle: String?): String {
        if (result.nameFromServer || videoTitle == null) return result.fileName
        val title = clean(videoTitle) ?: return result.fileName
        val ext = result.fileName.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 5 } ?: "mp4"
        return "$title.$ext"
    }

    /** A video found on a page is named after it (or the page), as a browser would; otherwise after its link. */
    fun forStream(info: StreamInfo, title: String?): String {
        val clean = title?.let(::clean) ?: return info.fileName
        return clean + "." + info.fileName.substringAfterLast('.', "mp4")
    }

    /** What a video called [title] is named, without its extension. */
    fun ofTitle(title: String): String = clean(title).orEmpty()

    /**
     * A title as a file name. Slashes and colons are common in titles ("Part 1/3: Intro") and the
     * file-name cleaner would cut at a slash and turn a colon into "_": they become " - " first.
     */
    private fun clean(title: String): String? {
        val readable = title.replace(Regex("\\s*[/\\\\:]+\\s*"), " - ")
        return HttpHeaders.sanitizeFileName(readable).trim().take(MAX_TITLE_NAME).trim().trim('-').trim().takeIf { it.isNotEmpty() }
    }

    /** [name] with the extension of the file [quality] is saved as (.webm for VP9/Opus, else as it was). */
    fun withContainer(name: String, quality: com.tailrace.app.engine.stream.StreamQuality): String {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            quality.container == com.tailrace.app.engine.stream.StreamCodecs.Container.WEBM -> "$base.webm"
            // Back from a WebM quality to an MP4 one: the name it had before (audio alone is .m4a).
            ext == "webm" -> "$base.mp4"
            else -> name
        }
    }
}
