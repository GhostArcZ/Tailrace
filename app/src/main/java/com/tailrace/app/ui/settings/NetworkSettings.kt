package com.tailrace.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import com.tailrace.app.R
import com.tailrace.app.engine.android.AllFilesAccess
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.tailrace.app.domain.model.AppSettings
import com.tailrace.app.domain.model.ProxyCheck
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.domain.model.ProxyType
import com.tailrace.app.domain.model.SeedGoal
import com.tailrace.app.domain.model.VpnState
import com.tailrace.app.ui.components.AdaptiveSheet
import com.tailrace.app.ui.components.AppLoadingIndicator
import com.tailrace.app.ui.components.ConnectedChoiceGroup
import com.tailrace.app.ui.components.TailraceFilterChip
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.InfoBanner
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Settings → Torrents: only over a VPN (with what the phone has now), sharing after a download,
 * an upload cap and encrypted peers only.
 */
@Composable
internal fun TorrentSettings(settings: AppSettings, vpn: VpnState, onEvent: (SettingsEvent) -> Unit) {
    GroupedColumn(Modifier.padding(horizontal = Dimens.ScreenGutter)) {
        if (AllFilesAccess.applies) {
            GroupedItem(GroupPosition.First) { AllFilesAccessSetting() }
        }
        GroupedItem(if (AllFilesAccess.applies) GroupPosition.Middle else GroupPosition.First) {
            Column {
                SwitchSetting(
                    icon = R.drawable.ic_vpn_lock,
                    title = stringResource(R.string.settings_vpn_only),
                    body = stringResource(R.string.settings_vpn_only_body),
                    checked = settings.torrentVpnOnly,
                    onCheckedChange = { onEvent(SettingsEvent.TorrentVpnOnly(it)) },
                )
                AnimatedVisibility(visible = settings.torrentVpnOnly) {
                    VpnStatusLine(vpn, Modifier.padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l))
                }
            }
        }
        GroupedItem(GroupPosition.Middle) {
            ChoiceSetting(R.drawable.ic_upload, stringResource(R.string.settings_seed), body = stringResource(R.string.settings_seed_body)) {
                ConnectedChoiceGroup(
                    options = SeedGoal.entries,
                    selected = settings.seedGoal,
                    onSelect = { onEvent(SettingsEvent.SeedGoal(it)) },
                    label = { seedGoalText(it) },
                )
            }
        }
        GroupedItem(GroupPosition.Middle) {
            ChoiceSetting(R.drawable.ic_swap_vert, stringResource(R.string.settings_upload_limit), body = stringResource(R.string.settings_upload_limit_body)) {
                ConnectedChoiceGroup(
                    options = AppSettings.UploadLimitChoices,
                    selected = settings.torrentUploadLimit.takeIf { it in AppSettings.UploadLimitChoices } ?: 0L,
                    onSelect = { onEvent(SettingsEvent.TorrentUploadLimit(it)) },
                    // Four to a row: respects the user's Bytes vs Bits speed format preference.
                    label = { if (it == 0L) stringResource(R.string.upload_limit_none) else com.tailrace.app.ui.components.speedText(it) },
                )
            }
        }
        GroupedItem(GroupPosition.Last) {
            SwitchSetting(
                icon = R.drawable.ic_shield_lock,
                title = stringResource(R.string.settings_encryption),
                body = stringResource(R.string.settings_encryption_body),
                checked = settings.torrentRequireEncryption,
                onCheckedChange = { onEvent(SettingsEvent.TorrentEncryption(it)) },
            )
        }
    }
}

/**
 * "Write into any folder": Android's All files access, which only the system's own page can turn
 * on or off. Read again each time the screen comes back (from that page).
 */
