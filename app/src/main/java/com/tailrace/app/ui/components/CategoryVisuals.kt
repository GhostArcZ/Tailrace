package com.tailrace.app.ui.components

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.theme.ColorPair
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors

@DrawableRes
fun FileCategory.iconRes(): Int = when (this) {
    FileCategory.VIDEO -> R.drawable.ic_videocam
    FileCategory.AUDIO -> R.drawable.ic_music_note
    FileCategory.IMAGE -> R.drawable.ic_image
    FileCategory.DOCUMENT -> R.drawable.ic_description
    FileCategory.ARCHIVE -> R.drawable.ic_inventory_2
    FileCategory.APP -> R.drawable.ic_smartphone
    FileCategory.OTHER -> R.drawable.ic_draft
}

@StringRes
fun FileCategory.labelRes(): Int = when (this) {
    FileCategory.VIDEO -> R.string.category_video
    FileCategory.AUDIO -> R.string.category_audio
    FileCategory.IMAGE -> R.string.category_image
    FileCategory.DOCUMENT -> R.string.category_document
    FileCategory.ARCHIVE -> R.string.category_archive
    FileCategory.APP -> R.string.category_app
    FileCategory.OTHER -> R.string.category_other
}

@StringRes
fun FileCategory.pluralLabelRes(): Int = when (this) {
    FileCategory.VIDEO -> R.string.category_videos
    FileCategory.AUDIO -> R.string.category_audio_plural
    FileCategory.IMAGE -> R.string.category_images
    FileCategory.DOCUMENT -> R.string.category_docs
    FileCategory.ARCHIVE -> R.string.category_archives
    FileCategory.APP -> R.string.category_apps
    FileCategory.OTHER -> R.string.category_others
}

/** Square tile with the category's container color and icon. Decorative: the row carries the name. */
@Composable
fun CategoryTile(
    category: FileCategory,
    modifier: Modifier = Modifier,
    size: Dp = Dimens.CategoryTile,
    iconSize: Dp = Dimens.Icon,
    shape: Shape = ShapeTokens.Tile,
    colors: ColorPair = MaterialTheme.extendedColors.category(category),
    /** A small round mark in the corner, such as the torrent sign. */
    @DrawableRes badge: Int? = null,
    /** The file's own picture, in place of the icon; a video's has a play mark. */
    picture: ImageBitmap? = null,
) {
    Box(
        modifier = modifier
            .size(size)
            .background(colors.container, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (picture != null) {
            Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(shape))
            if (category == FileCategory.VIDEO && badge == null) PlayMark(Modifier.align(Alignment.BottomEnd))
        } else {
            Icon(
                painter = painterResource(category.iconRes()),
                contentDescription = null,
                tint = colors.onContainer,
                modifier = Modifier.size(iconSize),
            )
        }
        if (badge != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = BadgeOverhang, y = BadgeOverhang)
                    .size(BadgeSize)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(BadgeRing)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(badge), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(BadgeIcon))
            }
        }
    }
}

/** On a video's picture: this one plays. Its own colours, as it lies on a picture, not on the app's. */
@Composable
private fun PlayMark(modifier: Modifier = Modifier) {
    Box(
        modifier
            .padding(Spacing.xs)
            .size(Dimens.PlayMark)
            .background(Color.Black.copy(alpha = 0.6f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = null, tint = Color.White, modifier = Modifier.size(Dimens.PlayMarkIcon))
    }
}

private val BadgeSize = 22.dp
private val BadgeRing = 2.dp
private val BadgeIcon = 13.dp
private val BadgeOverhang = 4.dp
