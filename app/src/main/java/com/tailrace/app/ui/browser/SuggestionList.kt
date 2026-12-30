package com.tailrace.app.ui.browser

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.Links
import com.tailrace.app.domain.model.SearchEngine
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.settings.searchEngineName
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.groupPosition
import com.tailrace.app.util.ClipboardLinks

/** Over the open page while its address box is typed in: where that can lead. A tap beside the rows goes back to the page. */
@Composable
internal fun SuggestionList(
    suggestions: AddressSuggestions,
    engine: SearchEngine,
    /** A link was copied: offered while nothing is typed. */
    copiedLink: Boolean,
    onGo: (String) -> Unit,
    onOpen: (String) -> Unit,
    onCopiedLink: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
    /** The page the box is over: first of all while nothing else is typed. */
    page: ShownPage? = null,
    onCopyPage: () -> Unit = {},
    onSharePage: () -> Unit = {},
) {
    val leave by rememberUpdatedState(onLeave)
    Surface(
        modifier = modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { leave() } }.testTag(SUGGESTIONS_TAG),
        color = MaterialTheme.colorScheme.surface,
    ) {
        // Only the list ends above the keyboard; the page under it keeps its size.
        Box(Modifier.imePadding(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = Dimens.MaxContentWidth).fillMaxWidth(),
                contentPadding = PaddingValues(top = Spacing.s, bottom = Spacing.xxl),
            ) {
                if (page != null && suggestions.go == null) item(key = "page") { PageRow(page, onCopyPage, onSharePage) }
                goItems(suggestions.go, engine, copiedLink && suggestions.go == null, onGo, onCopiedLink)
                val places = suggestions.places
                itemsIndexed(places, key = { _, place -> place.entry.url }) { index, place ->
                    HistoryRow(
                        entry = place.entry,
                        position = groupPosition(index, places.size),
                        onOpen = { onOpen(place.entry.url) },
                        modifier = Modifier.padding(horizontal = Dimens.ScreenGutter).padding(bottom = Dimens.GroupGap),
                    ) {
                        Box(Modifier.size(Dimens.MinTouchTarget), contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(if (place.bookmark) R.drawable.ic_bookmark_filled else R.drawable.ic_schedule),
                                contentDescription = stringResource(if (place.bookmark) R.string.browser_bookmarks else R.string.browser_history),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(Dimens.IconMedium),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The open page, as the suggestions show it. */
internal data class ShownPage(val url: String, val title: String?)

/** The open page's name and whole address, to copy or share without selecting it in the box. */
@Composable
private fun PageRow(page: ShownPage, onCopy: () -> Unit, onShare: () -> Unit) {
    val address = BrowserAddress.display(page.url)
    GroupedItem(position = GroupPosition.Single, modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.ScreenGutter).padding(bottom = Spacing.s)) {
        Row(
            modifier = Modifier.padding(start = Spacing.l, end = Spacing.xs, top = Spacing.s, bottom = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(page.title?.takeIf { it.isNotBlank() } ?: address, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onCopy) { Icon(painterResource(R.drawable.ic_content_copy), contentDescription = stringResource(R.string.browser_copy_link)) }
            IconButton(onClick = onShare) { Icon(painterResource(R.drawable.ic_share), contentDescription = stringResource(R.string.browser_share_page)) }
        }
    }
}

/** What Go does with what is typed, or the copied link while nothing is; on the start screen too. */
internal fun LazyListScope.goItems(go: AddressSuggestions.Go?, engine: SearchEngine, copiedLink: Boolean, onGo: (String) -> Unit, onCopiedLink: () -> Unit) {
    if (go != null) {
        item(key = "go") {
            if (go.search) {
                GoRow(R.drawable.ic_search, go.text, stringResource(R.string.suggest_search, searchEngineName(engine))) { onGo(go.text) }
            } else {
                GoRow(R.drawable.ic_public, go.text, stringResource(R.string.suggest_open)) { onGo(go.text) }
            }
        }
    }
    if (copiedLink) {
        item(key = "copied") { GoRow(R.drawable.ic_link, stringResource(R.string.suggest_copied), stringResource(R.string.suggest_copied_body), onCopiedLink) }
    }
}

@Composable
private fun GoRow(@DrawableRes icon: Int, title: String, body: String, onClick: () -> Unit) {
    GroupedItem(
        position = GroupPosition.Single,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.ScreenGutter).padding(bottom = Spacing.s),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Box(Modifier.size(Dimens.CategoryTile).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(Dimens.IconMedium))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Whether a link is copied, looked at while [asked]: only what the clipboard says of itself, never what it holds. */
@Composable
internal fun rememberCopiedLink(asked: Boolean): Boolean {
    val context = LocalContext.current
    return remember(asked) { asked && ClipboardLinks.holds(context) == ClipboardLinks.Holds.LINK }
}

/** The link in what was copied ("example.com/film" is one too). Text without one is never sent to a search engine: null. */
internal fun linkIn(copied: String?): String? = copied?.let { text ->
    Links.allLinksIn(text).firstOrNull() ?: text.trim().takeIf { it.isNotEmpty() && !AddressSuggestions.isSearch(it) }?.let { BrowserAddress.resolve(it) }
}

internal const val SUGGESTIONS_TAG = "addressSuggestions"
