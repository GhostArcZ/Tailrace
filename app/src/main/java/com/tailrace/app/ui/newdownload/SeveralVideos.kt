package com.tailrace.app.ui.newdownload

import android.util.Log
import com.tailrace.app.data.repository.DownloadRepository
import com.tailrace.app.data.repository.KnownSource
import com.tailrace.app.data.repository.LinkProber
import com.tailrace.app.data.repository.NewDownloadRequest
import com.tailrace.app.data.repository.PickedVideo
import com.tailrace.app.data.repository.ProbeOutcome
import com.tailrace.app.data.repository.isWebPage
import com.tailrace.app.data.repository.StreamChoice
import com.tailrace.app.data.settings.SettingsRepository
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.engine.stream.StreamQualities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.Instant
import javax.inject.Inject

/**
 * Starts several of a page's videos at once, each as New download would with nothing changed in it:
 * the settings' folder and connections, named after the video, in the best quality up to one height.
 */
class SeveralVideos @Inject constructor(
    private val prober: LinkProber,
    private val repository: DownloadRepository,
    private val settings: SettingsRepository,
) {
    /**
     * Starts [videos] (at [startAt], or now) in the best picture no higher than [maxHeight]. Each is
     * checked once more first, a few at a time: a signed link may have run out since the page named
     * it. Says of each whether it is one of the downloads now.
     */
    suspend fun start(videos: List<PickedVideo>, maxHeight: Int?, startAt: Instant? = null): List<Boolean> = coroutineScope {
        val now = settings.settings.first()
        val slots = Semaphore(PARALLEL_CHECKS)
        val checks = videos.map { video -> async { slots.withPermit { ready(video, maxHeight) } } }
        // In the list's order, whichever answers first.
        checks.map { check -> check.await()?.let { add(it, now, maxHeight, startAt) } ?: false }
    }

    /** Where to have [video] from: the source of the quality wanted, else another one that works. Null when none does. */
    private suspend fun ready(video: PickedVideo, maxHeight: Int?): KnownSource? {
        val wanted = VideoOptions.upTo(VideoOptions.of(video.sources), maxHeight)?.url
        for (source in video.sources.sortedByDescending { it.url == wanted }) check(source, video)?.let { return it }
        return null
    }

    private suspend fun check(source: KnownSource, video: PickedVideo): KnownSource? {
        val now = source.copy(outcome = prober.probe(source.url, source.session))
        return when {
            now.works() -> now
            hasRunOut(now.outcome) -> video.relook(source)?.takeIf { it.works() }
            // No network just now: with what the Browser found out, it waits for it like any other.
            now.outcome == ProbeOutcome.Unreachable -> source.takeIf { it.works() }
            else -> null
        }
    }

    private fun KnownSource.works(): Boolean = when (val outcome = outcome) {
        is ProbeOutcome.Stream -> true
        is ProbeOutcome.Success -> !outcome.result.isWebPage()
        else -> false
    }

    private suspend fun add(source: KnownSource, settings: AppSettings, maxHeight: Int?, startAt: Instant?): Boolean {
        val file = (source.outcome as? ProbeOutcome.Success)?.result
        val stream = (source.outcome as? ProbeOutcome.Stream)?.info
        val quality = stream?.let { StreamQualities.upTo(it.qualities, maxHeight) }
        val title = source.session.videoTitle ?: source.session.pageTitle.takeIf { stream != null }
        return try {
            repository.enqueue(
                NewDownloadRequest(
                    url = source.url,
                    fileName = if (stream != null) DownloadNames.withContainer(DownloadNames.forStream(stream, title), quality!!) else DownloadNames.forFile(file!!, title),
                    folder = settings.defaultFolder,
                    connections = if (file?.resumable == false) 1 else settings.defaultConnections,
                    wifiOnly = settings.wifiOnlyByDefault,
                    hashCheck = null,
                    startAt = startAt,
                    probe = file,
                    session = source.session,
                    stream = stream?.let { StreamChoice(it, quality!!) },
                ),
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Tailrace", "Couldn't add a video", e)
            false
        }
    }

    private companion object {
        const val PARALLEL_CHECKS = 4
    }
}
