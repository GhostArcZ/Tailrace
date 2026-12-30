package com.tailrace.app.ui.browser

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.util.Formatters
import com.tailrace.app.ui.components.CheckSwitch
import com.tailrace.app.ui.components.LabeledCheckbox
import com.tailrace.app.ui.components.LabeledField
import com.tailrace.app.ui.components.MonoBox
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing

// The Browser's dialogs: what to do with a long-pressed link, and clearing browsing data.

/**
 * What was long-pressed on a page: a link (a web page or a magnet link), an image, or both (an
 * image that is a link). Either may be null, never both.
 */
internal data class PressedOnPage(val link: String?, val image: String?)

/** What can be done with a long-pressed link or image, as a list (three buttons don't fit side by side). */
@Composable
internal fun LinkMenu(
    pressed: PressedOnPage,
    onOpenInNewTab: (String) -> Unit,
    onDownload: (String) -> Unit,
    onAddTorrent: (String) -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
    /** Null where it isn't offered: in a private tab, whose new tabs are private anyway. */
    onOpenInPrivateTab: ((String) -> Unit)? = null,
) {
    val link = pressed.link
    val image = pressed.image
    val magnet = link != null && com.tailrace.app.domain.model.MagnetLinks.isMagnet(link)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    when {
                        magnet -> R.string.browser_magnet_title
                        link == null -> R.string.browser_image_title
                        else -> R.string.browser_link_title
                    },
                ),
            )
        },
        text = {
            val shownUrl = link ?: image.orEmpty()
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                MonoBox(
                    text = shownUrl,
                    onCopy = { onCopy(shownUrl) },
                    copyLabel = stringResource(R.string.copy_link),
                    modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.s),
                )
                if (link != null) {
                    if (magnet) {
                        LinkAction(R.drawable.ic_torrent, stringResource(R.string.browser_link_add_torrent)) { onAddTorrent(link) }
                    } else {
                        LinkAction(R.drawable.ic_open_in_new, stringResource(R.string.browser_link_new_tab)) { onOpenInNewTab(link) }
                        onOpenInPrivateTab?.let { open ->
                            LinkAction(R.drawable.ic_private, stringResource(R.string.browser_link_private_tab)) { open(link) }
                        }
                        LinkAction(R.drawable.ic_download, stringResource(R.string.browser_link_download)) { onDownload(link) }
                    }
                    LinkAction(R.drawable.ic_content_copy, stringResource(R.string.browser_link_copy)) { onCopy(link) }
                }
                if (image != null) {
                    LinkAction(R.drawable.ic_image, stringResource(R.string.browser_image_new_tab)) { onOpenInNewTab(image) }
                    LinkAction(R.drawable.ic_download, stringResource(R.string.browser_image_download)) { onDownload(image) }
                    LinkAction(R.drawable.ic_content_copy, stringResource(R.string.browser_image_copy)) { onCopy(image) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** Clearing the history and, if ticked, every site's data; [onClear] gets what was ticked. */
@Composable
internal fun ClearDataDialog(onClear: (history: Boolean, site: Boolean) -> Unit, onDismiss: () -> Unit) {
    var history by rememberSaveable { mutableStateOf(true) }
    var site by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_clear_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                LabeledCheckbox(
                    checked = history,
                    onCheckedChange = { history = it },
                    label = stringResource(R.string.browser_clear_history_option),
                )
                LabeledCheckbox(
                    checked = site,
                    onCheckedChange = { site = it },
                    label = stringResource(R.string.browser_clear_site_option),
                )
                Text(
                    stringResource(R.string.browser_clear_site_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 40.dp),
                )
                Text(
                    stringResource(R.string.browser_clear_files_stay),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = Spacing.s),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = history || site, onClick = { onClear(history, site) }) { Text(stringResource(R.string.browser_clear_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** A page wants to save a file it made ([site]: whose page): its name, which can be changed, and size. */
@Composable
internal fun SavePageFileDialog(file: PageFile, site: String?, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val typed = rememberTextFieldState(file.name)
    val save = { onSave(PageFiles.nameFor(typed.text.toString().ifBlank { file.name }, file.mimeType)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_download), contentDescription = null) },
        title = { Text(stringResource(R.string.browser_file_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                val from = if (site != null) stringResource(R.string.browser_file_from, site) else null
                val size = file.sizeBytes?.let(Formatters::bytes)
                Text(
                    listOfNotNull(from, size).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LabeledField(
                    state = typed,
                    label = stringResource(R.string.browser_folder_name),
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                    imeAction = ImeAction.Done,
                    onKeyboardAction = { save() },
                )
            }
        },
        confirmButton = { TextButton(onClick = save) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Private browsing is about to be turned off: its [tabs] are closed with it, and don't come back. */
@Composable
internal fun PrivateOffDialog(tabs: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_private), contentDescription = null) },
        title = { Text(stringResource(R.string.browser_private_off_title)) },
        text = { Text(pluralStringResource(R.plurals.browser_private_off_body, tabs, tabs)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.browser_private_off)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** One thing to do with a long-pressed link: a row with its icon, the whole row a button. */
@Composable
private fun LinkAction(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.ActionButton)
            .clip(ShapeTokens.Chip)
            .clickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** One site's connection, and its choices: its new windows, its ad-block exception, and its data. */
@Composable
internal fun SiteSettingsDialog(
    site: String,
    connection: Connection?,
    popupsBlocked: Boolean,
    onPopupsBlocked: (Boolean) -> Unit,
    adsAllowed: Boolean = false,
    onAdsAllowed: (Boolean) -> Unit = {},
    adBlockEnabled: Boolean = false,
    onClearData: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(site) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                if (connection != null) ConnectionRow(connection)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = popupsBlocked, role = Role.Switch, onValueChange = onPopupsBlocked)
                        .padding(vertical = Spacing.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.browser_block_popups), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.browser_block_popups_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    CheckSwitch(checked = popupsBlocked, onCheckedChange = null)
                }
                if (adBlockEnabled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = adsAllowed, role = Role.Switch, onValueChange = onAdsAllowed)
                            .padding(vertical = Spacing.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.browser_allow_ads), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.browser_allow_ads_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        CheckSwitch(checked = adsAllowed, onCheckedChange = null)
                    }
                }
                LinkAction(R.drawable.ic_delete, stringResource(R.string.browser_clear_site), onClearData)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.browser_site_done)) } },
    )
}

