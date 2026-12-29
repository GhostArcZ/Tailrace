package com.tailrace.app.engine.stream

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException

/** Fetches HLS playlists and turns them into what the UI and the download task need. */
class HlsLoader(private val client: OkHttpClient) {
    private val fetcher = ManifestFetcher(client)

    private suspend fun fetch(url: String, session: BrowserSession?): FetchedManifest = fetcher.fetch(url, session)

    /** Looks at [url] and says whether and how it can be downloaded. */
    suspend fun probe(url: String, session: BrowserSession?): StreamProbe = try {
        probe(fetch(url, session), session)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        StreamProbe.Unreachable
    } catch (e: IllegalArgumentException) {
        // An address OkHttp can't use (a playlist entry with a bad host): nothing to read there.
        StreamProbe.Unreachable
    }

    /** [probe] for a playlist already fetched (see [StreamLoader.probe]). */
    suspend fun probe(first: FetchedManifest, session: BrowserSession?): StreamProbe {
        try {
            if (first.code !in 200..299) return StreamProbe.HttpError(first.code)
            // Too big to read whole: no end marker could be seen, so it can't be judged (or saved).
            if (first.tooLarge) return StreamProbe.Refused(StreamRefusal.UNSUPPORTED)
            val playlist = HlsParser.parse(first.text.orEmpty(), first.finalUrl) ?: return StreamProbe.NotAStream
            return when (playlist) {
                is HlsPlaylist.Media -> {
                    playlist.refusal?.let { return StreamProbe.Refused(it) }
                    val quality = StreamQuality("", first.finalUrl, null, 0, null, null)
                    val found = success(first.finalUrl, listOf(quality), playlist, audioOnly = false)
                    // No master, so no bit rate: the size of a few parts tells about how big the whole is.
                    StreamProbe.Success(found.info.copy(approxBytes = approxBytes(playlist, session)))
                }
                is HlsPlaylist.Master -> probeMaster(first.finalUrl, playlist, session)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return StreamProbe.Unreachable
        } catch (e: IllegalArgumentException) {
            // An address OkHttp can't use (a playlist entry with a bad host): nothing to read there.
            return StreamProbe.Unreachable
        }
    }

    /** Reads a playlist a page asked for, to decide whether to offer it and what else belongs to it. Never throws. */
    suspend fun classify(url: String, session: BrowserSession?): StreamClassification = try {
        classify(fetch(url, session), session)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        StreamClassification.Failed
    } catch (e: IllegalArgumentException) {
        StreamClassification.Unusable
    }

    /** [classify] for a playlist already read (one told apart by its content, see [StreamLoader.classify]). */
    suspend fun classify(fetched: FetchedManifest, session: BrowserSession?): StreamClassification = try {
        if (fetched.code !in 200..299) return StreamClassification.Failed
        when (val playlist = HlsParser.parse(fetched.text.orEmpty(), fetched.finalUrl)) {
            is HlsPlaylist.Media ->
                StreamClassification(playlist.refusal == null, (playlist.parts.map { it.url } + listOfNotNull(playlist.init?.url)).toSet())
            is HlsPlaylist.Master -> {
                val hide = playlist.variants.map { it.url }.toSet() + playlist.renditions.mapNotNull { it.url }
                // The best quality tells whether the stream can be saved at all (not live, not protected).
                val supported = playlist.variants.filter { StreamCodecs.supported(it.codecs) }.distinctBy { it.url }
                // The best quality whose playlist can be read: one quality's address may be refused
                // (a token for another quality, a server down) while the others play.
                var best: HlsVariant? = null
                var media: HlsPlaylist.Media? = null
                for (variant in supported.sortedByDescending { it.bandwidth }.take(QUALITIES_TRIED)) {
                    media = readMedia(variant.url, session)
                    if (media != null) {
                        best = variant
                        break
                    }
                }
                // Not one quality could be read (the network, a refused token): worth reading again later.
                if (media == null && supported.isNotEmpty()) return StreamClassification.Failed
                val usable = media != null && media.refusal == null
                // Each quality's parts, so the page's requests for them tell which quality its player
                // is on (it asks for a quality's playlist once, its parts all along).
                val qualityOf = HashMap<String, String>()
                if (usable) {
                    for (variant in supported.sortedByDescending { it.bandwidth }.take(MAX_QUALITIES_READ)) {
                        val parts = if (variant === best) media else readMedia(variant.url, session)
                        parts?.parts?.forEach { qualityOf[it.url] = variant.url }
                        parts?.init?.let { qualityOf[it.url] = variant.url }
                    }
                }
                // The separate sound (and subtitle) tracks' pieces, their small init files among them,
                // belong to the stream too: never offered as videos of their own.
                val trackParts = HashSet<String>()
                if (usable) {
                    for (url in playlist.renditions.mapNotNull { it.url }.distinct().take(MAX_TRACKS_READ)) {
                        readMedia(url, session)?.let { track -> track.parts.mapTo(trackParts) { it.url }; track.init?.let { trackParts += it.url } }
                    }
                }
                StreamClassification(usable, hide + qualityOf.keys + trackParts, qualityOf)
            }
            else -> StreamClassification.NotAPlaylist
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        StreamClassification.Failed
    } catch (e: IllegalArgumentException) {
        StreamClassification.Unusable
    }

    /**
     * [current], in one try: anything that goes wrong keeps the stored addresses.
     */
    suspend fun refreshed(masterUrl: String, videoUrl: String, audioUrl: String?, session: BrowserSession?): Pair<String, String?> = try {
        current(masterUrl, videoUrl, audioUrl, session)
    } catch (e: StreamException) {
        videoUrl to audioUrl
    }

    /**
     * The addresses to download now: when [masterUrl] is a master playlist, its qualities are read
     * again, and the stored [videoUrl] and [audioUrl] are matched (see [freshest]) to the current
     * ones, whose signed tokens are fresh. One that isn't in it any more keeps its stored address.
     * Throws [StreamException] when the master can't be read.
     */
    suspend fun current(masterUrl: String, videoUrl: String, audioUrl: String?, session: BrowserSession?): Pair<String, String?> {
        if (masterUrl == videoUrl) return videoUrl to audioUrl
        val master = readMaster(masterUrl, session) ?: return videoUrl to audioUrl
        val video = freshest(videoUrl, master.variants.map { it.url }) ?: videoUrl
        val audio = audioUrl?.let { a -> freshest(a, master.renditions.filter { it.type.equals("AUDIO", ignoreCase = true) }.mapNotNull { it.url }) ?: a }
        return video to audio
    }

    /**
     * The current address of the subtitles stored as [subtitleUrl], from the master playlist; null
     * when it doesn't list them. Tracks that share a path are told apart by [language] (their name,
     * for one without), then as in [freshest]. Throws [StreamException] when the master can't be read.
     */
    suspend fun currentSubtitle(masterUrl: String, subtitleUrl: String, language: String?, session: BrowserSession?): String? =
        readMaster(masterUrl, session)?.renditions.orEmpty()
            .filter { it.type.equals("SUBTITLES", ignoreCase = true) && it.url != null && samePath(it.url, subtitleUrl) }
            .maxWithOrNull(compareBy({ language != null && (it.language ?: it.name) == language }, { sharedParameters(it.url!!, subtitleUrl) }))
            ?.url

    /** Null when [url] isn't a master playlist. */
    private suspend fun readMaster(url: String, session: BrowserSession?): HlsPlaylist.Master? {
        val fetched = try {
            fetch(url, session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw StreamException.Network("Could not reach the playlist: ${e.message}", e)
        }
        if (fetched.code !in 200..299) throw StreamException.Status(fetched.code)
        return HlsParser.parse(fetched.text.orEmpty(), fetched.finalUrl) as? HlsPlaylist.Master
    }

    /**
     * Which of [candidates] is [stored] with a newer token: the one with the same path. Where the
     * query tells several apart (`media.m3u8?q=720&sig=…`), the one with the most of it unchanged.
     * Null when that leaves more than one: a guess could join the parts of two qualities.
     */
    private fun freshest(stored: String, candidates: List<String>): String? {
        val same = candidates.distinct().filter { samePath(it, stored) }.groupBy { sharedParameters(it, stored) }
        return same.maxByOrNull { it.key }?.value?.singleOrNull()
    }

    private fun sharedParameters(a: String, b: String): Int {
        val first = a.toHttpUrlOrNull() ?: return 0
        val second = b.toHttpUrlOrNull() ?: return 0
        return first.queryParameterNames.count { it in second.queryParameterNames && first.queryParameterValues(it) == second.queryParameterValues(it) }
    }

    private fun samePath(a: String, b: String): Boolean {
        fun key(u: String) = u.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}${it.encodedPath}" } ?: u
        return key(a) == key(b)
    }

    private suspend fun probeMaster(url: String, master: HlsPlaylist.Master, session: BrowserSession?): StreamProbe {
        // Only qualities that can be saved: a master often repeats a height in HEVC, Dolby Vision or with E-AC-3 sound.
        val variants = master.variants.distinctBy { it.url }.filter { StreamCodecs.supported(it.codecs) }.sortedByDescending { it.bandwidth }
        if (variants.isEmpty()) return StreamProbe.Refused(StreamRefusal.UNSUPPORTED)
        val qualities = StreamCodecs.distinctLabels(
            StreamQualities.bestFirst(variants.map { v -> StreamQuality(label(v), v.url, audioUrlFor(v, master.renditions), v.bandwidth, v.width, v.height, v.codecs, v.frameRate) }),
        )
        // Check up to QUALITIES_TRIED top variants (matching classify()): a broken top variant shouldn't fail the stream.
        var media: HlsPlaylist.Media? = null
        var firstHttpError: Int? = null
        var firstRefusal: StreamRefusal? = null
        var unreachable = false
        for (q in qualities.take(QUALITIES_TRIED)) {
            val fetched = fetchOrNull(q.videoUrl, session)
            if (fetched == null) {
                unreachable = true
                continue
            }
            if (fetched.code !in 200..299) {
                if (firstHttpError == null) firstHttpError = fetched.code
                continue
            }
            val parsed = HlsParser.parse(fetched.text.orEmpty(), fetched.finalUrl) as? HlsPlaylist.Media ?: continue
            val refusal = parsed.refusal
            if (refusal != null) {
                if (firstRefusal == null) firstRefusal = refusal
                continue
            }
            media = parsed
            break
        }
        if (media == null) {
            firstRefusal?.let { return StreamProbe.Refused(it) }
            firstHttpError?.let { return StreamProbe.HttpError(it) }
            if (unreachable) return StreamProbe.Unreachable
            return StreamProbe.Refused(StreamRefusal.UNSUPPORTED)
        }
        val audioOnly = variants.all { v -> v.codecs != null && !StreamCodecs.hasVideoCodec(v.codecs) }
        // WebVTT subtitle playlists (EXT-X-MEDIA TYPE=SUBTITLES), each language once.
        val subtitles = master.renditions
            .filter { it.type.equals("SUBTITLES", ignoreCase = true) && it.url != null }
            .distinctBy { it.url }
            .map { SubtitleTrack(it.name ?: it.language.orEmpty(), it.language, it.url!!, playlist = true) }
        return StreamProbe.Success(success(url, qualities, media, audioOnly).info.copy(subtitles = subtitles))
    }

    /** A quality's media playlist, or null when it can't be read: the server of one may be gone while the others play. */
    private suspend fun readMedia(url: String, session: BrowserSession?): HlsPlaylist.Media? =
        fetchOrNull(url, session)?.takeIf { it.code in 200..299 }?.let { HlsParser.parse(it.text.orEmpty(), it.finalUrl) as? HlsPlaylist.Media }

    /** One playlist of several; null when it can't be reached, or has no address that can be asked. */
    private suspend fun fetchOrNull(url: String, session: BrowserSession?): FetchedManifest? = try {
        fetch(url, session)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /**
     * About how big a media playlist's video is: its parts' own byte ranges when it has them, else
     * the size of its first and middle parts (asked with HEAD) over their length, times the whole
     * length. Null when the server doesn't say.
     */
    private suspend fun approxBytes(media: HlsPlaylist.Media, session: BrowserSession?): Long? {
        val parts = media.parts
        if (parts.isEmpty() || media.durationSec <= 0) return null
        if (parts.all { it.length != null }) return parts.sumOf { it.length!! } + (media.init?.length ?: 0)
        var bytes = 0L
        var seconds = 0.0
        for (part in listOf(parts.first(), parts[parts.size / 2]).distinct()) {
            if (part.durationSec <= 0) continue
            val size = part.length ?: fetcher.contentLength(part.url, session) ?: continue
            bytes += size
            seconds += part.durationSec
        }
        if (bytes <= 0 || seconds <= 0) return null
        return (bytes / seconds * media.durationSec).toLong()
    }

    private fun success(url: String, qualities: List<StreamQuality>, media: HlsPlaylist.Media, audioOnly: Boolean): StreamProbe.Success =
        StreamProbe.Success(
            StreamInfo(
                manifestUrl = url,
                qualities = qualities,
                durationSec = media.durationSec,
                container = media.container,
                audioOnly = audioOnly,
                fileName = suggestFileName(url, audioOnly),
            ),
        )

    /**
     * The tracks to download for a quality, as a plan. Throws [StreamException] when the playlist
     * can't be read, can't be saved, or [expectedParts] says it changed since the download began.
     */
    suspend fun plan(videoUrl: String, audioUrl: String?, session: BrowserSession?): StreamPlan {
        val video = mediaPlaylist(videoUrl, session)
        val tracks = mutableListOf<StreamTrack>()
        if (audioUrl == null) {
            tracks += StreamTrack(TrackKind.MUXED, video.container, video.init, video.parts)
        } else {
            val audio = mediaPlaylist(audioUrl, session)
            tracks += StreamTrack(TrackKind.VIDEO, video.container, video.init, video.parts)
            tracks += StreamTrack(TrackKind.AUDIO, audio.container, audio.init, audio.parts)
        }
        return StreamPlan(tracks)
    }

    private suspend fun mediaPlaylist(url: String, session: BrowserSession?): HlsPlaylist.Media {
        val fetched = try {
            fetch(url, session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw StreamException.Network("Could not reach the playlist: ${e.message}", e)
        }
        if (fetched.code !in 200..299) throw StreamException.Status(fetched.code)
        val parsed = HlsParser.parse(fetched.text.orEmpty(), fetched.finalUrl)
        val media = parsed as? HlsPlaylist.Media ?: throw StreamException.Refused(StreamRefusal.UNSUPPORTED)
        media.refusal?.let { throw StreamException.Refused(it) }
        return media
    }

    companion object {
        /** "1080p" for a picture of that height, else its bit rate. */
        fun label(v: HlsVariant): String = when {
            v.height != null && v.height > 0 -> StreamCodecs.heightLabel(v.height, v.frameRate)
            v.bandwidth > 0 -> "%.1f Mbps".format(java.util.Locale.US, v.bandwidth / 1_000_000.0)
            else -> ""
        }

        /**
         * The sound of a variant when it is a track of its own: the default rendition of its group,
         * else the first. Null also when that one is in the picture's own file (it has no address).
         */
        fun audioUrlFor(v: HlsVariant, renditions: List<HlsRendition>): String? {
            val group = v.audioGroup ?: return null
            val candidates = renditions.filter { it.type.equals("AUDIO", true) && it.groupId == group }
            return (candidates.firstOrNull { it.isDefault } ?: candidates.firstOrNull())?.url
        }

        private val genericNames = setOf(
            "index", "master", "playlist", "manifest", "media", "main", "stream", "hls", "chunklist", "video",
            "prog_index", "playlist_vod", "mono", "stereo",
        )

        /** The most qualities of a master read for their parts when a page's playlist is looked at. */
        const val MAX_QUALITIES_READ = 8

        /** Sound and subtitle tracks whose pieces are read to keep them out of the page's videos. */
        private const val MAX_TRACKS_READ = 4

        /** Qualities tried, best first, for one whose playlist can be read. */
        private const val QUALITIES_TRIED = 3

        /** A name for the video from its link: the last path part that says something, else the host. */
        fun suggestFileName(url: String, audioOnly: Boolean = false): String {
            val parsed = url.toHttpUrlOrNull()
            val segments = parsed?.pathSegments.orEmpty().filter { it.isNotBlank() }
            val names = segments.map { it.substringBeforeLast('.') }
            val pick = names.lastOrNull { n -> n.lowercase() !in genericNames && !n.all { it.isDigit() } && n.length > 1 }
                ?: parsed?.host
                ?: "video"
            val base = HttpHeaders.sanitizeFileName(pick.replace('/', '_').replace('\\', '_')).ifEmpty { "video" }
            return base + if (audioOnly) ".m4a" else ".mp4"
        }
    }
}

/** Why a plan couldn't be made. The task turns these into [com.tailrace.app.engine.TransferException]s. */
sealed class StreamException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Network(message: String, cause: Throwable) : StreamException(message, cause)
    class Status(val code: Int) : StreamException("HTTP $code")
    class Refused(val reason: StreamRefusal) : StreamException("Stream refused: $reason")
}
