package com.tailrace.app.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.TorrentFile
import com.tailrace.app.domain.model.WebSeed
import com.tailrace.app.domain.model.WebSeedProblem
import com.tailrace.app.domain.model.WebSeedState
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.numberText
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.ui.theme.shape

/**
 * Web servers that have some of the torrent's files: each with its file and what it is doing
 * (its speed, or why it can't be used), a remove button, and "Add web link".
 */
@Composable
internal fun WebSeedsCard(download: Download, onAdd: () -> Unit, onRemove: (WebSeed) -> Unit, onRetry: (WebSeed) -> Unit = {}, modifier: Modifier = Modifier) {
    val torrent = download.torrent ?: return
    if (!torrent.hasMetadata) return
    val finished = download.status == DownloadStatus.COMPLETED || download.status == DownloadStatus.SEEDING
    // Nothing to add once the files are all in, and nothing to show if none was added.
    if (finished && torrent.webSeeds.isEmpty()) return
    TailraceCard(modifier) {
        CardHeader(icon = R.drawable.ic_link, title = stringResource(R.string.web_seeds_title)) {
            if (torrent.webSeeds.isNotEmpty()) StatusPill(numberText(torrent.webSeeds.size))
        }
        Text(stringResource(R.string.web_seeds_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (torrent.webSeeds.isNotEmpty()) {
            // A link for each of hundreds of files: only so many are drawn until all are asked for.
            var all by rememberSaveable(download.id) { mutableStateOf(false) }
            val shown = if (all) torrent.webSeeds else torrent.webSeeds.take(WEB_SEEDS_SHOWN)
            val names = remember(torrent.files) { torrent.files.associateBy { it.index } }
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap)) {
                shown.forEachIndexed { i, seed ->
                    WebSeedItem(seed, names[seed.fileIndex], groupPosition(i, shown.size), onRemove = { onRemove(seed) }, onRetry = { onRetry(seed) })
                }
            }
            if (shown.size < torrent.webSeeds.size) {
                TextButton(onClick = { all = true }) { Text(stringResource(R.string.web_seeds_show_all, numberText(torrent.webSeeds.size))) }
            }
        }
        if (!finished) {
            FilledTonalButton(onClick = onAdd, modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.TonalButton)) {
                Icon(painterResource(R.drawable.ic_add_link), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(stringResource(R.string.web_seed_add), style = MaterialTheme.typography.titleSmallEmphasized, modifier = Modifier.padding(start = Spacing.s))
            }
        }
    }
}

private const val WEB_SEEDS_SHOWN = 20

@Composable
private fun WebSeedItem(seed: WebSeed, file: TorrentFile?, position: GroupPosition, onRemove: () -> Unit, onRetry: () -> Unit) {
    val failed = seed.state is WebSeedState.Failed
    Surface(shape = position.shape(), color = MaterialTheme.extendedColors.cardInset, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = Spacing.m, top = Spacing.m, bottom = Spacing.m, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Box(
                modifier = Modifier
                    .size(FileTile)
                    .background(if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(if (failed) R.drawable.ic_link_off else if (seed.allFiles) R.drawable.ic_folder else R.drawable.ic_public),
                    contentDescription = null,
                    tint = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(Dimens.IconMedium),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs / 2)) {
                Text(seed.host, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                (if (seed.allFiles) stringResource(R.string.web_seed_all_files) else file?.name)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
                Text(
                    webSeedStatus(seed),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                )
            }
            // A link that failed can be tried again (the server may be back, or fixed).
            if (failed) {
                IconButton(onClick = onRetry) {
                    Icon(painterResource(R.drawable.ic_refresh), contentDescription = stringResource(R.string.web_seed_retry, seed.host), tint = MaterialTheme.colorScheme.primary)
                }
            }
            IconButton(onClick = onRemove) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.web_seed_remove, seed.host), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun webSeedStatus(seed: WebSeed): String = when (val state = seed.state) {
    WebSeedState.Idle -> if (seed.downloadedBytes > 0) stringResource(R.string.web_seed_received, bytesText(seed.downloadedBytes)) else stringResource(R.string.web_seed_idle)
    WebSeedState.Checking -> stringResource(R.string.web_seed_checking)
    WebSeedState.Done -> if (seed.downloadedBytes > 0) stringResource(R.string.web_seed_done, bytesText(seed.downloadedBytes)) else stringResource(R.string.web_seed_done_plain)
    WebSeedState.Active -> if (seed.bytesPerSecond > 0) {
        stringResource(R.string.web_seed_active, speedText(seed.bytesPerSecond), bytesText(seed.downloadedBytes))
    } else {
        stringResource(R.string.web_seed_waiting_pieces)
    }
    is WebSeedState.Failed -> webSeedProblemText(state.reason)
    is WebSeedState.Waiting -> stringResource(if (state.busy) R.string.web_seed_waiting_busy else R.string.web_seed_waiting_error)
}

@Composable
internal fun webSeedProblemText(problem: WebSeedProblem): String = stringResource(
    when (problem) {
        WebSeedProblem.SIZE_MISMATCH -> R.string.web_seed_problem_size
        WebSeedProblem.NO_RANGES -> R.string.web_seed_problem_ranges
        WebSeedProblem.UNREACHABLE -> R.string.web_seed_problem_unreachable
        WebSeedProblem.BAD_DATA -> R.string.web_seed_problem_bad_data
        WebSeedProblem.PROXY -> R.string.web_seed_problem_proxy
    },
)