@Composable
internal fun AllFilesAccessSetting() {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(AllFilesAccess.granted()) }
    LifecycleResumeEffect(Unit) {
        granted = AllFilesAccess.granted()
        onPauseOrDispose { }
    }
    SwitchSetting(
        icon = R.drawable.ic_folder,
        title = stringResource(R.string.settings_all_files),
        body = stringResource(if (granted) R.string.settings_all_files_on else R.string.settings_all_files_off),
        checked = granted,
        onCheckedChange = { AllFilesAccess.settingsIntent(context)?.let { runCatching { context.startActivity(it) } } },
    )
}

/** "VPN connected · tun0" in the tertiary colours, or "No VPN connected" as a warning. */
@Composable
internal fun VpnStatusLine(vpn: VpnState, modifier: Modifier = Modifier) {
    InfoBanner(
        icon = if (vpn.connected) R.drawable.ic_vpn_lock else R.drawable.ic_warning,
        text = if (vpn.connected) {
            vpn.interfaceName?.let { stringResource(R.string.vpn_connected_named, it) } ?: stringResource(R.string.vpn_connected)
        } else {
            stringResource(R.string.vpn_none)
        },
        detail = if (vpn.connected) null else stringResource(R.string.vpn_none_detail),
        colors = if (vpn.connected) MaterialTheme.extendedColors.pass else MaterialTheme.extendedColors.warn,
        modifier = modifier,
    )
}

@Composable
internal fun seedGoalText(goal: SeedGoal): String = when (goal) {
    SeedGoal.OFF -> stringResource(R.string.seed_off)
    SeedGoal.RATIO_1 -> stringResource(R.string.seed_times, 1)
    SeedGoal.RATIO_2 -> stringResource(R.string.seed_times, 2)
    SeedGoal.ALWAYS -> stringResource(R.string.seed_always)
}

/** "Off · connects directly", or "SOCKS5 · 10.0.0.2:1080 · Downloads, Torrents". */
@Composable
internal fun proxySummary(proxy: ProxySettings): String {
    if (proxy.unreadable) return stringResource(R.string.proxy_unreadable_body)
    if (!proxy.active) return stringResource(R.string.proxy_off_body)
    val uses = buildList {
        if (proxy.forDownloads) add(stringResource(R.string.proxy_for_downloads))
        if (proxy.forBrowser) add(stringResource(R.string.proxy_for_browser))
        if (proxy.forTorrents) add(stringResource(if (proxy.forTorrentPeers) R.string.proxy_for_torrents_peers else R.string.proxy_for_torrents))
    }
    val head = "${proxyTypeText(proxy.type)} · ${proxy.address}"
    return if (uses.isEmpty()) stringResource(R.string.proxy_summary_unused, head) else "$head · ${uses.joinToString(", ")}"
}

@Composable
private fun proxyTypeText(type: ProxyType): String = stringResource(
    when (type) {
        ProxyType.OFF -> R.string.proxy_type_off
        ProxyType.HTTP -> R.string.proxy_type_http
        ProxyType.SOCKS5 -> R.string.proxy_type_socks
    },
)

/**
 * Settings → Proxy: the kind, the server and its port, an optional sign-in, and what goes through
 * it. Nothing is saved until Save, so a half-typed server never carries a download; "Test" tries
 * what is typed.
 */
@Composable
internal fun ProxySheet(
    current: ProxySettings,
    onSave: (ProxySettings) -> Unit,
    onDismiss: () -> Unit,
    test: suspend (ProxySettings) -> ProxyCheck,
) {
    AdaptiveSheet(onDismissRequest = onDismiss) {
        ProxyContent(current.takeIf { !it.unreadable } ?: ProxySettings(), onSave, test)
    }
}

