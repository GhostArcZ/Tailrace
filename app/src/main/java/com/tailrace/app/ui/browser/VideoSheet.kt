package com.tailrace.app.ui.browser

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import com.tailrace.app.domain.model.VideoQuality
import com.tailrace.app.engine.stream.StreamCodecs
import com.tailrace.app.ui.components.DownloadButtons
import com.tailrace.app.ui.components.TailraceFilterChip
import com.tailrace.app.ui.newdownload.StartLaterDialogs
import java.time.Instant
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.VideoPicture
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.ui.theme.Spacing

/**
 * The page's videos to choose from, in a sheet that comes up from the bottom (a dialog on wide
 * screens): only when it can't be told which one is wanted (see [PageVideos.meant]), or when asked
 * for. The biggest first (the main video, as a rule, rather than an advert or a preview), each with
 * its picture, its length and the best it comes in. The button in the corner looks at the page and
 * checks every video again ([refreshing] while that runs). "Select several" gives each a tick, and
 * one quality and one start for all of them ([selection]).
 */
@Composable
internal fun VideoSheet(
    videos: List<PageVideo>,
    title: String?,
    details: Map<String, VideoDetails>,
    playback: Playback,
    refreshing: Boolean,
    loadPicture: suspend (String) -> ImageBitmap?,
    onChoose: (PageVideo) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    selection: VideoSelection? = null,
    have: Set<String> = emptySet(),
    onSelect: (VideoSelection?) -> Unit = {},
    /** Starts the ticked ones, now or at a time; then runs what it is given. */
    onStart: (Instant?, then: () -> Unit) -> Unit = { _, _ -> },
) {
    var later by rememberSaveable { mutableStateOf(false) }
    AdaptiveSheet(onDismissRequest = onDismiss) {
        VideoSheetContent(videos, title, details, playback, refreshing, loadPicture, onChoose, onRefresh, selection, have, onSelect, onDownload = { onStart(null) {} }, onLater = { later = true })
    }
    StartLaterDialogs(open = later, onDismiss = { later = false }, onConfirm = onStart)
}

/** Which of the page's videos are ticked, and what they start with. */
@Immutable
data class VideoSelection(
    /** The videos' [PageVideo.id]s. */
    val ids: Set<String> = emptySet(),
    /** The best picture up to this high; null: the best there is. */
    val maxHeight: Int? = null,
    /** They are being checked and added. */
    val starting: Boolean = false,
    /** The ones that couldn't be started, the last time. */
    val failed: Set<String> = emptySet(),
)

@Composable
internal fun VideoSheetContent(
    videos: List<PageVideo>,
    title: String?,
    details: Map<String, VideoDetails>,
    playback: Playback,
    refreshing: Boolean,
    loadPicture: suspend (String) -> ImageBitmap?,
    onChoose: (PageVideo) -> Unit,
    onRefresh: () -> Unit,
    selection: VideoSelection? = null,
    /** The videos that are among the downloads already. */
    have: Set<String> = emptySet(),
    onSelect: (VideoSelection?) -> Unit = {},
    onDownload: () -> Unit = {},
    onLater: () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().testTag(VIDEO_SHEET_TAG)) {
        VideoList(videos, title, details, playback, refreshing, loadPicture, onChoose, onRefresh, selection, have, onSelect, Modifier.weight(1f, fill = false))
        if (selection != null) SelectionStart(videos, details, selection, onSelect, onDownload, onLater)
    }
}

