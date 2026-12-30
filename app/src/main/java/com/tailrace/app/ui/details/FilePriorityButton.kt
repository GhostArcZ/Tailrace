package com.tailrace.app.ui.details

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.FilePriority
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.shape

private data class PriorityChoice(val priority: FilePriority, @StringRes val label: Int, @DrawableRes val icon: Int)

private val priorityChoices = listOf(
    PriorityChoice(FilePriority.HIGH, R.string.file_priority_high, R.drawable.ic_priority_high),
    PriorityChoice(FilePriority.NORMAL, R.string.file_priority_normal_name, R.drawable.ic_priority_normal),
    PriorityChoice(FilePriority.LOW, R.string.file_priority_low, R.drawable.ic_priority_low),
    PriorityChoice(FilePriority.SKIP, R.string.file_priority_skip_name, R.drawable.ic_block),
)

/**
 * A priority as its sign alone, so the name has the room (a file's, or a folder's: [current] null
 * when its files differ, "Mixed"). Its menu says the whole name and changes the priority, and for
 * a file adds a web link for it.
 */
@Composable
internal fun PriorityButton(
    current: FilePriority?,
    name: String,
    onPriority: (FilePriority) -> Unit,
    onAddWebLink: (() -> Unit)?,
    forFolder: Boolean,
) {
    var open by remember { mutableStateOf(false) }
    val choice = current?.let { c -> priorityChoices.first { it.priority == c } }
    val label = choice?.let { stringResource(it.label) } ?: stringResource(R.string.file_priority_mixed)
    val description = stringResource(R.string.file_priority_of, name, label)
    Box {
        Box(
            modifier = Modifier
                .size(Dimens.MinTouchTarget)
                .clip(CircleShape)
                .clickable(role = Role.Button) { open = true }
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            val high = current == FilePriority.HIGH
            Box(
                modifier = Modifier
                    .size(PrioritySign)
                    .background(if (high) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(choice?.icon ?: R.drawable.ic_tune),
                    contentDescription = null,
                    tint = if (high) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Dimens.IconMedium),
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
            NameText(
                name,
                style = MaterialTheme.typography.bodyMediumEmphasized,
                maxLines = Int.MAX_VALUE,
                modifier = Modifier.widthIn(max = MenuWidth).padding(horizontal = Spacing.l, vertical = Spacing.s),
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs))
            Text(
                stringResource(if (forFolder) R.string.folder_priority_title else R.string.file_priority_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s),
            )
            priorityChoices.forEach { item ->
                DropdownMenuItem(
                    text = { Text(stringResource(item.label)) },
                    leadingIcon = { Icon(painterResource(item.icon), contentDescription = null) },
                    trailingIcon = if (item.priority == current) {
                        { Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else {
                        null
                    },
                    onClick = {
                        open = false
                        if (item.priority != current) onPriority(item.priority)
                    },
                )
            }
            if (onAddWebLink != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs))
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.web_seed_add_for_file)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_add_link), contentDescription = null) },
                    onClick = {
                        open = false
                        onAddWebLink()
                    },
                )
            }
        }
    }
}

/** The circle behind High. */
private val PrioritySign = 36.dp

/** As wide as Material lets a menu be. */
private val MenuWidth = 280.dp
