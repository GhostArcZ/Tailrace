package com.tailrace.app.ui.details

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.DownloadStatus
import com.tailrace.app.domain.model.HashCheck
import com.tailrace.app.domain.model.VerifyState
import com.tailrace.app.engine.hash.HashInput
import com.tailrace.app.ui.components.CardHeader
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.TailraceCard
import com.tailrace.app.ui.components.DownloadProgressBar
import com.tailrace.app.ui.components.HashEditor
import com.tailrace.app.ui.components.InfoBanner
import com.tailrace.app.ui.components.MonoBox
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.mono
import com.tailrace.app.util.Formatters

// The hash check of a finished download: verifying, verified, a mismatch, or the action to check it.

private enum class VerifyView { HASHING, VERIFIED, MISMATCH, COMPUTED, ACTION, PENDING }

@Composable
internal fun VerifyFile(
    download: Download,
    onEvent: (DetailsEvent) -> Unit,
    onCopyHash: (String) -> Unit,
    onPasteHash: () -> Unit,
) {
    val hash = download.hashCheck ?: HashCheck()
    val fileReady = download.status == DownloadStatus.COMPLETED || download.status == DownloadStatus.QUARANTINED
    val check = HashInput.check(hash.expected.orEmpty(), hash.algorithm)
    val hashError = when (check) {
        HashInput.Check.NotHex -> stringResource(R.string.hash_error_not_hex)
        is HashInput.Check.WrongLength -> pluralStringResource(R.plurals.hash_error_length, check.expected, hash.algorithm.label, check.expected, check.actual)
        else -> null
    }
    val view = when {
        hash.state == VerifyState.VERIFYING || download.status == DownloadStatus.VERIFYING -> VerifyView.HASHING
        hash.state == VerifyState.VERIFIED && hash.computed != null -> VerifyView.VERIFIED
        hash.state == VerifyState.MISMATCH && hash.computed != null -> VerifyView.MISMATCH
        hash.computed != null && hash.expected == null -> VerifyView.COMPUTED
        fileReady -> VerifyView.ACTION
        else -> VerifyView.PENDING
    }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = hash.auto, role = Role.Switch, onValueChange = { onEvent(DetailsEvent.AutoVerifyChanged(it)) }),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Text(stringResource(R.string.verify_auto_description), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            CheckSwitch(checked = hash.auto, onCheckedChange = null)
        }
        HashEditor(
            algorithm = hash.algorithm,
            onAlgorithmChange = { onEvent(DetailsEvent.AlgorithmChanged(it)) },
            expectedHash = hash.expected.orEmpty(),
            onExpectedHashChange = { onEvent(DetailsEvent.HashChanged(it)) },
            onPaste = onPasteHash,
            hashError = hashError,
        )
        AnimatedContent(targetState = view, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "verify") { state ->
            when (state) {
                VerifyView.HASHING -> HashingRow(download.hashProgress ?: 0f, verifying = hash.expected != null)
                VerifyView.VERIFIED -> VerifiedBadge(hash, onCopy = { hash.computed?.let(onCopyHash) })
                VerifyView.MISMATCH -> MismatchPanel(
                    hash = hash,
                    quarantined = download.status == DownloadStatus.QUARANTINED,
                    onEvent = onEvent,
                )
                VerifyView.COMPUTED -> Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(
                        stringResource(R.string.computed_hash_label, hash.algorithm.label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoBox(hash.computed.orEmpty(), modifier = Modifier.weight(1f))
                        IconButton(onClick = { hash.computed?.let(onCopyHash) }) {
                            Icon(painterResource(R.drawable.ic_content_copy), stringResource(R.string.action_copy))
                        }
                    }
                }
                VerifyView.ACTION -> FilledTonalButton(
                    onClick = { onEvent(DetailsEvent.Verify) },
                    enabled = hashError == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = Dimens.TonalButton),
                ) {
                    Icon(painterResource(R.drawable.ic_verified_user), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                    Text(
                        stringResource(if (check is HashInput.Check.Valid) R.string.verify_now else R.string.compute_hash),
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        modifier = Modifier.padding(start = Spacing.s),
                    )
                }
                VerifyView.PENDING -> InfoBanner(
                    icon = R.drawable.ic_schedule,
                    text = stringResource(if (hash.auto) R.string.verify_banner_auto else R.string.verify_banner_manual),
                )
            }
        }
    }
}

@Composable
private fun HashingRow(progress: Float, verifying: Boolean) {
    val percent = Formatters.percent(progress)
    Column(
        // Not read out as it changes: a voice counting every percent. The result is (see below).
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Text(
            stringResource(if (verifying) R.string.status_verifying else R.string.computing, percent),
            style = MaterialTheme.typography.bodyMediumEmphasized,
        )
        DownloadProgressBar(progress = progress)
    }
}

/** "Verified · SHA-256 · 9f86d0…0a08"; tapping copies the full hash. */
@Composable
private fun VerifiedBadge(hash: HashCheck, onCopy: () -> Unit) {
    val colors = MaterialTheme.extendedColors.pass
    Surface(
        onClick = onCopy,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = ShapeTokens.Banner,
        color = colors.container,
        contentColor = colors.onContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.m + Spacing.xs / 2, vertical = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Icon(painterResource(R.drawable.ic_verified_user), contentDescription = null)
            Column {
                Text(stringResource(R.string.verified), style = MaterialTheme.typography.titleSmallEmphasized)
                Text(
                    "${hash.algorithm.label} · ${HashInput.short(hash.computed.orEmpty())}",
                    style = MaterialTheme.typography.mono,
                )
                Text(stringResource(R.string.tap_to_copy), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun MismatchPanel(hash: HashCheck, quarantined: Boolean, onEvent: (DetailsEvent) -> Unit) {
    val colors = MaterialTheme.extendedColors.fail
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.container, ShapeTokens.Banner)
                .padding(horizontal = Spacing.m + Spacing.xs / 2, vertical = Spacing.m)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Icon(painterResource(R.drawable.ic_error), contentDescription = null, tint = colors.onContainer)
                Text(stringResource(R.string.mismatch_title), style = MaterialTheme.typography.titleSmallEmphasized, color = colors.onContainer)
            }
            Text(
                stringResource(R.string.mismatch_body, HashInput.short(hash.expected.orEmpty()), HashInput.short(hash.computed.orEmpty())),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onContainer,
            )
            if (quarantined) {
                Text(stringResource(R.string.mismatch_quarantine), style = MaterialTheme.typography.bodySmall, color = colors.onContainer)
            }
        }
        // Wraps onto a second line at large font sizes instead of squeezing the labels. Re-download
        // stays on the right, where every Download button is; Delete is kept away from it.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.End),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { onEvent(DetailsEvent.Delete) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.action_delete), maxLines = 1) }
            Spacer(Modifier.weight(1f))
            if (quarantined) {
                TextButton(onClick = { onEvent(DetailsEvent.KeepAnyway) }) { Text(stringResource(R.string.keep_anyway), maxLines = 1) }
            }
            FilledTonalButton(onClick = { onEvent(DetailsEvent.Redownload) }) {
                Text(stringResource(R.string.redownload), maxLines = 1)
            }
        }
    }
}
