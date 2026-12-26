package com.tailrace.app.ui.navigation

import androidx.compose.ui.platform.LocalResources
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.downloads.buildDownloadsUiState
import com.tailrace.app.ui.downloads.DownloadsScreen
import com.tailrace.app.ui.downloads.DownloadFilter
import com.tailrace.app.ui.details.DetailsUiState
import com.tailrace.app.ui.details.DetailsScreen
import com.tailrace.app.ui.components.PreviewTheme
import com.tailrace.app.ui.components.NavDestination
import com.tailrace.app.ui.components.MainNavRail
import com.tailrace.app.ui.components.LocalBottomChromePadding
import com.tailrace.app.data.sample.SampleData
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Row
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.material3.adaptive.navigation.ThreePaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import com.tailrace.app.ui.components.EmptyState
import com.tailrace.app.ui.details.DetailsRoute as DetailsScreenRoute
import com.tailrace.app.ui.downloads.DownloadsRoute as DownloadsScreenRoute
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.Instant

/** Two panes side by side on expanded widths (840dp+), one at a time below that. */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
val ThreePaneScaffoldNavigator<*>.showsTwoPanes: Boolean
    get() = scaffoldDirective.maxHorizontalPartitions > 1

/** Narrow window with the detail pane covering the list: the main nav should get out of the way. */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
val ThreePaneScaffoldNavigator<*>.showsDetailOnly: Boolean
    get() = scaffoldValue[ListDetailPaneScaffoldRole.List] == PaneAdaptedValue.Hidden

/**
 * The Downloads destination: the list, and Details for the selected download. The scaffold's
 * navigator owns the selection at every width, so folding or unfolding a device keeps the
 * same download open, and back on a phone returns from Details to the list.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun DownloadsPanes(
    navigator: ThreePaneScaffoldNavigator<Long>,
    onOpenSettings: () -> Unit,
    onNewDownload: () -> Unit,
    onCopiedLink: (String) -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    val scope = rememberCoroutineScope()
    val files = rememberFileActions(snackbarHostState)
    val resources = LocalResources.current
    val twoPanes = navigator.showsTwoPanes
    val selected = navigator.currentDestination
        ?.takeIf { it.pane == ListDetailPaneScaffoldRole.Detail }
        ?.contentKey

    fun closeDetails() {
        scope.launch {
            // Beside the list, clear the selection; on its own, go back to the list.
            if (twoPanes) navigator.navigateTo(ListDetailPaneScaffoldRole.List) else navigator.navigateBack()
        }
    }

    NavigableListDetailPaneScaffold(
        navigator = navigator,
        listPane = {
            AnimatedPane {
                DownloadsScreenRoute(
                    onOpenDetails = { id -> scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, id) } },
                    onOpenSettings = onOpenSettings,
                    onNewDownload = onNewDownload,
                    onCopiedLink = onCopiedLink,
                    snackbarHostState = snackbarHostState,
                    selectedId = if (twoPanes) selected else null,
                )
            }
        },
        detailPane = {
            AnimatedPane {
                Box(modifier = Modifier.fillMaxSize().paneFocusAnchor()) {
                    if (selected != null) {
                        key(selected) {
                            DetailsScreenRoute(
                                id = selected,
                                onBack = ::closeDetails,
                                showBack = !twoPanes,
                                closeWhenMissing = twoPanes,
                                onFileLeftOnDevice = { files.reportLeftOnDevice(resources.getString(R.string.file_left_single, it)) },
                            )
                        }
                    } else {
                        NoSelection()
                    }
                }
            }
        },
    )
}

/**
 * The scaffold moves focus into the pane it shows (on selection and when the window resizes).
 * In touch mode the first focusable thing in Details is the hash field, so the keyboard would
 * pop up. This plain focus target (no semantics, so screen readers don't see it) takes that
 * focus instead; taps and keyboard Tab still reach the fields inside.
 */
private fun Modifier.paneFocusAnchor(): Modifier = focusTarget()

@Composable
private fun NoSelection() {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(contentAlignment = Alignment.Center) {
            EmptyState(
                icon = R.drawable.ic_download,
                title = stringResource(R.string.no_selection_title),
                body = stringResource(R.string.no_selection_body),
            )
        }
    }
}

/** The expanded-width layout as the app composes it: rail, list with a selection, Details. */
@Preview(name = "Tablet, light", widthDp = 1280, heightDp = 800, showBackground = true)
@Preview(
    name = "Tablet, dark",
    widthDp = 1280,
    heightDp = 800,
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
)
@Composable
private fun TwoPanePreview() {
    val downloads = SampleData.downloads()
    val selected = downloads.first()
    PreviewTheme {
        Row {
            MainNavRail(
                destinations = listOf(
                    NavDestination(TopLevel.DOWNLOADS, R.drawable.ic_download, stringResource(R.string.nav_downloads)),
                    NavDestination(TopLevel.BROWSER, R.drawable.ic_public, stringResource(R.string.nav_browser)),
                    NavDestination(TopLevel.FILES, R.drawable.ic_folder, stringResource(R.string.nav_files)),
                ),
                selected = TopLevel.DOWNLOADS,
                onSelect = {},
                onNewDownload = {},
            )
            CompositionLocalProvider(LocalBottomChromePadding provides Spacing.xxl) {
                DownloadsScreen(
                    state = buildDownloadsUiState(downloads, DownloadFilter.ALL, query = "", Instant.now(), ZoneId.systemDefault()),
                    onEvent = {},
                    onOpenDetails = {},
                    onOpenSettings = {},
                    onNewDownload = {},
                    selectedId = selected.id,
                    modifier = Modifier.weight(1f),
                )
            }
            Box(modifier = Modifier.weight(1.4f)) {
                DetailsScreen(
                    state = DetailsUiState.Ready(selected, changeLink = null),
                    onEvent = {},
                    onBack = {},
                    showBack = false,
                )
            }
        }
    }
}
