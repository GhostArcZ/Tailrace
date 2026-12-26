package com.tailrace.app.ui.changelink

import com.tailrace.app.ui.components.AppLoadingIndicator
import androidx.compose.foundation.layout.heightIn
import com.tailrace.app.ui.components.FittingButtonRow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import com.tailrace.app.R
import com.tailrace.app.data.sample.SampleData
import com.tailrace.app.domain.model.CheckResult
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.LinkCheck
import com.tailrace.app.domain.model.LinkCheckKind
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.InfoBanner
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.MonoBox
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.ScreenPreviews
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.details.ChangeLinkError
import com.tailrace.app.ui.details.ChangeLinkUiState
import com.tailrace.app.ui.theme.ColorPair
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.ui.theme.monoLarge
import com.tailrace.app.util.ClipboardLinks

@Composable
fun ChangeLinkSheet(
    download: Download,
    state: ChangeLinkUiState,
    onNewLinkChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onApply: (restart: Boolean) -> Unit,
) {
    val context = LocalContext.current
    AdaptiveSheet(onDismissRequest = onDismiss) {
        ChangeLinkContent(
            download = download,
            state = state,
            onNewLinkChange = onNewLinkChange,
            onPaste = { ClipboardLinks.readText(context)?.let(onNewLinkChange) },
            onCancel = onDismiss,
            onApply = onApply,
        )
    }
}