@Composable
private fun VideoList(
    videos: List<PageVideo>,
    title: String?,
    details: Map<String, VideoDetails>,
    playback: Playback,
    refreshing: Boolean,
    loadPicture: suspend (String) -> ImageBitmap?,
    onChoose: (PageVideo) -> Unit,
    onRefresh: () -> Unit,
    selection: VideoSelection?,
    have: Set<String>,
    onSelect: (VideoSelection?) -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = Spacing.xl, end = Spacing.xl, bottom = if (selection == null) Spacing.xxl else Spacing.m),
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = Spacing.xs)) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (selection == null) stringResource(R.string.choose_video) else pluralStringResource(R.plurals.videos_selected, selection.ids.size, selection.ids.size),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    if (refreshing) {
                        stringResource(R.string.browser_sheet_refreshing)
                    } else if (selection != null) {
                        sizeOf(videos, details, selection) ?: pluralStringResource(R.plurals.videos_on_page, videos.size, videos.size)
                    } else {
                        pluralStringResource(R.plurals.videos_on_page, videos.size, videos.size)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selection == null) {
                FilledTonalIconButton(
                    onClick = onRefresh,
                    enabled = !refreshing,
                    shapes = IconButtonDefaults.shapes(),
                ) {
                    Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.browser_sheet_refresh))
                }
            } else {
                FilledTonalIconButton(onClick = { onSelect(null) }, enabled = !selection.starting, shapes = IconButtonDefaults.shapes()) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.videos_select_end))
                }
            }
        }
        // Room for the wave while it runs, so the list doesn't jump when it stops.
        val waveAlpha by animateFloatAsState(
            targetValue = if (refreshing) 1f else 0f,
            animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
            label = "refreshWave",
        )
        Box(Modifier.fillMaxWidth().height(Spacing.m), contentAlignment = Alignment.Center) {
            if (waveAlpha > 0f) LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = waveAlpha })
        }
        GroupedColumn(Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
            videos.forEachIndexed { index, video ->
                key(video.id) {
                    val playing = playback.active in video
                    val name = PageVideos.title(video, videos.size, title)
                    val ownName = video.name == null && videos.size > 1
                    if (selection == null) {
                        GroupedItem(position = groupPosition(index, videos.size), onClick = { onChoose(video) }, selected = playing) {
                            VideoRow(video, name, details, playing, loadPicture, showFileName = ownName, have = video.id in have)
                        }
                    } else {
                        val ticked = video.id in selection.ids
                        GroupedItem(position = groupPosition(index, videos.size), selected = ticked) {
                            Box(
                                Modifier.toggleable(value = ticked, enabled = !selection.starting, role = Role.Checkbox) { on ->
                                    onSelect(selection.copy(ids = if (on) selection.ids + video.id else selection.ids - video.id))
                                },
                            ) {
                                VideoRow(video, name, details, playing, loadPicture, showFileName = ownName, have = video.id in have, ticked = ticked, failed = video.id in selection.failed)
                            }
                        }
                    }
                }
            }
        }
        if (videos.size > 1) {
            // Those that are here already aren't meant by "all", unless there are no others.
            val all = videos.map { it.id }.let { ids -> ids.filter { it !in have }.ifEmpty { ids } }.toSet()
            when {
                selection == null -> TextButton(onClick = { onSelect(VideoSelection()) }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(R.string.videos_select)) }
                !selection.ids.containsAll(all) -> TextButton(
                    onClick = { onSelect(selection.copy(ids = selection.ids + all)) },
                    enabled = !selection.starting,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) { Text(stringResource(R.string.select_all)) }
            }
        }
    }
}

/** One quality for all the ticked videos, and the buttons that start them; it stays in place while the list scrolls. */
@Composable
private fun SelectionStart(
    videos: List<PageVideo>,
    details: Map<String, VideoDetails>,
    selection: VideoSelection,
    onSelect: (VideoSelection?) -> Unit,
    onDownload: () -> Unit,
    onLater: () -> Unit,
) {
    // Nothing to pick when every video comes in one quality only.
    if (videos.any { video -> video.sources.size > 1 || video.sources.any { (details[it.url]?.stream?.qualities?.size ?: 0) > 1 } }) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs), modifier = Modifier.padding(top = Spacing.s)) {
            Text(
                stringResource(R.string.videos_quality),
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = Spacing.xl + Spacing.xs).semantics { heading() },
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.xl),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                (listOf(null) + VideoQuality.entries.mapNotNull { it.maxHeight }).forEach { height ->
                    TailraceFilterChip(
                        selected = selection.maxHeight == height,
                        onClick = { if (!selection.starting) onSelect(selection.copy(maxHeight = height)) },
                        label = if (height == null) stringResource(R.string.batch_quality_best) else StreamCodecs.heightLabel(height, null),
                    )
                }
            }
        }
    }
    val count = selection.ids.size
    DownloadButtons(
        enabled = count > 0 && !selection.starting,
        onDownload = onDownload,
        onLater = onLater,
        label = if (count == 0) stringResource(R.string.download_now) else pluralStringResource(R.plurals.batch_start, count, count),
    )
}

