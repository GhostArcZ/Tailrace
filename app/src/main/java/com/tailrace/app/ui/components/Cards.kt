package com.tailrace.app.ui.components

import androidx.compose.ui.text.style.TextOverflow
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.tailrace.app.ui.theme.ColorPair
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors

/** 28dp card on the card surface. */
@Composable
fun TailraceCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxWidth(), shape = ShapeTokens.Card, color = MaterialTheme.extendedColors.card) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.xl, vertical = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
            content = content,
        )
    }
}

/** Card header: tinted icon, title, optional trailing content. */
@Composable
fun CardHeader(
    @DrawableRes icon: Int,
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(
            text = title,
            style = MaterialTheme.typography.titleMediumEmphasized,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        trailing?.invoke()
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(MaterialTheme.extendedColors.cardInset, ShapeTokens.Inset)
            .padding(horizontal = Spacing.m + Spacing.xs / 2, vertical = Spacing.m),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Info banner on tertiaryContainer (or another pair). */
@Composable
fun InfoBanner(
    @DrawableRes icon: Int,
    text: String,
    modifier: Modifier = Modifier,
    colors: ColorPair = ColorPair(
        MaterialTheme.colorScheme.tertiaryContainer,
        MaterialTheme.colorScheme.onTertiaryContainer,
    ),
    /** A smaller second line, e.g. the technical reason. */
    detail: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.container, ShapeTokens.Banner)
            .padding(horizontal = Spacing.m + Spacing.xs / 2, vertical = Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = colors.onContainer, modifier = Modifier.size(Dimens.IconMedium))
        Column(modifier = Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodySmall, color = colors.onContainer)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.labelSmall, color = colors.onContainer.copy(alpha = 0.75f))
            }
        }
    }
}

/** Small status pill ("Resumable"). */
@Composable
fun StatusPill(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMediumEmphasized,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier
            .background(MaterialTheme.colorScheme.secondaryContainer, ShapeTokens.Full)
            .padding(horizontal = Spacing.m, vertical = Spacing.xs),
    )
}