@Composable
fun ChangeLinkContent(
    download: Download,
    state: ChangeLinkUiState,
    onNewLinkChange: (String) -> Unit,
    onPaste: () -> Unit,
    onCancel: () -> Unit,
    onApply: (restart: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = Spacing.xl, end = Spacing.xl, bottom = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Column(modifier = Modifier.padding(horizontal = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(
                stringResource(R.string.change_link),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.change_link_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2)) {
            Text(
                stringResource(R.string.current_link),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.l),
            )
            MonoBox(text = download.url, color = MaterialTheme.extendedColors.field)
        }

        val error = when (state.error) {
            ChangeLinkError.INVALID -> stringResource(R.string.link_error_invalid)
            ChangeLinkError.UNREACHABLE -> stringResource(R.string.link_error_unreachable)
            null -> null
        }
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        LabeledField(
            value = state.newLink,
            onValueChange = onNewLinkChange,
            label = stringResource(R.string.new_link),
            placeholder = stringResource(R.string.link_placeholder),
            textStyle = MaterialTheme.typography.monoLarge,
            isError = error != null,
            supportingText = error,
            imeAction = ImeAction.Done,
            onKeyboardAction = {
                keyboard?.hide()
                if (state.canResume) onApply(false)
            },
            trailing = {
                IconButton(onClick = onPaste) {
                    Icon(painterResource(R.drawable.ic_content_paste), stringResource(R.string.paste_link))
                }
            },
        )

        AnimatedVisibility(visible = state.checks.isNotEmpty()) {
            Checklist(download = download, checks = state.checks)
        }

        val blocked = !state.checking && state.checks.isNotEmpty() && !state.canResume
        AnimatedVisibility(visible = blocked) {
            InfoBanner(
                icon = R.drawable.ic_error,
                text = stringResource(R.string.change_link_blocked),
                colors = MaterialTheme.extendedColors.fail,
            )
        }

        AnimatedVisibility(visible = state.canResume) {
            val hash = download.hashCheck?.takeIf { !it.expected.isNullOrBlank() }
            val resumeFrom = bytesText(download.downloadedBytes)
            InfoBanner(
                icon = R.drawable.ic_verified_user,
                text = if (hash != null) {
                    stringResource(R.string.change_link_banner, resumeFrom, hash.algorithm.label)
                } else {
                    stringResource(R.string.change_link_banner_no_hash, resumeFrom)
                },
            )
        }

        FittingButtonRow(weights = listOf(1f, 2f), spacing = Spacing.s + Spacing.xs / 2) {
            FilledTonalButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = Dimens.MainButton),
            ) {
                Text(
                    stringResource(R.string.action_cancel),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Button(
                onClick = { onApply(false) },
                enabled = state.canResume,
                modifier = Modifier.heightIn(min = Dimens.MainButton),
            ) {
                Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = null, modifier = Modifier.size(Dimens.IconMedium))
                Text(
                    stringResource(R.string.update_and_resume),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(start = Spacing.s),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        TextButton(
            onClick = { onApply(true) },
            enabled = state.canRestart,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) { Text(stringResource(R.string.restart_instead), style = MaterialTheme.typography.labelLargeEmphasized) }
    }
}

@Composable
private fun Checklist(download: Download, checks: List<LinkCheck>) {
    GroupedColumn(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        checks.forEachIndexed { index, check ->
            GroupedItem(position = groupPosition(index, checks.size)) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.m + Spacing.xs / 2),
                ) {
                    CheckBadge(check.result)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(check.kind.labelRes()), style = MaterialTheme.typography.bodyLarge)
                        checkNote(check)?.let { note ->
                            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (check.kind == LinkCheckKind.SAME_SIZE && check.result == CheckResult.PASS) {
                        download.totalBytes?.let {
                            Text(bytesText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** 28dp circle: check (pass), exclamation (warn), cross (fail), spinner (pending). */
@Composable
private fun CheckBadge(result: CheckResult) {
    val extended = MaterialTheme.extendedColors
    val label = stringResource(
        when (result) {
            CheckResult.PASS -> R.string.check_pass
            CheckResult.WARN -> R.string.check_warn
            CheckResult.FAIL -> R.string.check_fail
            CheckResult.PENDING -> R.string.check_pending
        },
    )
    Crossfade(targetState = result, label = "badge") { value ->
        val colors: ColorPair = when (value) {
            CheckResult.PASS -> extended.pass
            CheckResult.WARN -> extended.warn
            CheckResult.FAIL -> extended.fail
            CheckResult.PENDING -> ColorPair(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.primary)
        }
        Box(
            modifier = Modifier
                .size(Dimens.Badge)
                .background(colors.container, ShapeTokens.Full)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            when (value) {
                CheckResult.PENDING -> AppLoadingIndicator(color = colors.onContainer, modifier = Modifier.size(Dimens.Badge))
                else -> Icon(
                    painter = painterResource(
                        when (value) {
                            CheckResult.PASS -> R.drawable.ic_check
                            CheckResult.WARN -> R.drawable.ic_warning
                            else -> R.drawable.ic_close
                        },
                    ),
                    contentDescription = null,
                    tint = colors.onContainer,
                    modifier = Modifier.size(Dimens.BadgeIcon),
                )
            }
        }
    }
}

/** Why a check warned or failed, in plain words. */
@Composable
private fun checkNote(check: LinkCheck): String? = when {
    check.kind == LinkCheckKind.SAME_SIZE && check.result == CheckResult.FAIL ->
        check.newSize?.let { stringResource(R.string.check_size_new, bytesText(it)) } ?: stringResource(R.string.check_size_unknown)
    check.kind == LinkCheckKind.VALIDATORS && check.result == CheckResult.WARN -> stringResource(R.string.check_validators_warn)
    check.kind == LinkCheckKind.RESUME_SUPPORT && check.result == CheckResult.FAIL -> stringResource(R.string.check_resume_fail)
    else -> null
}

private fun LinkCheckKind.labelRes(): Int = when (this) {
    LinkCheckKind.SAME_SIZE -> R.string.check_same_size
    LinkCheckKind.VALIDATORS -> R.string.check_validators
    LinkCheckKind.RESUME_SUPPORT -> R.string.check_resume
}

// region Previews

@ScreenPreviews
@Composable
private fun ChangeLinkPreview() {
    PreviewTheme {
        ChangeLinkContent(
            download = SampleData.downloads().first(),
            state = ChangeLinkUiState(
                newLink = "https://mirror2.example.net/files/mountain-trail-4k.mp4",
                checks = LinkCheckKind.entries.map { LinkCheck(it, CheckResult.PASS) },
            ),
            onNewLinkChange = {},
            onPaste = {},
            onCancel = {},
            onApply = {},
        )
    }
}

@androidx.compose.ui.tooling.preview.Preview(name = "Mixed results", widthDp = 390, heightDp = 760, showBackground = true)
@Composable
private fun ChangeLinkMixedPreview() {
    PreviewTheme {
        ChangeLinkContent(
            download = SampleData.downloads().first(),
            state = ChangeLinkUiState(
                newLink = "https://mirror3.example.org/mountain-trail-4k.mp4",
                checks = listOf(
                    LinkCheck(LinkCheckKind.SAME_SIZE, CheckResult.FAIL, newSize = 1_150_000_000),
                    LinkCheck(LinkCheckKind.VALIDATORS, CheckResult.WARN),
                    LinkCheck(LinkCheckKind.RESUME_SUPPORT, CheckResult.FAIL),
                ),
            ),
            onNewLinkChange = {},
            onPaste = {},
            onCancel = {},
            onApply = {},
        )
    }
}

// endregion
