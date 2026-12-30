package com.tailrace.app.engine.stream

import com.tailrace.app.domain.model.BrowserSession
import okhttp3.OkHttpClient

/** The one place that reads streaming manifests: HLS playlists and DASH manifests, told apart by address or content. */
class StreamLoader(client: OkHttpClient) {
    private val fetcher = ManifestFetcher(client)
    private val hls = HlsLoader(client)
    private val dash = DashLoader(client)

    /** Fetches once and parses as HLS or DASH based on the address and body. */
    suspend fun probe(url: String, session: BrowserSession?): StreamProbe {
        val fetched = try {
            fetcher.fetch(url, session)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            return StreamProbe.Unreachable
        } catch (e: IllegalArgumentException) {
            return StreamProbe.Unreachable
        }
        if (fetched.code !in 200..299) return StreamProbe.HttpError(fetched.code)
        if (fetched.tooLarge) return StreamProbe.Refused(StreamRefusal.UNSUPPORTED)
        val dashFirst = StreamAddress.isDash(url) || DashParser.looksLikeManifest(fetched.text.orEmpty())
        val first = if (dashFirst) dash.probe(fetched) else hls.probe(fetched, session)
        if (first != StreamProbe.NotAStream) return first
        return if (dashFirst) hls.probe(fetched, session) else dash.probe(fetched)
    }

    /**
     * Reads a playlist a page asked for, told apart by what it holds: whether it can be saved (as [probe]
     * says) and what else belongs to it, each of its playlists read once. [early] hears as soon as it is known that it can be saved, before all that belongs to it is.
     */
    suspend fun look(url: String, session: BrowserSession?, early: (StreamLook) -> Unit = {}): StreamLook {
        val fetched = try {
            fetcher.fetch(url, session)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            return StreamLook(StreamProbe.Unreachable, StreamClassification.Failed)
        } catch (e: IllegalArgumentException) {
            return StreamLook(StreamProbe.Unreachable, StreamClassification.Unusable)
        }
        if (fetched.code !in 200..299) return StreamLook(StreamProbe.HttpError(fetched.code), StreamClassification.Failed)
        val text = fetched.text.orEmpty()
        return when {
            fetched.tooLarge -> StreamLook(StreamProbe.Refused(StreamRefusal.UNSUPPORTED), StreamClassification.Unusable)
            HlsParser.looksLikePlaylist(text) -> hls.look(fetched, session, early)
            DashParser.looksLikeManifest(text) -> StreamLook(dash.probe(fetched), dash.classify(fetched))
            else -> StreamLook(StreamProbe.NotAStream, StreamClassification.NotAPlaylist)
        }
    }

    /** Fresh addresses for the qualities of a stream, from its master playlist; the stored ones when that isn't possible. */
    suspend fun refreshed(masterUrl: String, videoUrl: String, audioUrl: String?, session: BrowserSession?): Pair<String, String?> =
        if (StreamAddress.isDashQuality(videoUrl)) videoUrl to audioUrl else hls.refreshed(masterUrl, videoUrl, audioUrl, session)

    /** [refreshed], but throws [StreamException] when the master playlist can't be read, so that it can be tried again. */
    suspend fun current(masterUrl: String, videoUrl: String, audioUrl: String?, session: BrowserSession?): Pair<String, String?> =
        if (StreamAddress.isDashQuality(videoUrl)) videoUrl to audioUrl else hls.current(masterUrl, videoUrl, audioUrl, session)

    /** The subtitles' current address in an HLS master playlist (see [HlsLoader.currentSubtitle]). */
    suspend fun currentSubtitle(masterUrl: String, subtitleUrl: String, language: String?, session: BrowserSession?): String? =
        hls.currentSubtitle(masterUrl, subtitleUrl, language, session)

    suspend fun plan(videoUrl: String, audioUrl: String?, session: BrowserSession?): StreamPlan =
        if (StreamAddress.isDashQuality(videoUrl)) dash.plan(videoUrl, audioUrl, session) else hls.plan(videoUrl, audioUrl, session)

    /** How big the file at [url] is, when it can be fetched in pieces (see [ManifestFetcher.rangedLength]). Throws [StreamException]. */
    suspend fun rangedLength(url: String, session: BrowserSession?): Long? = try {
        fetcher.rangedLength(url, session)
    } catch (e: java.io.IOException) {
        throw StreamException.Network("Could not reach the video: ${e.message}", e)
    }

    /** Resolves WebVTT segments for a segmented/multi-period DASH subtitle URL (`#sub=...`). */
    suspend fun dashSubtitleParts(url: String, session: BrowserSession?): List<StreamPart>? =
        dash.subtitleParts(url, session)
}