/** The sheet's form, on its own for previews and the design captures. */
@Composable
internal fun ProxyContent(
    current: ProxySettings,
    onSave: (ProxySettings) -> Unit,
    test: suspend (ProxySettings) -> ProxyCheck,
    initialCheck: ProxyCheck? = null,
) {
    var type by rememberSaveable { mutableStateOf(current.type) }
    val host = rememberTextFieldState(current.host)
    val port = rememberTextFieldState(current.port.takeIf { it > 0 }?.toString().orEmpty())
    var auth by rememberSaveable { mutableStateOf(current.auth) }
    val user = rememberTextFieldState(current.username)
    // Not saved with the screen, as the other fields are: that would hand the password to the system. One
    // typed before the screen was made anew is asked for again, rather than the old one kept in its place.
    var passwordTyped by rememberSaveable { mutableStateOf(false) }
    val password = remember { TextFieldState(if (passwordTyped) "" else current.password) }
    LaunchedEffect(password) { snapshotFlow { password.text.toString() }.first { it != current.password }.let { passwordTyped = true } }
    var forDownloads by rememberSaveable { mutableStateOf(current.forDownloads) }
    var forBrowser by rememberSaveable { mutableStateOf(current.forBrowser) }
    var forTorrents by rememberSaveable { mutableStateOf(current.forTorrents) }
    var forTorrentPeers by rememberSaveable { mutableStateOf(current.forTorrentPeers) }
    // The result, and the test running, each with the values it is about: it says nothing of others typed since.
    var checked by remember { mutableStateOf<Pair<List<Any>, ProxyCheck>?>(null) }
    var testing by remember { mutableStateOf<List<Any>?>(null) }
    var testJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val scope = rememberCoroutineScope()

    val typedPort = port.text.toString().toIntOrNull()
    val draft = ProxySettings(
        type = type,
        host = host.text.toString().trim(),
        port = typedPort ?: if (type == ProxyType.HTTP) ProxySettings.DEFAULT_HTTP_PORT else ProxySettings.DEFAULT_SOCKS_PORT,
        auth = auth,
        username = user.text.toString(),
        password = password.text.toString(),
        forDownloads = forDownloads,
        forBrowser = forBrowser,
        forTorrents = forTorrents,
        forTorrentPeers = forTorrentPeers,
    )
    val on = type != ProxyType.OFF
    val hostError = on && host.text.isNotEmpty() && !ProxySettings.isValidHost(host.text.toString())
    val portError = on && port.text.isNotEmpty() && typedPort !in 1..65535
    val canSave = !on || (ProxySettings.isValidHost(draft.host) && !portError)

    val typed = listOf(draft.type, draft.host, draft.port, draft.auth, draft.username, draft.password)
    val first = remember { typed }
    val check = checked?.takeIf { it.first == typed }?.second ?: initialCheck.takeIf { checked == null && typed == first }
    val testingThis = testing == typed

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Dimens.ScreenGutter)
            .padding(bottom = Spacing.xl)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Text(
            stringResource(R.string.proxy_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            modifier = Modifier
                .padding(horizontal = Spacing.s)
                .semantics { heading() },
        )
        ConnectedChoiceGroup(
            options = ProxyType.entries,
            selected = type,
            onSelect = { type = it },
            label = { proxyTypeText(it) },
        )
        AnimatedVisibility(visible = on) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    LabeledField(
                        state = host,
                        label = stringResource(R.string.proxy_server),
                        placeholder = stringResource(R.string.proxy_server_hint),
                        leadingIcon = R.drawable.ic_proxy,
                        isError = hostError,
                        supportingText = if (hostError) stringResource(R.string.proxy_invalid_server) else null,
                        modifier = Modifier.weight(2f),
                    )
                    LabeledField(
                        state = port,
                        label = stringResource(R.string.proxy_port),
                        placeholder = if (type == ProxyType.HTTP) ProxySettings.DEFAULT_HTTP_PORT.toString() else ProxySettings.DEFAULT_SOCKS_PORT.toString(),
                        keyboardType = KeyboardType.Number,
                        isError = portError,
                        supportingText = if (portError) stringResource(R.string.proxy_invalid_port) else null,
                        modifier = Modifier.weight(1f),
                    )
                }
                GroupedColumn {
                    GroupedItem(if (auth) GroupPosition.First else GroupPosition.Single) {
                        SwitchSetting(
                            icon = R.drawable.ic_key,
                            title = stringResource(R.string.proxy_auth),
                            body = stringResource(R.string.proxy_auth_body),
                            checked = auth,
                            onCheckedChange = { auth = it },
                        )
                    }
                    AnimatedVisibility(visible = auth) {
                        GroupedItem(GroupPosition.Last) {
                            Column(
                                modifier = Modifier.padding(Spacing.l),
                                verticalArrangement = Arrangement.spacedBy(Spacing.m),
                            ) {
                                LabeledField(state = user, label = stringResource(R.string.proxy_user), keyboardType = KeyboardType.Text, imeAction = androidx.compose.ui.text.input.ImeAction.Next)
                                LabeledField(state = password, label = stringResource(R.string.proxy_password), secret = true)
                            }
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        stringResource(R.string.proxy_use_for),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Spacing.l),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        TailraceFilterChip(forDownloads, { forDownloads = !forDownloads }, stringResource(R.string.proxy_for_downloads))
                        TailraceFilterChip(forBrowser, { forBrowser = !forBrowser }, stringResource(R.string.proxy_for_browser))
                        TailraceFilterChip(forTorrents, { forTorrents = !forTorrents }, stringResource(R.string.proxy_for_torrents))
                    }
                }
                AnimatedVisibility(visible = forTorrents) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
                        GroupedColumn {
                            GroupedItem(GroupPosition.Single) {
                                SwitchSetting(
                                    icon = R.drawable.ic_torrent,
                                    title = stringResource(R.string.proxy_for_torrent_peers),
                                    body = stringResource(R.string.proxy_for_torrent_peers_body),
                                    checked = forTorrentPeers,
                                    onCheckedChange = { forTorrentPeers = it },
                                )
                            }
                        }
                        // What each kind can't do, said before it surprises anyone.
                        if (type == ProxyType.HTTP) {
                            InfoBanner(
                                icon = R.drawable.ic_torrent,
                                text = stringResource(if (forTorrentPeers) R.string.proxy_torrents_http else R.string.proxy_torrents_http_trackers),
                            )
                        }
                    }
                }
                ProxyCheckLine(testingThis, check)
            }
        }
        com.tailrace.app.ui.components.FittingButtonRow(
            weights = if (on) listOf(1f, 2f) else listOf(1f),
            spacing = Spacing.s,
        ) {
            if (on) {
                FilledTonalButton(
                    onClick = {
                        testJob?.cancel()
                        testing = typed
                        checked = null
                        testJob = scope.launch {
                            try {
                                checked = typed to test(draft)
                            } finally {
                                if (testing == typed) testing = null
                            }
                        }
                    },
                    enabled = canSave && !testingThis,
                    modifier = Modifier.heightIn(min = Dimens.MainButton),
                ) {
                    Text(stringResource(R.string.proxy_test), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, softWrap = false)
                }
            }
            Button(
                onClick = { onSave(if (on) draft else current.copy(type = ProxyType.OFF)) },
                enabled = canSave && !testingThis,
                modifier = Modifier.heightIn(min = Dimens.MainButton),
            ) {
                Text(stringResource(R.string.proxy_save), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun ProxyCheckLine(testing: Boolean, check: ProxyCheck?) {
    when {
        testing -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
            modifier = Modifier.padding(horizontal = Spacing.l),
        ) {
            AppLoadingIndicator(Modifier.size(Dimens.IconLarge))
            Text(stringResource(R.string.proxy_testing), style = MaterialTheme.typography.bodyMedium)
        }
        check is ProxyCheck.Works -> InfoBanner(
            icon = R.drawable.ic_check,
            text = stringResource(R.string.proxy_works, check.millis),
            colors = MaterialTheme.extendedColors.pass,
        )
        check is ProxyCheck.Failed -> InfoBanner(
            icon = R.drawable.ic_error,
            text = stringResource(if (check.wrongLogin) R.string.proxy_wrong_login else R.string.proxy_failed),
            // Java's own messages can end in an empty line.
            detail = check.reason.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n"),
            colors = MaterialTheme.extendedColors.fail,
        )
    }
}
