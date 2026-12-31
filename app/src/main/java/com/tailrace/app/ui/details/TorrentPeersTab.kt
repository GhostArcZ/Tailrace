package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.TorrentLive
import com.tailrace.app.domain.model.TorrentPeer
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.StatusPill
import com.tailrace.app.ui.components.currentLocale
import com.tailrace.app.ui.components.speedText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.util.Formatters
import java.util.Locale

/** The Peers tab: a list, as a busy torrent has a few hundred and each changes every second. */
@Composable
internal fun PeersPage(download: Download, live: TorrentLive?, onEvent: (DetailsEvent) -> Unit, contentPadding: PaddingValues) {
    var adding by rememberSaveable { mutableStateOf(false) }
    val peers = remember(live?.peers) { live?.peers.orEmpty().sortedByDescending { it.downBytesPerSecond + it.upBytesPerSecond } }
    val list = rememberLazyListState()
    LazyColumn(
        state = list,
        contentPadding = contentPadding,
        modifier = Modifier.fillMaxSize().lazyCard(list, "peers", contentPadding.calculateStartPadding(LocalLayoutDirection.current)),
    ) {
        // Web servers that have the files: they send pieces like peers do (speed, what they sent),
        // first, as the one source here the user adds.
        item(key = "web") {
            WebSeedsCard(
                download = download,
                onAdd = { onEvent(DetailsEvent.OpenWebLink()) },
                onRemove = { onEvent(DetailsEvent.RemoveWebSeed(it.id)) },
                onRetry = { onEvent(DetailsEvent.RetryWebSeed(it.id)) },
                modifier = Modifier.padding(bottom = Spacing.l),
            )
        }
        item(key = "peers:head") {
            Column(Modifier.padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.xl), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                CardHeader(icon = R.drawable.ic_lan, title = stringResource(R.string.torrent_tab_peers)) {
                    StatusPill(pluralStringResource(R.plurals.torrent_peers, peers.size, peers.size))
                }
                if (peers.isEmpty()) {
                    Text(
                        stringResource(if (live?.running == true) R.string.torrent_no_peers else R.string.torrent_peers_stopped),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        // By place, not by address: they change places by the second, and the rows needn't follow.
        itemsIndexed(peers, key = { i, _ -> "peers:$i" }, contentType = { _, _ -> "peer" }) { i, peer ->
            Box(Modifier.padding(start = Spacing.xl, end = Spacing.xl, top = if (i == 0) Spacing.m else Dimens.GroupGap)) {
                PeerRow(peer, groupPosition(i, peers.size))
            }
        }
        item(key = "peers:foot") {
            TonalAction(
                R.drawable.ic_add, stringResource(R.string.torrent_add_peer),
                enabled = live?.running == true,
                modifier = Modifier.padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.m, bottom = Spacing.xl).fillMaxWidth(),
            ) { adding = true }
        }
    }
    if (adding) {
        TextInputDialog(
            title = stringResource(R.string.torrent_add_peer),
            label = stringResource(R.string.torrent_peer_field),
            hint = stringResource(R.string.torrent_peer_hint),
            initial = "",
            keyboard = KeyboardType.Uri,
            confirm = stringResource(R.string.action_add),
            onConfirm = { text ->
                adding = false
                onEvent(DetailsEvent.AddPeer(text.trim()))
            },
            onDismiss = { adding = false },
        )
    }
}

/** The flag of [country] ("DE"): its two letters as the symbols a font draws as one flag. */
internal fun flagOf(country: String): String =
    country.map { String(Character.toChars(REGIONAL_INDICATOR_A + (it - 'A'))) }.joinToString("")

private const val REGIONAL_INDICATOR_A = 0x1F1E6

@Composable
private fun PeerRow(peer: TorrentPeer, position: GroupPosition) {
    val locale = currentLocale()
    val country = remember(peer.country, locale) { peer.country?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(locale) } }
    InsetItem(position = position) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                // The country is named below: the flag alone says nothing to a screen reader.
                peer.country?.let { Text(flagOf(it), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clearAndSetSemantics { }) }
                Text(
                    peer.address,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.percent, Formatters.percent(peer.progress)),
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                listOfNotNull(peer.client.ifBlank { stringResource(R.string.torrent_peer_unknown_client) }, country).joinToString(" · "),
                style = MaterialTheme.typography.bodySmallEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val downSpeed = speedText(peer.downBytesPerSecond)
            val upSpeed = speedText(peer.upBytesPerSecond)
            val flags = buildList {
                if (peer.web) add(stringResource(R.string.peer_flag_web))
                if (peer.seed) add(stringResource(R.string.peer_flag_seed))
                if (peer.encrypted) add(stringResource(R.string.peer_flag_encrypted))
                if (peer.utp) add("µTP")
                if (peer.incoming) add(stringResource(R.string.peer_flag_incoming))
            }
            val line = listOf("↓ $downSpeed", "↑ $upSpeed") + flags
            val spoken = (listOf(
                "${stringResource(R.string.stat_download)} $downSpeed",
                "${stringResource(R.string.stat_upload)} $upSpeed",
            ) + flags).joinToString(", ")
            Text(
                line.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = spoken },
            )
        }
    }
}
