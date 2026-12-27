package com.tailrace.app.engine.stream

import com.tailrace.app.domain.model.BrowserSession
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import java.io.IOException

/** Fetches DASH manifests and turns them into what the UI and the download task need. */
class DashLoader(client: OkHttpClient) {
    private val fetcher = ManifestFetcher(client)

    /** Looks at [url] and says whether and how it can be downloaded. */
    suspend fun probe(url: String, session: BrowserSession?): StreamProbe = try {
        probe(fetcher.fetch(url, session))
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        StreamProbe.Unreachable
    } catch (e: IllegalArgumentException) {
        StreamProbe.Unreachable
    }

    /** [probe] for a manifest already fetched (see [StreamLoader.probe]). */
    fun probe(fetched: FetchedManifest): StreamProbe {
        if (fetched.code !in 200..299) return StreamProbe.HttpError(fetched.code)
        if (fetched.tooLarge) return StreamProbe.Refused(StreamRefusal.UNSUPPORTED)
        val manifest = DashParser.parse(fetched.text.orEmpty(), fetched.finalUrl) ?: return StreamProbe.NotAStream
        manifest.refusal?.let { return StreamProbe.Refused(it) }
        val link = fetched.finalUrl.substringBefore('#')
        val videos = manifest.representations.filter { it.kind == TrackKind.VIDEO }.sortedByDescending { it.bandwidth }
        val audios = manifest.representations.filter { it.kind == TrackKind.AUDIO }.sortedByDescending { it.bandwidth }
        // Each picture quality comes with the best sound; a manifest of sound alone offers its tracks.
        val audioOnly = videos.isEmpty()
        // The best sound of the picture's own family: AAC beside H.264/HEVC (MP4), Opus/Vorbis beside VP9 (WebM).
        // Of those the main track, in the language that comes first, before the bit rate: a dub may have more.
        val firstLanguage = manifest.representations.filter { it.kind == TrackKind.AUDIO }.minByOrNull { it.soundRank }?.language
        fun soundFor(v: DashRepresentation) = audios
            .filter { a -> StreamCodecs.containerOf(listOfNotNull(v.codecs, a.codecs).joinToString(",")) != null }
            .minWithOrNull(compareBy({ it.soundRank }, { it.language != firstLanguage }))
        val qualities = StreamCodecs.distinctLabels(
            if (audioOnly) {
                audios.map { a -> StreamQuality(label(a), StreamAddress.withRepresentation(link, a.id), null, a.bandwidth, null, null, a.codecs) }
            } else {
                StreamQualities.bestFirst(videos.map { v ->
                    val sound = soundFor(v)
                    StreamQuality(
                        label(v),
                        StreamAddress.withRepresentation(link, v.id),
                        sound?.let { StreamAddress.withRepresentation(link, it.id) },
                        v.bandwidth + (sound?.bandwidth ?: 0),
                        v.width,
                        v.height,
                        listOfNotNull(v.codecs, sound?.codecs).joinToString(",").ifEmpty { null },
                        v.frameRate,
                    )
                })
            },
        )
        if (qualities.isEmpty()) return StreamProbe.Refused(StreamRefusal.UNSUPPORTED)
        return StreamProbe.Success(
            StreamInfo(
                manifestUrl = link,
                qualities = qualities,
                durationSec = manifest.durationSec,
                container = StreamContainer.FRAGMENTED_MP4,
                audioOnly = audioOnly,
                fileName = HlsLoader.suggestFileName(link, audioOnly),
                subtitles = manifest.subtitles,
            ),
        )
    }

    /** Reads a manifest a page asked for, to decide whether to offer it and which other addresses belong to it. Never throws. */
    suspend fun classify(url: String, session: BrowserSession?): StreamClassification = try {
        classify(fetcher.fetch(url, session))
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        StreamClassification.Failed
    } catch (e: IllegalArgumentException) {
        StreamClassification.Unusable
    }

    /** [classify] for a manifest already read. */
    fun classify(fetched: FetchedManifest): StreamClassification {
        if (fetched.code !in 200..299) return StreamClassification.Failed
        val manifest = DashParser.parse(fetched.text.orEmpty(), fetched.finalUrl)
        return if (manifest == null) {
            StreamClassification.NotAPlaylist
        } else {
            val hide = manifest.representations.flatMap { r -> listOfNotNull(r.init?.url) + r.parts.map { it.url } }.toSet() - fetched.finalUrl
            // A picture quality's parts tell, when the page asks for them, which quality its player is on.
            val link = fetched.finalUrl.substringBefore('#')
            val qualityOf = HashMap<String, String>()
            for (r in manifest.representations.filter { it.kind == TrackKind.VIDEO }) {
                val quality = StreamAddress.withRepresentation(link, r.id)
                r.parts.forEach { qualityOf[it.url] = quality }
            }
            StreamClassification(manifest.refusal == null, hide, qualityOf - fetched.finalUrl)
        }
    }

    /** The tracks to download for the chosen representations: [videoUrl] and [audioUrl] are manifest links with a `#rep=` id. */
    suspend fun plan(videoUrl: String, audioUrl: String?, session: BrowserSession?): StreamPlan {
        val fetched = try {
            fetcher.fetch(videoUrl, session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw StreamException.Network("Could not reach the manifest: ${e.message}", e)
        }
        if (fetched.code !in 200..299) throw StreamException.Status(fetched.code)
        val manifest = DashParser.parse(fetched.text.orEmpty(), fetched.finalUrl) ?: throw StreamException.Refused(StreamRefusal.UNSUPPORTED)
        manifest.refusal?.let { throw StreamException.Refused(it) }
        fun find(link: String, preferredKind: TrackKind? = null): DashRepresentation {
            val id = StreamAddress.representationOf(link)
            return (if (preferredKind != null) manifest.representations.firstOrNull { it.id == id && it.kind == preferredKind } else null)
                ?: manifest.representations.firstOrNull { it.id == id }
                ?: throw StreamException.Refused(StreamRefusal.UNSUPPORTED)
        }
        fun track(rep: DashRepresentation, kind: TrackKind) = StreamTrack(kind, StreamContainer.FRAGMENTED_MP4, rep.init, rep.parts)
        return if (audioUrl == null) {
            val single = find(videoUrl)
            StreamPlan(listOf(track(single, TrackKind.MUXED)))
        } else {
            val video = find(videoUrl, TrackKind.VIDEO)
            val audio = find(audioUrl, TrackKind.AUDIO)
            StreamPlan(listOf(track(video, TrackKind.VIDEO), track(audio, TrackKind.AUDIO)))
        }
    }

    /** Resolves segment parts for a segmented or multi-period DASH WebVTT subtitle URL (`#sub=...`). */
    suspend fun subtitleParts(url: String, session: BrowserSession?): List<StreamPart>? {
        val id = StreamAddress.subtitleOf(url) ?: return null
        val fetched = try {
            fetcher.fetch(url, session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        if (fetched.code !in 200..299) return null
        val manifest = DashParser.parse(fetched.text.orEmpty(), fetched.finalUrl) ?: return null
        return manifest.subtitleTracks.firstOrNull { it.id == id }?.parts
    }

    private fun label(r: DashRepresentation): String = when {
        r.height != null && r.height > 0 -> StreamCodecs.heightLabel(r.height, r.frameRate)
        r.bandwidth > 0 -> "%.0f kbps".format(java.util.Locale.US, r.bandwidth / 1000.0)
        else -> ""
    }
}
