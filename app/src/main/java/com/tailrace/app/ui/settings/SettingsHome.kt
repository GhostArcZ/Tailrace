package com.tailrace.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import com.tailrace.app.domain.model.ProxyCheck
import com.tailrace.app.domain.model.ProxySettings
import com.tailrace.app.ui.components.GroupedColumn
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing

/** The first screen: the search box and the groups with what is chosen in them, so many checks need no tap. */
@Composable
internal fun SettingsHome(
    state: SettingsUiState.Ready,
    appInfo: AppInfo,
    onOpenPage: (SettingsPage, sought: Int?) -> Unit,
    onEvent: (SettingsEvent) -> Unit,
    onCopyDetails: () -> Unit,
    checkProxy: suspend (ProxySettings) -> ProxyCheck,
) {
    val query = rememberTextFieldState()
    var editingProxy by rememberSaveable { mutableStateOf(false) }
    val gutter = Modifier.padding(horizontal = Dimens.ScreenGutter)
    SettingsSearchField(query, gutter.padding(top = Spacing.s, bottom = Spacing.l))
    val asked = query.text.toString().trim()
    BackHandler(enabled = query.text.isNotEmpty()) { query.clearText() }
    if (asked.isNotEmpty()) {
        SearchResults(asked, gutter) { found -> if (found.page == null) editingProxy = true else onOpenPage(found.page, SearchableSettings.indexOf(found)) }
    } else {
        Column(gutter, verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
            GroupedColumn {
                PageItem(SettingsPage.SAVING, savingSummary(state.settings), GroupPosition.First, onOpenPage)
                PageItem(SettingsPage.SPEED, speedSummary(state.settings), GroupPosition.Middle, onOpenPage)
                PageItem(SettingsPage.WHEN, whenSummary(state.settings), GroupPosition.Last, onOpenPage)
            }
            GroupedColumn {
                PageItem(SettingsPage.BROWSER, browserSummary(state.settings), GroupPosition.First, onOpenPage)
                PageItem(SettingsPage.TORRENTS, torrentsSummary(state.settings), GroupPosition.Middle, onOpenPage)
                GroupedItem(GroupPosition.Last, onClick = { editingProxy = true }) {
                    LinkSetting(R.drawable.ic_proxy, stringResource(R.string.settings_proxy), proxySummary(state.settings.proxy))
                }
            }
            GroupedColumn {
                PageItem(SettingsPage.LOOK, lookSummary(state.settings), GroupPosition.First, onOpenPage)
                PageItem(SettingsPage.DATA, dataSummary(state.settings, state.autoBackup), GroupPosition.Last, onOpenPage)
            }
        }
        AboutSection(appInfo, onCopyDetails)
    }
    if (editingProxy) {
        ProxySheet(
            current = state.settings.proxy,
            onSave = {
                editingProxy = false
                onEvent(SettingsEvent.Proxy(it))
            },
            onDismiss = { editingProxy = false },
            test = checkProxy,
        )
    }
}

@Composable
private fun PageItem(page: SettingsPage, summary: String, position: GroupPosition, onOpenPage: (SettingsPage, sought: Int?) -> Unit) {
    GroupedItem(position, onClick = { onOpenPage(page, null) }) {
        LinkSetting(page.icon, stringResource(page.title), summary)
    }
}
