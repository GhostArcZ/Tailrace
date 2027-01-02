package com.tailrace.app.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterExitState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation.ThreePaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.toRoute
import com.tailrace.app.R
import com.tailrace.app.domain.model.BrowserSession
import com.tailrace.app.ui.browser.BrowserRoute as BrowserScreenRoute
import com.tailrace.app.ui.components.NavDestination
import com.tailrace.app.ui.components.rememberFileActions
import com.tailrace.app.ui.details.DetailsRoute as DetailsScreenRoute
import com.tailrace.app.ui.files.FilesRoute as FilesScreenRoute
import com.tailrace.app.ui.settings.SearchableSettings
import com.tailrace.app.ui.settings.SettingsPage
import com.tailrace.app.ui.settings.SettingsRoute as SettingsScreenRoute
import com.tailrace.app.ui.theme.backGestureHoldEnter
import com.tailrace.app.ui.theme.backGestureHoldExit
import com.tailrace.app.ui.theme.sharedAxisEnter
import com.tailrace.app.ui.theme.sharedAxisExit
import com.tailrace.app.ui.theme.tabSlideEnter
import com.tailrace.app.ui.theme.tabSlideExit

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
internal fun AppNavHost(
    navController: NavHostController,
    panes: ThreePaneScaffoldNavigator<Long>,
    onNewDownload: () -> Unit,
    onCopiedLink: (String) -> Unit,
    onBrowserDownload: (String, BrowserSession) -> Unit,
    onBrowserTorrent: (String) -> Unit,
    pageToOpen: String?,
    pagePrivate: Boolean,
    onPageOpened: () -> Unit,
    onShowDownloads: () -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    val backGesture = rememberBackGestureState()
    val currentEntry = navController.currentBackStackEntryAsState()

    fun AnimatedContentTransitionScope<NavBackStackEntry>.betweenMainScreens() =
        initialState.isTopLevel() && targetState.isTopLevel()

    // In a right-to-left language the floating navigation, and so every sideways movement, is mirrored.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    // Main screens slide the way the floating navigation lists them: to a tab on the right, the
    // new screen comes in from the right and the old one leaves to the left; and the reverse.
    fun AnimatedContentTransitionScope<NavBackStackEntry>.towardsTheRight() =
        (targetState.tabPosition() > initialState.tabPosition()) != rtl

    NavHost(
        navController = navController,
        startDestination = DownloadsRoute,
        // A screen waiting under a back gesture sits off to the side: keep it off the rail.
        modifier = Modifier.clipToBounds(),
        enterTransition = {
            backGesture.onPlainTransition()
            if (betweenMainScreens()) tabSlideEnter(towardsTheRight()) else sharedAxisEnter(forward = !rtl)
        },
        exitTransition = {
            backGesture.onPlainTransition()
            if (betweenMainScreens()) tabSlideExit(towardsTheRight()) else sharedAxisExit(forward = !rtl)
        },
        popEnterTransition = {
            backGesture.onPlainTransition()
            if (betweenMainScreens()) tabSlideEnter(towardsTheRight()) else sharedAxisEnter(forward = rtl)
        },
        popExitTransition = {
            backGesture.onPlainTransition()
            if (betweenMainScreens()) tabSlideExit(towardsTheRight()) else sharedAxisExit(forward = rtl)
        },
        // A back swipe: the screens themselves follow the finger (BackGestureSurface); these
        // only keep both of them composed meanwhile.
        predictivePopEnterTransition = { swipeEdge ->
            backGesture.onGesture(swipeEdge)
            backGestureHoldEnter()
        },
        predictivePopExitTransition = { swipeEdge ->
            backGesture.onGesture(swipeEdge)
            backGestureHoldExit()
        },
    ) {
        composable<DownloadsRoute> { entry ->
            BackGestureSurface(entry, backGesture, currentEntry) {
                DownloadsPanes(
                    navigator = panes,
                    onOpenSettings = { navController.navigate(SettingsRoute) },
                    onNewDownload = onNewDownload,
                    onCopiedLink = onCopiedLink,
                    snackbarHostState = snackbarHostState,
                )
            }
        }
        composable<BrowserRoute> { entry ->
            // The page runs while the tab is on screen and still, not while it slides in or out.
            val settled = transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible
            BackGestureSurface(entry, backGesture, currentEntry) {
                BrowserScreenRoute(
                    onDownload = onBrowserDownload,
                    onTorrent = onBrowserTorrent,
                    onShowDownloads = onShowDownloads,
                    snackbarHostState = snackbarHostState,
                    pageRunning = settled,
                    openPage = pageToOpen,
                    openPrivate = pagePrivate,
                    onPageOpened = onPageOpened,
                )
            }
        }
        composable<FilesRoute> { entry ->
            BackGestureSurface(entry, backGesture, currentEntry) {
                FilesScreenRoute(
                    onOpenDetails = { navController.navigate(DetailsRoute(it)) },
                    snackbarHostState = snackbarHostState,
                )
            }
        }
        // Details opened from Files: full screen at every width.
        composable<DetailsRoute> { entry ->
            val files = rememberFileActions(snackbarHostState)
            val resources = LocalResources.current
            BackGestureSurface(entry, backGesture, currentEntry) {
                DetailsScreenRoute(
                    id = entry.toRoute<DetailsRoute>().id,
                    onBack = { navController.back(entry) },
                    onFileLeftOnDevice = { files.reportLeftOnDevice(resources.getString(R.string.file_left_single, it)) },
                )
            }
        }
        composable<SettingsRoute> { entry ->
            BackGestureSurface(entry, backGesture, currentEntry) {
                SettingsScreenRoute(
                    onBack = { navController.back(entry) },
                    onOpenPage = { page, sought -> navController.navigate(SettingsPageRoute(page.name, sought ?: -1)) { launchSingleTop = true } },
                )
            }
        }
        composable<SettingsPageRoute> { entry ->
            val route = entry.toRoute<SettingsPageRoute>()
            BackGestureSurface(entry, backGesture, currentEntry) {
                SettingsScreenRoute(
                    onBack = { navController.back(entry) },
                    onOpenStats = { navController.navigate(StatsRoute) },
                    // A page saved by another version of the app may be gone: the first screen, then.
                    page = SettingsPage.entries.firstOrNull { it.name == route.page },
                    sought = SearchableSettings.getOrNull(route.sought)?.let { stringResource(it.title) },
                )
            }
        }
        composable<StatsRoute> { entry ->
            BackGestureSurface(entry, backGesture, currentEntry) {
                com.tailrace.app.ui.stats.StatsRoute(onBack = { navController.back(entry) })
            }
        }
    }
}

