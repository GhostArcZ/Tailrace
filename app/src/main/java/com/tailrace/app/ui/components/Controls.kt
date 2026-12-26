package com.tailrace.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import com.tailrace.app.R
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing

/** M3 switch with a check icon in the thumb when on. */
@Composable
fun CheckSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        thumbContent = if (checked) {
            {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(SwitchDefaults.IconSize),
                )
            }
        } else {
            null
        },
    )
}

/**
 * Connected button group: neighbors share 6dp inner corners; the selected button becomes
 * fully rounded and filled.
 */
@Composable
fun <T> ConnectedChoiceGroup(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    height: Dp = ChoiceHeight,
    /** Options that can't be picked right now are shown disabled. */
    enabled: (T) -> Boolean = { true },
) {
    Row(
        modifier = modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, option ->
            val text = label(option)
            ToggleButton(
                checked = option == selected,
                onCheckedChange = { onSelect(option) },
                enabled = enabled(option),
                modifier = Modifier
                    .weight(1f)
                    // A minimum, not a fixed height: large font sizes need the room.
                    .heightIn(min = height)
                    .semantics { role = Role.RadioButton },
                shapes = when {
                    options.size == 1 -> ToggleButtonShapes(
                        shape = ShapeTokens.Full,
                        pressedShape = ShapeTokens.Full,
                        checkedShape = ShapeTokens.Full,
                    )
                    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    index == options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    checkedContainerColor = MaterialTheme.colorScheme.primary,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                // Four in a row on a phone leave little room for the words.
                contentPadding = PaddingValues(horizontal = Spacing.s, vertical = Spacing.xs),
            ) {
                Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * 10dp filter chip. [emphasized] uses the primary fill (algorithm pickers); otherwise the
 * selected chip uses secondaryContainer (list filters).
 */
@Composable
fun TailraceFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    height: Dp = Dimens.Chip,
    /** How many there are, after the label. The chip then has no tick, to keep a row of them short. */
    count: Int? = null,
    /** Something went wrong with what this chip shows. */
    alert: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2)) {
                Text(
                    label,
                    style = if (selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                    // Phones give a word and a number lines of slightly different heights.
                    modifier = Modifier.alignByBaseline(),
                )
                if (count != null) Text(numberText(count), style = MaterialTheme.typography.labelLarge, modifier = Modifier.alignByBaseline())
            }
        },
        modifier = modifier.heightIn(min = height),
        shape = ShapeTokens.Chip,
        leadingIcon = if (selected && count == null) {
            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(Dimens.IconSmall)) }
        } else {
            null
        },
        colors = if (emphasized) {
            FilterChipDefaults.filterChipColors(
                selectedContainerColor = scheme.primary,
                selectedLabelColor = scheme.onPrimary,
                selectedLeadingIconColor = scheme.onPrimary,
                labelColor = scheme.onSurfaceVariant,
            )
        } else {
            FilterChipDefaults.filterChipColors(
                labelColor = if (alert) scheme.error else scheme.onSurfaceVariant,
                selectedContainerColor = if (alert) scheme.errorContainer else scheme.secondaryContainer,
                selectedLabelColor = if (alert) scheme.onErrorContainer else scheme.onSecondaryContainer,
            )
        },
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = scheme.outlineVariant,
        ),
    )
}

private val ChoiceHeight = Dimens.ChoiceButton
