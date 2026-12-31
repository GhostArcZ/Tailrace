package com.tailrace.app.engine.stream

import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.engine.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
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

    private fun network(session: BrowserSession?) = ManifestSource { fetch(it, session) }

    /**
     * [probe] for a playlist already fetched (see [StreamLoader.probe]), whose own playlists come from
     * [source]. [sized]: a stream that doesn't say its bit rate has a few of its parts asked for their size.
     */
    suspend fun probe(first: FetchedManifest, session: BrowserSession?, source: ManifestSource = network(session), sized: Boolean = true): StreamProbe {
        try {
            if (first.code !in 200..299) return StreamProbe.HttpError(first.code)
            // Too big to read whole: no end marker could be seen, so it can't be judged (or saved).
            if (first.tooLarge) return StreamProbe.Refused(StreamRefusal.UNSUPPORTED)
            val playlist = first.hls ?: return StreamProbe.NotAStream
            return when (playlist) {
                is HlsPlaylist.Media -> {
                    playlist.refusal?.let { return StreamProbe.Refused(it) }
                    val quality = StreamQuality("", first.finalUrl, null, 0, null, null)
                    val found = success(first.finalUrl, listOf(quality), playlist, audioOnly = false)
                    // No master, so no bit rate: the size of a few parts tells about how big the whole is.
                    if (sized) sized(found, playlist, session) else found
                }
                is HlsPlaylist.Master -> probeMaster(first.finalUrl, playlist, source)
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

    /** Whether a page's playlist is one to offer, and what else belongs to it (see [look]). */
    private suspend fun classify(fetched: FetchedManifest, source: ManifestSource): StreamClassification = try {
        when (val playlist = fetched.hls) {
            is HlsPlaylist.Media ->
                StreamClassification(playlist.refusal == null, own(playlist))
            is HlsPlaylist.Master -> {
                val hide = own(playlist)
                // The best quality tells whether the stream can be saved at all (not live, not protected).
                val supported = qualitiesOf(playlist)
                // The best quality whose playlist can be read: one quality's address may be refused
                // (a token for another quality, a server down) while the others play.
                var best: String? = null
                var media: HlsPlaylist.Media? = null
                for (variant in supported.take(QUALITIES_TRIED)) {
                    media = readMedia(variant.videoUrl, source)
                    if (media != null) {
                        best = variant.videoUrl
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
                    for (variant in qualitiesRead(playlist)) {
                        val parts = if (variant.url == best) media else readMedia(variant.url, source)
                        parts?.parts?.forEach { qualityOf[it.url] = variant.url }
                        parts?.init?.let { qualityOf[it.url] = variant.url }
                    }
                }
                // The separate sound (and subtitle) tracks' pieces, their small init files among them,
                // belong to the stream too: never offered as videos of their own.
                val trackParts = HashSet<String>()
                if (usable) {
                    for (url in tracksRead(playlist)) {
                        readMedia(url, source)?.let { track -> track.parts.mapTo(trackParts) { it.url }; track.init?.let { trackParts += it.url } }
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
     * [probe] and [classify] of the playlist [first] in one, with nothing read twice. [early] hears as
     * soon as it is known that it can be saved: its best quality is read then, and the others, its
     * tracks' and its size follow, several at a time.
     */
    suspend fun look(first: FetchedManifest, session: BrowserSession?, early: (StreamLook) -> Unit): StreamLook = supervisorScope {
        val reads = ManifestReads(this, network(session))
        val probe = probe(first, session, reads, sized = false)
        val playlist = first.takeIf { probe is StreamProbe.Success }?.hls
        val look = when (playlist) {
            is HlsPlaylist.Media -> {
                val parts = classify(first, reads)
                early(StreamLook(probe, parts))
                StreamLook(sized(probe as StreamProbe.Success, playlist, session), parts)
            }
            is HlsPlaylist.Master -> {
                val known = HashMap<String, String>()
                for ((url, read) in reads.done()) (read.hls as? HlsPlaylist.Media)?.let { own(it).associateWithTo(known) { url } }
                early(StreamLook(probe, StreamClassification(true, own(playlist) + known.keys, known)))
                reads.ahead(qualitiesRead(playlist).map { it.url } + tracksRead(playlist))
                StreamLook(probe, classify(first, reads))
            }
            // Why it can't be saved is known; what it names isn't to be offered by itself either.
            null -> StreamLook(probe, if (probe is StreamProbe.Refused) StreamClassification(false, first.hls?.let(::own).orEmpty()) else classify(first, reads))
        }
        // Nothing still being read is of use any more.
        coroutineContext.cancelChildren()
        look
    }

    /** The addresses a playlist names. */
    private fun own(playlist: HlsPlaylist): Set<String> = when (playlist) {
        is HlsPlaylist.Media -> (playlist.parts.map { it.url } + listOfNotNull(playlist.init?.url)).toSet()
        is HlsPlaylist.Master -> playlist.variants.map { it.url }.toSet() + playlist.renditions.mapNotNull { it.url }
    }

    /** The qualities that can be saved, the best first. */
    private fun supported(master: HlsPlaylist.Master): List<HlsVariant> =
        // One picture can be listed several times, each with another sound: only those that can be saved count.
        master.variants.filter { StreamCodecs.supported(it.codecs) }.sortedByDescending { it.bandwidth }.distinctBy { it.url }

    /** [supported] as the qualities to choose from; both are in the same order, the best picture first. */
    private fun qualitiesOf(master: HlsPlaylist.Master): List<StreamQuality> = StreamQualities.bestFirst(
        supported(master).map { v -> StreamQuality(label(v), v.url, audioUrlFor(v, master.renditions), v.bandwidth, v.width, v.height, v.codecs, v.frameRate) },
    )

    /** ...those read for their parts, and the tracks read for theirs. */
    private fun qualitiesRead(master: HlsPlaylist.Master): List<HlsVariant> = supported(master).take(MAX_QUALITIES_READ)
    private fun tracksRead(master: HlsPlaylist.Master): List<String> = master.renditions.mapNotNull { it.url }.distinct().take(MAX_TRACKS_READ)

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
        return fetched.hls as? HlsPlaylist.Master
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

    private suspend fun probeMaster(url: String, master: HlsPlaylist.Master, source: ManifestSource): StreamProbe {
        // Only qualities that can be saved: a master often repeats a height in HEVC, Dolby Vision or with E-AC-3 sound.
        val variants = supported(master)
        if (variants.isEmpty()) return StreamProbe.Refused(StreamRefusal.UNSUPPORTED)
        val qualities = StreamCodecs.distinctLabels(qualitiesOf(master))
        // Check up to QUALITIES_TRIED top variants (matching classify()): a broken top variant shouldn't fail the stream.
        var media: HlsPlaylist.Media? = null
        var firstHttpError: Int? = null
        var firstRefusal: StreamRefusal? = null
        var unreachable = false
        for (q in qualities.take(QUALITIES_TRIED)) {
            val fetched = fetchOrNull(q.videoUrl, source)
            if (fetched == null) {
                unreachable = true
                continue
            }
            if (fetched.code !in 200..299) {
                if (firstHttpError == null) firstHttpError = fetched.code
                continue
            }
            val parsed = fetched.hls as? HlsPlaylist.Media ?: continue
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
    private suspend fun readMedia(url: String, source: ManifestSource): HlsPlaylist.Media? =
        fetchOrNull(url, source)?.takeIf { it.code in 200..299 }?.let { it.hls as? HlsPlaylist.Media }

    /** One playlist of several; null when it can't be reached, or has no address that can be asked. */
    private suspend fun fetchOrNull(url: String, source: ManifestSource): FetchedManifest? = try {
        source.read(url)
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
        val sizes = coroutineScope {
            val played = parts.filter { it.durationSec > 0 }
            listOf(played.first(), played[played.size / 2]).distinct()
                .map { part -> async { (part.length ?: fetcher.contentLength(part.url, session))?.let { it to part.durationSec } } }
                .awaitAll().filterNotNull()
        }
        val bytes = sizes.sumOf { it.first }
        val seconds = sizes.sumOf { it.second }
        if (bytes <= 0 || seconds <= 0) return null
        return (bytes / seconds * media.durationSec).toLong()
    }

    private suspend fun sized(found: StreamProbe.Success, media: HlsPlaylist.Media, session: BrowserSession?) =
        StreamProbe.Success(found.info.copy(approxBytes = approxBytes(media, session)))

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
        if (audioUrl == null) {
            val video = mediaPlaylist(videoUrl, session)
            return StreamPlan(listOf(StreamTrack(TrackKind.MUXED, video.container, video.init, video.parts)))
        }
        return coroutineScope {
            val sound = async { mediaPlaylist(audioUrl, session) }
            val video = mediaPlaylist(videoUrl, session)
            val audio = sound.await()
            StreamPlan(
                listOf(
                    StreamTrack(TrackKind.VIDEO, video.container, video.init, video.parts),
                    StreamTrack(TrackKind.AUDIO, audio.container, audio.init, audio.parts),
                ),
            )
        }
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
        val parsed = fetched.hls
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