/**
 * Leaves [from], once: a second quick tap on its arrow, while it is already on its way out, would
 * take the screen under it away too and leave nothing.
 */
internal fun NavController.back(from: NavBackStackEntry) {
    if (currentBackStackEntry?.id == from.id) popBackStack()
}

/** The main screen this is, null for one opened from a main screen (Settings, Details). */
internal fun androidx.navigation.NavDestination.topLevel(): TopLevel? = when {
    hasRoute<DownloadsRoute>() -> TopLevel.DOWNLOADS
    hasRoute<FilesRoute>() -> TopLevel.FILES
    hasRoute<BrowserRoute>() -> TopLevel.BROWSER
    else -> null
}

internal val TopLevel.route: Any
    get() = when (this) {
        TopLevel.DOWNLOADS -> DownloadsRoute
        TopLevel.FILES -> FilesRoute
        TopLevel.BROWSER -> BrowserRoute
    }

/** Where the main screen sits in the floating navigation, first to last. */
private fun NavBackStackEntry.tabPosition(): Int = when {
    destination.hasRoute<DownloadsRoute>() -> 0
    destination.hasRoute<BrowserRoute>() -> 1
    destination.hasRoute<FilesRoute>() -> 2
    else -> 0
}

private fun NavBackStackEntry.isTopLevel(): Boolean =
    destination.hasRoute<DownloadsRoute>() || destination.hasRoute<FilesRoute>() || destination.hasRoute<BrowserRoute>()
