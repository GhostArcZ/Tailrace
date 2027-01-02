package com.tailrace.app.ui.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import com.tailrace.app.R
import com.tailrace.app.domain.model.StoredFile
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.groupPosition
import kotlinx.coroutines.launch

@Composable
internal fun FilesSearch(
    textFieldState: TextFieldState,
    searchBarState: SearchBarState,
    results: List<StoredFile>,
    actions: FileRowActions,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // Clear query when search collapses (including via system Back).
    LaunchedEffect(searchBarState.currentValue) {
        if (searchBarState.currentValue == androidx.compose.material3.SearchBarValue.Collapsed && textFieldState.text.isNotEmpty()) {
            textFieldState.clearText()
        }
    }
    val inputField = @Composable {
        SearchBarDefaults.InputField(
            textFieldState = textFieldState,
            searchBarState = searchBarState,
            onSearch = {},
            placeholder = { Text(stringResource(R.string.files_search_hint)) },
            leadingIcon = {
                if (searchBarState.currentValue == androidx.compose.material3.SearchBarValue.Expanded) {
                    IconButton(onClick = {
                        scope.launch {
                            searchBarState.animateToCollapsed()
                            textFieldState.clearText()
                        }
                    }) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back)) }
                } else {
                    Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                }
            },
            trailingIcon = {
                if (textFieldState.text.isNotEmpty()) {
                    IconButton(onClick = { textFieldState.clearText() }) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.downloads_close_search))
                    }
                }
            },
        )
    }
    SearchBar(
        state = searchBarState,
        inputField = inputField,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.ScreenGutter),
        colors = SearchBarDefaults.colors(containerColor = MaterialTheme.extendedColors.field),
    )
    ExpandedFullScreenSearchBar(state = searchBarState, inputField = inputField) {
        val query = textFieldState.text.toString().trim()
        if (query.isNotEmpty() && results.isEmpty()) {
            Text(
                stringResource(R.string.files_no_results, query),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(Dimens.ScreenGutter + Spacing.l),
            )
        }
        // Only the rows on screen are made: one letter can match a thousand files.
        val shown = if (query.isEmpty()) emptyList() else results
        val rowActions = actions.copy(
            onDetails = { id ->
                // Closed first, and at once: the screen goes with the move to Details, and an animation with
                // it, which left the search half open for the way back.
                scope.launch {
                    searchBarState.snapTo(0f)
                    actions.onDetails(id)
                }
            },
            onSelect = { id ->
                scope.launch { searchBarState.animateToCollapsed() }
                actions.onSelect(id)
            },
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Dimens.ScreenGutter,
                top = Dimens.ScreenGutter,
                end = Dimens.ScreenGutter,
                bottom = Dimens.ScreenGutter + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(Dimens.GroupGap),
        ) {
            itemsIndexed(shown, key = { _, file -> file.downloadId }, contentType = { _, _ -> "file" }) { index, file ->
                RecentFileRow(file = file, position = groupPosition(index, shown.size), actions = rowActions)
            }
        }
    }
}
