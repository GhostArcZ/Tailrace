package com.tailrace.app.ui.browser

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.Hyphens
import com.tailrace.app.R
import com.tailrace.app.ui.theme.Spacing
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The open page's menu: what is done most with the page itself as a row of buttons, then its videos,
 * then the tabs, then the rest. [onDismiss] closes it, before what was picked is done.
 */
@Composable
internal fun BrowserMenuContent(state: BrowserUiState, actions: BrowserActions, onDismiss: () -> Unit, onFind: () -> Unit, onSiteSettings: () -> Unit) {
    val hasSite = state.url?.toHttpUrlOrNull() != null
    val pick = { action: () -> Unit ->
        onDismiss()
        action()
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.xs), horizontalArrangement = Arrangement.SpaceBetween) {
        PageButton(R.drawable.ic_arrow_forward, stringResource(R.string.browser_forward), enabled = state.canGoForward) { pick(actions.onForward) }
        PageButton(
            if (state.bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark,
            stringResource(if (state.bookmarked) R.string.browser_bookmark_remove_this else R.string.browser_bookmark_add),
            enabled = hasSite,
        ) { pick(actions.onToggleBookmark) }
        PageButton(R.drawable.ic_share, stringResource(R.string.browser_share_page), enabled = hasSite) { pick(actions.onSharePage) }
        PageButton(R.drawable.ic_content_copy, stringResource(R.string.browser_copy_link), enabled = hasSite) { pick(actions.onCopyLink) }
    }
    HorizontalDivider(Modifier.padding(vertical = Spacing.xs))
    if (state.videos.isNotEmpty()) {
        // Always the list, also when the round button would go straight to the one that plays.
        MenuItem(
            R.drawable.ic_videocam,
            stringResource(R.string.browser_menu_videos),
            body = pluralStringResource(R.plurals.browser_menu_videos_found, state.videos.size, state.videos.size),
        ) { pick { actions.onShowVideos(true) } }
        HorizontalDivider(Modifier.padding(vertical = Spacing.xs))
    }
    MenuItem(R.drawable.ic_add, stringResource(R.string.browser_new_tab)) { pick(actions.onNewTab) }
    MenuItem(R.drawable.ic_private, stringResource(R.string.browser_new_private_tab)) { pick(actions.onNewPrivateTab) }
    if (state.canReopen) MenuItem(R.drawable.ic_refresh, stringResource(R.string.browser_reopen_tab)) { pick(actions.onReopenTab) }
    HorizontalDivider(Modifier.padding(vertical = Spacing.xs))
    MenuItem(R.drawable.ic_search, stringResource(R.string.browser_find)) { pick(onFind) }
    MenuItem(R.drawable.ic_desktop, stringResource(R.string.browser_desktop_site), checked = state.desktop) { pick(actions.onToggleDesktop) }
    MenuItem(
        R.drawable.ic_block,
        stringResource(R.string.browser_block_ads),
        body = if (state.adBlock) pluralStringResource(R.plurals.browser_ads_blocked, state.adsBlocked, state.adsBlocked) else null,
        checked = state.adBlock,
    ) { pick(actions.onToggleAdBlock) }
    MenuItem(R.drawable.ic_tune, stringResource(R.string.browser_site_settings), enabled = hasSite) { pick(onSiteSettings) }
}

@Composable
private fun PageButton(@DrawableRes icon: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(painterResource(icon), contentDescription = label) }
}

@Composable
private fun MenuItem(@DrawableRes icon: Int, text: String, body: String? = null, checked: Boolean? = null, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                // A long word that still has to be divided gets its hyphen (German).
                Text(text, style = LocalTextStyle.current.copy(hyphens = Hyphens.Auto))
                if (body != null) Text(body, style = MaterialTheme.typography.bodySmall.copy(hyphens = Hyphens.Auto), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        enabled = enabled,
        leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
        trailingIcon = checked?.let { on -> { Checkbox(checked = on, onCheckedChange = null) } },
        modifier = if (checked == null) {
            Modifier
        } else {
            Modifier.semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(checked)
            }
        },
        onClick = onClick,
    )
}
