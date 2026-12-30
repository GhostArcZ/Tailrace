package com.tailrace.app.ui.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.R
import com.tailrace.app.domain.model.StoredFile
import com.tailrace.app.ui.components.FileTile
import com.tailrace.app.ui.components.GroupedItem
import com.tailrace.app.ui.components.bytesText
import com.tailrace.app.ui.components.thumbnailOf
import com.tailrace.app.ui.components.whenText
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.GroupPosition
import com.tailrace.app.ui.theme.Spacing

/** What a file row can do. */
data class FileRowActions(
    val onDetails: (Long) -> Unit = {},
    val onOpen: (StoredFile) -> Unit = {},
    val onShare: (StoredFile) -> Unit = {},
    val onComputeHash: (StoredFile) -> Unit = {},
    val onDelete: (StoredFile) -> Unit = {},
    /** Long press: start selecting with this file. */
    val onSelect: (Long) -> Unit = {},
    /** While selecting: check or uncheck this file. */
    val onToggleSelected: (Long) -> Unit = {},
)

@Composable
internal fun RecentFileRow(
    file: StoredFile,
    position: GroupPosition,
    actions: FileRowActions,
    modifier: Modifier = Modifier,
    /** Null when not selecting. */
    checked: Boolean? = null,
) {
    val selectLabel = stringResource(R.string.action_select)
    GroupedItem(
        position = position,
        // While selecting, a tap checks or unchecks the file instead of opening its details.
        onClick = {
            if (checked != null) actions.onToggleSelected(file.downloadId) else actions.onDetails(file.downloadId)
        },
        onLongClick = if (checked == null) ({ actions.onSelect(file.downloadId) }) else null,
        onLongClickLabel = selectLabel,
        checked = checked,
        // Long press isn't available to every input method: offer it as an action too.
        modifier = modifier.semantics {
            if (checked == null) {
                customActions = listOf(
                    CustomAccessibilityAction(selectLabel) {
                        actions.onSelect(file.downloadId)
                        true
                    },
                )
            }
        },
    ) {
        Row(
            modifier = Modifier.padding(start = Spacing.m + Spacing.xs / 2, end = Spacing.s, top = Spacing.m, bottom = Spacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.m + Spacing.xs / 2),
        ) {
            FileTile(file.category, thumbnailOf(file.downloadId, file.uri, file.category, file.sizeBytes, file.completedAt), size = Dimens.CategoryTileSmall)
            Column(modifier = Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${bytesText(file.sizeBytes)} · ${whenText(file.completedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (checked != null) {
                // Shows the state only; the whole row is the checkbox.
                Box(modifier = Modifier.size(Dimens.MinTouchTarget), contentAlignment = Alignment.Center) {
                    Checkbox(checked = checked, onCheckedChange = null)
                }
                return@Row
            }
            IconButton(onClick = { actions.onOpen(file) }) {
                Icon(
                    painterResource(R.drawable.ic_open_in_new),
                    contentDescription = stringResource(R.string.action_open_item, file.name),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(
                        painterResource(R.drawable.ic_more_vert),
                        contentDescription = stringResource(R.string.action_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    MenuItem(R.string.action_share, R.drawable.ic_share) {
                        menu = false
                        actions.onShare(file)
                    }
                    MenuItem(R.string.compute_hash, R.drawable.ic_verified_user) {
                        menu = false
                        actions.onComputeHash(file)
                    }
                    MenuItem(R.string.action_delete, R.drawable.ic_delete) {
                        menu = false
                        actions.onDelete(file)
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(label: Int, icon: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
        onClick = onClick,
    )
}