/** "about 860 MB" for the ticked videos in the quality picked; null while one of them doesn't say. */
@Composable
private fun sizeOf(videos: List<PageVideo>, details: Map<String, VideoDetails>, selection: VideoSelection): String? {
    val bytes = remember(videos, details, selection.ids, selection.maxHeight) { PageVideos.bytes(videos.filter { it.id in selection.ids }, details, selection.maxHeight) } ?: return null
    return if (bytes.second) stringResource(R.string.preview_about_size, bytesText(bytes.first)) else bytesText(bytes.first)
}

@Composable
private fun VideoRow(
    video: PageVideo,
    title: String?,
    details: Map<String, VideoDetails>,
    playing: Boolean,
    loadPicture: suspend (String) -> ImageBitmap?,
    /** The page gives this one no name of its own: its file's name tells it from the others. */
    showFileName: Boolean,
    /** It is one of the downloads already. */
    have: Boolean,
    /** Whether it is ticked, while several are being selected. */
    ticked: Boolean? = null,
    failed: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val load by rememberUpdatedState(loadPicture)
    val picture by produceState<ImageBitmap?>(null, video.picture) { value = video.picture?.let { load(it) } }
    Row(
        modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s + Spacing.xs / 2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        if (ticked != null) Checkbox(checked = ticked, onCheckedChange = null)
        VideoPicture(picture, video.durationSec)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
            if (playing) {
                Text(
                    stringResource(R.string.browser_video_playing),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onPrimary,
                    modifier = Modifier
                        .background(scheme.primary, CircleShape)
                        .padding(horizontal = Spacing.s, vertical = Spacing.xs / 2),
                )
            }
            Text(title ?: video.main.name.ifEmpty { video.main.host }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                if (failed) {
                    stringResource(R.string.batch_not_added)
                } else {
                    listOfNotNull(stringResource(R.string.batch_duplicate).takeIf { have }, videoMeta(video, details, showFileName && title != null).takeIf { it.isNotEmpty() }).joinToString(" · ")
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (failed) scheme.error else scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (video.sources.any { details[it.url] == null }) {
            AppLoadingIndicator(Modifier.size(Dimens.Icon))
        } else if (ticked == null) {
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = scheme.onSurfaceVariant)
        }
    }
}

/** "up to 1080p · about 245 MB": the best it comes in and that one's size; for a file whose quality isn't known, its size. */
@Composable
private fun videoMeta(video: PageVideo, details: Map<String, VideoDetails>, showFileName: Boolean): String {
    val known = video.sources.mapNotNull { details[it.url] }
    val best = PageVideos.best(video, details)
    val several = video.sources.size > 1 || (best?.stream?.qualities?.size ?: 0) > 1
    val quality = best?.quality?.let { if (several) stringResource(R.string.quality_up_to, it) else it }
    val size = best?.sizeBytes?.let { if (best.approximate) stringResource(R.string.preview_about_size, bytesText(it)) else bytesText(it) }
    return listOfNotNull(
        video.main.name.takeIf { showFileName && it.isNotEmpty() },
        quality,
        size,
        stringResource(R.string.browser_video_checking).takeIf { known.isEmpty() },
        stringResource(R.string.browser_video_check_failed).takeIf { known.isNotEmpty() && known.all { it.failed } },
    ).joinToString(" · ")
}

internal const val VIDEO_SHEET_TAG = "videoSheet"
