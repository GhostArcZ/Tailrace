package com.tailrace.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens

/**
 * Navigation on medium and wider windows: a rail with the New download FAB at its top, in
 * place of the floating pill. [selected] is null when no main destination applies.
 */
@Composable
fun <T> MainNavRail(
    destinations: List<NavDestination<T>>,
    selected: T?,
    onSelect: (T) -> Unit,
    onNewDownload: () -> Unit,
    modifier: Modifier = Modifier,
    /** The button's action when the screen has its own; null is a new download. */
    fab: NavFabAction? = null,
) {
    WideNavigationRail(
        modifier = modifier,
        colors = WideNavigationRailDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        header = {
            // The rail lays its header out from the start edge: center the FAB over the items.
            Box(modifier = Modifier.width(Dimens.RailWidth), contentAlignment = Alignment.Center) {
                NavFab(fab, onNewDownload, shape = ShapeTokens.Fab)
            }
        },
    ) {
        destinations.forEach { destination ->
            WideNavigationRailItem(
                selected = destination.key == selected,
                onClick = { onSelect(destination.key) },
                icon = { NavIcon(destination, destination.key == selected, contentDescription = null) },
                label = { Text(destination.label) },
                railExpanded = false,
            )
        }
    }
}