/** Whether what goes to the site and back can be read on the way, and what that means. */
@Composable
private fun ConnectionRow(connection: Connection) {
    val secure = connection == Connection.SECURE
    val body = when (connection) {
        Connection.SECURE -> R.string.browser_connection_secure_body
        Connection.INSECURE -> R.string.browser_connection_insecure_body
        Connection.ACCEPTED -> R.string.browser_connection_accepted_body
    }
    Row(Modifier.fillMaxWidth().padding(bottom = Spacing.s), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Icon(
            painterResource(if (secure) R.drawable.ic_shield_lock else R.drawable.ic_warning),
            contentDescription = null,
            tint = if (secure) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(if (secure) R.string.browser_connection_secure else R.string.browser_connection_insecure),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(stringResource(body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Warns when a site's TLS certificate fails validation. Cancels by default. */
@Composable
internal fun SslErrorDialog(
    host: String,
    reason: String,
    onGoBack: () -> Unit,
    onContinue: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onGoBack,
        icon = { Icon(painterResource(R.drawable.ic_warning), contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.browser_ssl_title)) },
        text = { Text(stringResource(R.string.browser_ssl_body, host, reason)) },
        confirmButton = {
            TextButton(onClick = onGoBack) { Text(stringResource(R.string.browser_ssl_go_back)) }
        },
        dismissButton = {
            TextButton(onClick = onContinue) {
                Text(stringResource(R.string.browser_ssl_continue), color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

/** What the site calls its sign-in, on one short line: it can be any text, long enough to push the site's name away. */
internal fun shortRealm(realm: String): String? =
    realm.map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }.joinToString("").trim().take(MAX_REALM).takeIf { it.isNotEmpty() }

private const val MAX_REALM = 60

/** Website HTTP Basic/Digest sign-in dialog (for non-proxy challenges). */
@Composable
internal fun HttpAuthDialog(
    host: String,
    realm: String?,
    onSignIn: (username: String, password: String) -> Unit,
    onCancel: () -> Unit,
    /** What is typed goes to the site encrypted; said when it doesn't. */
    secure: Boolean = true,
) {
    val user = rememberTextFieldState()
    val pass = rememberTextFieldState()
    val submit = { onSignIn(user.text.toString(), pass.text.toString()) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.browser_auth_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                Text(
                    stringResource(R.string.browser_auth_body, realm?.let(::shortRealm)?.let { "$host ($it)" } ?: host),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!secure) ConnectionRow(Connection.INSECURE)
                LabeledField(
                    state = user,
                    label = stringResource(R.string.browser_auth_username),
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                    imeAction = ImeAction.Next,
                )
                LabeledField(
                    state = pass,
                    label = stringResource(R.string.browser_auth_password),
                    secret = true,
                    imeAction = ImeAction.Done,
                    onKeyboardAction = { submit() },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = submit) { Text(stringResource(R.string.browser_auth_sign_in)) }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** Find in page: what to look for, which match of how many, the next and previous, and Close. */
@Composable
internal fun FindBar(match: Pair<Int, Int>?, onFind: (String) -> Unit, onNext: (Boolean) -> Unit, onClose: () -> Unit) {
    val query = rememberTextFieldState()
    val focus = remember { FocusRequester() }
    val currentOnFind by rememberUpdatedState(onFind)
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(query) { snapshotFlow { query.text.toString() }.collect { currentOnFind(it) } }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextField(
            state = query,
            modifier = Modifier.weight(1f).focusRequester(focus),
            placeholder = { Text(stringResource(R.string.browser_find)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            onKeyboardAction = { onNext(true) },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
        )
        match?.let { (shown, total) ->
            val spoken = stringResource(R.string.browser_find_count, shown, total)
            Text(
                "$shown/$total",
                style = MaterialTheme.typography.labelLarge,
                color = if (total == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = Spacing.s)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = spoken
                    },
            )
        }
        IconButton(onClick = { onNext(false) }, enabled = (match?.second ?: 0) > 0) {
            Icon(painterResource(R.drawable.ic_expand_less), stringResource(R.string.browser_find_previous))
        }
        IconButton(onClick = { onNext(true) }, enabled = (match?.second ?: 0) > 0) {
            Icon(painterResource(R.drawable.ic_expand_more), stringResource(R.string.browser_find_next))
        }
        IconButton(onClick = onClose) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.browser_find_close))
        }
    }
}
